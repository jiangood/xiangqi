package com.happy.xiangqi.capture;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;

import androidx.core.app.NotificationCompat;

import com.happy.xiangqi.core.Advisor;
import com.happy.xiangqi.engine.Analysis;
import com.happy.xiangqi.engine.MoveAdvice;
import com.happy.xiangqi.engine.PikafishEngine;
import com.happy.xiangqi.ui.MainActivity;
import com.happy.xiangqi.vision.AndroidTemplateSource;
import com.happy.xiangqi.vision.BoardReading;
import com.happy.xiangqi.vision.BoardRecogniser;
import com.happy.xiangqi.vision.BoardRenderer;
import com.happy.xiangqi.vision.BoardValidator;
import com.happy.xiangqi.vision.CellReading;

import org.opencv.core.Mat;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Foreground service that owns the MediaProjection, shows a floating capture button and
 * runs the whole "screenshot -&gt; recognise -&gt; analyse -&gt; advise" pipeline.
 *
 * <p>The projection token can only be obtained from an Activity, so MainActivity obtains the
 * consent and then hands it to this service. Everything after that stays in the service,
 * which avoids cross-process plumbing.
 */
public class CaptureService extends Service {

    private static final String TAG = "CaptureService";
    private static final String CHANNEL_ID = "capture";
    private static final int NOTIFICATION_ID = 4711;
    private static final int DEFAULT_THREADS = 2;
    /** How often the auto-advice loop looks at the screen, in ms. */
    private static final long AUTO_INTERVAL_MS = 1500L;

    public static final String ACTION_START = "com.happy.xiangqi.START_CAPTURE";
    public static final String ACTION_STOP = "com.happy.xiangqi.STOP_CAPTURE";
    public static final String EXTRA_RESULT_CODE = "resultCode";
    public static final String EXTRA_RESULT_DATA = "resultData";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private PikafishEngine engine;

    /**
     * One recogniser for the life of the service: building it decodes and resizes all
     * piece templates, which is far too slow to repeat on every capture.
     */
    private BoardRecogniser recogniser;

    private OverlayController overlay;
    private volatile boolean busy = false;
    private Handler handler;

    /** True once the projection is live, so the home screen knows the toggle is available. */
    private static volatile boolean running = false;

    /** The position the auto loop last advised on; a repeat of it is left alone. */
    private String lastAutoFen;
    /** Edge detector so enabling auto-advice clears {@link #lastAutoFen} exactly once. */
    private boolean autoWasEnabled = false;

    /** Polls the screen while auto-advice is on; reschedules itself for the service's life. */
    private final Runnable autoTick = this::onAutoTick;

    public static boolean isRunning() {
        return running;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        HandlerThread thread = new HandlerThread("cap");
        thread.start();
        handler = new Handler(thread.getLooper());
        startForegroundNotification();
        overlay = new OverlayController(this, this::onCaptureRequested, this::onRecogniseRequested);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_START.equals(action)) {
            int code = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
            @SuppressWarnings("deprecation")
            Intent data = intent.getParcelableExtra(EXTRA_RESULT_DATA);
            if (code != 0 && data != null) {
                executor.execute(() -> startProjection(code, data));
            } else {
                Log.e(TAG, "missing projection token");
                stopSelf();
            }
        } else if (ACTION_STOP.equals(action)) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    // ------------------------------------------------------------------ setup
    private void startProjection(int resultCode, Intent data) {
        MediaProjectionManager mpm = (MediaProjectionManager)
                getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        MediaProjection p = null;
        try {
            p = mpm.getMediaProjection(resultCode, data);
        } catch (Exception ignored) {
        }
        if (p == null) {
            Log.e(TAG, "getMediaProjection returned null");
            stopSelf();
            return;
        }
        projection = p;
        p.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                Log.i(TAG, "projection stopped by the system");
                teardown();
                stopSelf();
            }
        }, handler);

        int[] size = screenSize();
        int w = size[0];
        int h = size[1];
        ImageReader reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3);
        imageReader = reader;
        virtualDisplay = p.createVirtualDisplay(
                "xiangqi", w, h, getResources().getDisplayMetrics().densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, handler);

        try {
            PikafishEngine e = new PikafishEngine(this);
            int configured = Advisor.getSettings().getEngineThreads();
            e.start(configured > 0 ? configured : DEFAULT_THREADS);
            engine = e;
        } catch (Throwable t) {
            Log.e(TAG, "engine failed to start", t);
            if (overlay != null) {
                overlay.showMessage("引擎启动失败：" + t.getMessage());
            }
        }

        if (overlay != null) {
            overlay.showBubble("点击识别");
        }
        running = true;
        handler.removeCallbacks(autoTick);
        handler.postDelayed(autoTick, AUTO_INTERVAL_MS);
        Log.i(TAG, "ready at " + w + "x" + h);
    }

    private int[] screenSize() {
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Rect b = wm.getMaximumWindowMetrics().getBounds();
            return new int[]{b.width(), b.height()};
        } else {
            DisplayMetrics dm = new DisplayMetrics();
            @SuppressWarnings("deprecation")
            android.view.Display display = wm.getDefaultDisplay();
            display.getRealMetrics(dm);
            return new int[]{dm.widthPixels, dm.heightPixels};
        }
    }

    private BoardRecogniser recogniser() {
        if (recogniser == null) {
            recogniser = new BoardRecogniser(new AndroidTemplateSource(this));
        }
        return recogniser;
    }

    // --------------------------------------------------------------- pipeline
    /** Called by the floating button. */
    public void onCaptureRequested() {
        if (busy) {
            return;
        }
        busy = true;
        executor.execute(() -> {
            try {
                runPipeline(false);
            } catch (Throwable t) {
                Log.e(TAG, "pipeline failed", t);
                if (overlay != null) {
                    overlay.showMessage("出错了：" +
                            (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()));
                }
            } finally {
                busy = false;
            }
        });
    }

    /**
     * One beat of the auto-advice loop. Runs on the service handler thread, so the settings read
     * is cheap and the capture is handed to the executor. Toggling the setting on or off is seen
     * here; the loop itself always runs so the button can flip it at any time.
     */
    private void onAutoTick() {
        boolean enabled = Advisor.getSettings() != null && Advisor.getSettings().isAutoAnalyse();
        if (enabled && !autoWasEnabled) {
            // Advise on the first frame after enabling, even if it matches the last position.
            lastAutoFen = null;
            if (overlay != null) {
                overlay.showBubble("自动支招中");
            }
        } else if (!enabled && autoWasEnabled) {
            if (overlay != null) {
                overlay.showBubble("点击识别");
            }
        }
        autoWasEnabled = enabled;
        if (enabled && !busy && imageReader != null) {
            onAutoCaptureRequested();
        }
        handler.postDelayed(autoTick, AUTO_INTERVAL_MS);
    }

    /** Auto-advice beat: same pipeline, but only a changed, valid board reaches the engine. */
    private void onAutoCaptureRequested() {
        if (busy) {
            return;
        }
        busy = true;
        executor.execute(() -> {
            try {
                runPipeline(true);
            } catch (Throwable t) {
                // A single bad frame must not kill the last-known position or the loop.
                Log.e(TAG, "auto pipeline failed", t);
            } finally {
                busy = false;
            }
        });
    }

    /**
     * Called by the floating 识图 button. Runs the same capture + recognition as the advice
     * pipeline but stops before the engine, then reports the raw reading and every validation
     * problem. This is a debugging path: it makes the recognition result visible on the device
     * instead of only in logcat.
     */
    public void onRecogniseRequested() {
        if (busy) {
            return;
        }
        busy = true;
        executor.execute(() -> {
            try {
                recogniseOnly();
            } catch (Throwable t) {
                Log.e(TAG, "recognition failed", t);
                if (overlay != null) {
                    overlay.showDetail(
                            t.getClass().getSimpleName() + ": " + t.getMessage(),
                            0xFFFF6B6B);
                }
            } finally {
                busy = false;
            }
        });
    }

    /** Screenshot -> recognise only. Report the reading, or the failure details. */
    private void recogniseOnly() {
        ImageReader reader = imageReader;
        if (reader == null) {
            if (overlay != null) {
                overlay.showMessage("屏幕捕获未就绪");
            }
            return;
        }
        if (overlay != null) {
            overlay.showBubble("识图中…");
        }
        Bitmap bmp = grabOnce(reader);
        if (bmp == null) {
            if (overlay != null) {
                overlay.showMessage("截图失败，请重试");
            }
            return;
        }

        BoardReading reading;
        Mat mat = BmpMat.toMat(bmp);
        try {
            reading = BoardValidator.forPlayer(recogniser().recognise(
                    mat, true, Advisor.getSettings().geometry(), false));
        } finally {
            mat.release();
        }
        Advisor.publishReading(reading);

        StringBuilder body = new StringBuilder();
        body.append(boardText(reading));

        List<String> problems = validate(reading);
        if (!problems.isEmpty()) {
            Log.w(TAG, "recognition problems: " + problems);
            Log.w(TAG, "reading fen=" + reading.toFen().split(" ")[0]
                    + " conf=" + reading.confidence + " flipped=" + reading.flipped
                    + " geo=" + reading.geometry);
            java.io.File dump = dumpFrame(bmp);
            body.append("\n问题:");
            for (String p : problems) {
                body.append("\n· ").append(p);
            }
            if (dump != null) {
                body.append("\n已存帧: ").append(dump.getName());
            }
            if (overlay != null) {
                overlay.showDetail(body.toString(), 0xFFFF6B6B);
                overlay.showBubble("识图失败");
            }
            return;
        }

        Log.i(TAG, "recognised " + reading.getPieceCount() + " pieces, conf=" + reading.confidence);
        if (overlay != null) {
            overlay.showDetail(body.toString(), 0xFF6BCB77);
            overlay.showBubble("识图成功");
        }
    }

    /**
     * The recognised board as a 9x10 text grid, top row first (rank 0 = top of the screenshot),
     * with each piece written as its game glyph and empty intersections as the full-width
     * {@code ．} (U+FF0E). Every cell is therefore a two-column glyph, so the columns stay
     * aligned; a narrow ASCII dot would pull the grid out of line. Rank order matches the
     * screen, so the grid can be checked against the capture at a glance.
     */
    private String boardText(BoardReading reading) {
        StringBuilder sb = new StringBuilder();
        for (int rank = 0; rank < 10; rank++) {
            if (rank > 0) {
                sb.append('\n');
            }
            for (int file = 0; file < 9; file++) {
                if (file > 0) {
                    sb.append(' ');
                }
                CellReading cell = reading.pieceAt(file, rank);
                sb.append(cell == null || cell.code == null ? "．" : BoardRenderer.glyph(cell.code));
            }
        }
        return sb.toString();
    }

    /**
     * Screenshot -&gt; recognise -&gt; validate -&gt; search -&gt; advise.
     *
     * <p>In {@code auto} mode the same pipeline runs, but quietly: a frame whose board is
     * invalid or whose position matches the one already advised on is dropped without touching
     * the overlay or the engine. That two-step gate — the board must first be valid, then the
     * position must differ — is what keeps the engine idle while the player is still thinking.
     */
    private void runPipeline(boolean auto) {
        ImageReader reader = imageReader;
        if (reader == null) {
            if (overlay != null && !auto) {
                overlay.showMessage("屏幕捕获未就绪");
            }
            return;
        }
        if (overlay != null) {
            // Auto mode shows the same two beats as a manual tap, prefixed so the loop reads as
            // alive; it falls back to 自动支招中 before the tick ends, so the caption is only
            // busy while a frame is actually being processed.
            overlay.showBubble(auto ? "自动识别中…" : "识别中…");
        }
        Bitmap bmp = grabOnce(reader);
        if (bmp == null) {
            if (overlay != null && !auto) {
                overlay.showMessage("截图失败，请重试");
            }
            if (auto) {
                autoIdleBubble();
            }
            return;
        }

        BoardReading reading;
        Mat mat = BmpMat.toMat(bmp);
        try {
            reading = BoardValidator.forPlayer(recogniser().recognise(
                    mat, true, Advisor.getSettings().geometry(), false));
        } finally {
            mat.release();
        }
        Advisor.publishReading(reading);

        // Step 1: the board area must hold a plausible position before anything else happens.
        // In auto mode a bad frame (no board, mid-animation, wrong orientation) is skipped
        // silently; dumping it every 1.5 seconds would fill the folder.
        List<String> problems = validate(reading);
        if (!problems.isEmpty()) {
            Log.w(TAG, "recognition problems: " + problems);
            // Recognition can come back wrong on a frame that was caught mid-animation, or
            // handed over with red and blue swapped: red pieces then read as missing, and the
            // first problem reported is 未找到红帅. Keep the exact frame and what was read,
            // so the next occurrence can be diagnosed instead of guessed at.
            Log.w(TAG, "reading fen=" + reading.toFen().split(" ")[0]
                    + " conf=" + reading.confidence + " flipped=" + reading.flipped
                    + " geo=" + reading.geometry);
            if (auto) {
                autoIdleBubble();
                return;
            }
            dumpFrame(bmp);
            // Say which check failed rather than a bare "可能有误": the message is the only
            // clue the user has about whether to recalibrate, re-shoot or check the board.
            if (overlay != null) {
                overlay.showMessage("识别有误：" + problems.get(0));
            }
            return;
        }

        String fen = reading.toFen();

        // Step 2: in auto mode only a position that differs from the last advised one is worth
        // a search. The player's own move and the opponent's reply both land here as a change.
        if (auto && fen.equals(lastAutoFen)) {
            autoIdleBubble();
            return;
        }

        PikafishEngine eng = engine;
        if (eng == null) {
            if (overlay != null && !auto) {
                overlay.showMessage("引擎未就绪");
            }
            if (auto) {
                autoIdleBubble();
            }
            return;
        }

        if (overlay != null) {
            overlay.showBubble(auto ? "自动计算中…" : "思考中…");
        }
        Analysis analysis = eng.analyse(fen, PikafishEngine.THINK_TIME_MS);
        Advisor.publishAnalysis(analysis);
        MoveAdvice best = analysis.best;
        if (best == null) {
            if (overlay != null && !auto) {
                overlay.showMessage("引擎没有给出走法（可能已经绝杀或仅剩将死）");
            }
            if (auto) {
                autoIdleBubble();
            }
            return;
        }
        if (auto) {
            // Remember it so the next tick on this same position does not search again.
            lastAutoFen = fen;
        }
        Log.i(TAG, "advice " + best.chinese + " score=" + best.scoreText() + " depth=" + analysis.depth);
        if (overlay != null) {
            overlay.showAdvice(analysis);
            // Clear the "思考中…" caption: advice is up, the button is ready for the next tap.
            overlay.showBubble(auto ? "自动支招中" : "点击识别");
        }
    }

    /** Put the button caption back to its auto-idle text after a transient state. */
    private void autoIdleBubble() {
        if (overlay != null) {
            overlay.showBubble("自动支招中");
        }
    }

    /** Sanity checks on a recognised board. */
    private List<String> validate(BoardReading r) {
        return BoardValidator.validate(r);
    }

    /** Save the exact frame the recogniser was handed, so a bad reading can be inspected. */
    private java.io.File dumpFrame(Bitmap bmp) {
        try {
            java.io.File dir = getExternalFilesDir(null);
            if (dir == null) {
                return null;
            }
            java.io.File out = new java.io.File(dir, "cap_" + System.currentTimeMillis() + ".png");
            try (java.io.FileOutputStream os = new java.io.FileOutputStream(out)) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
            }
            Log.w(TAG, "dumped frame " + bmp.getWidth() + "x" + bmp.getHeight()
                    + " to " + out.getAbsolutePath());
            return out;
        } catch (Exception e) {
            Log.w(TAG, "dump frame failed", e);
            return null;
        }
    }

    /** Acquire one image and convert to a bitmap. */
    private Bitmap grabOnce(ImageReader reader) {
        for (int attempt = 0; attempt < 12; attempt++) {
            Image image = null;
            try {
                image = reader.acquireLatestImage();
            } catch (Exception ignored) {
            }
            if (image != null) {
                try {
                    return BitmapConverter.toBitmap(image);
                } finally {
                    image.close();
                }
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ misc
    private void startForegroundNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                    new NotificationChannel(CHANNEL_ID, "屏幕捕获", NotificationManager.IMPORTANCE_LOW));
        }
        PendingIntent open = PendingIntent.getActivity(
                this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("象棋支招运行中")
                .setContentText("点击悬浮按钮即可识别棋盘并给出最佳走法")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentIntent(open)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
    }

    public void teardown() {
        running = false;
        autoWasEnabled = false;
        lastAutoFen = null;
        if (handler != null) {
            handler.removeCallbacks(autoTick);
        }
        // The capture is gone, so the toggle on the home screen must not claim auto-advice is on.
        if (Advisor.getSettings() != null) {
            Advisor.getSettings().setAutoAnalyse(false);
        }
        try {
            if (virtualDisplay != null) {
                virtualDisplay.release();
            }
        } catch (Exception ignored) {
        }
        virtualDisplay = null;
        try {
            if (imageReader != null) {
                imageReader.close();
            }
        } catch (Exception ignored) {
        }
        imageReader = null;
        try {
            if (projection != null) {
                projection.stop();
            }
        } catch (Exception ignored) {
        }
        projection = null;
        try {
            if (engine != null) {
                engine.close();
            }
        } catch (Exception ignored) {
        }
        engine = null;
    }

    @Override
    public void onDestroy() {
        if (overlay != null) {
            overlay.destroy();
        }
        teardown();
        executor.shutdownNow();
        super.onDestroy();
    }

    public static void start(Context context, int resultCode, Intent data) {
        Intent i = new Intent(context, CaptureService.class);
        i.setAction(ACTION_START);
        i.putExtra(EXTRA_RESULT_CODE, resultCode);
        i.putExtra(EXTRA_RESULT_DATA, data);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(i);
        } else {
            context.startService(i);
        }
    }

    public static void stop(Context context) {
        try {
            Intent i = new Intent(context, CaptureService.class);
            i.setAction(ACTION_STOP);
            context.startService(i);
        } catch (Exception ignored) {
        }
    }
}
