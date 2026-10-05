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
import com.happy.xiangqi.core.Diagnostics;
import com.happy.xiangqi.engine.Analysis;
import com.happy.xiangqi.engine.MoveAdvice;
import com.happy.xiangqi.engine.PikafishEngine;
import com.happy.xiangqi.ui.MainActivity;
import com.happy.xiangqi.vision.AndroidTemplateSource;
import com.happy.xiangqi.vision.BoardReading;
import com.happy.xiangqi.vision.BoardRecogniser;
import com.happy.xiangqi.vision.BoardRenderer;
import com.happy.xiangqi.vision.BoardValidator;
import com.happy.xiangqi.vision.Recognition;
import com.happy.xiangqi.vision.CellReading;

import org.opencv.core.Mat;

import java.util.ArrayList;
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
    /** Ask the engine for the best move plus one alternative, shown under the floating button. */
    private static final int MULTI_PV = 2;

    public static final String ACTION_START = "com.happy.xiangqi.START_CAPTURE";
    public static final String ACTION_STOP = "com.happy.xiangqi.STOP_CAPTURE";
    public static final String EXTRA_RESULT_CODE = "resultCode";
    public static final String EXTRA_RESULT_DATA = "resultData";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private volatile PikafishEngine engine;

    /**
     * One recogniser for the life of the service: building it decodes and resizes all
     * piece templates, which is far too slow to repeat on every capture.
     */
    private BoardRecogniser recogniser;

    private OverlayController overlay;
    private volatile boolean busy = false;
    private Handler handler;

    /**
     * The last recommendation, held so the 记错 button can save exactly what was shown: the board
     * that was read, the engine's answer and raw output, and the frame it was read from. Only the
     * frame costs anything to keep (~a screen's worth of pixels), and it is recycled when replaced.
     */
    private volatile BoardReading lastReading;
    private volatile Analysis lastAnalysis;
    private volatile List<String> lastTranscript;
    private Bitmap lastFrame;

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
        overlay = new OverlayController(this, this::onCaptureRequested, this::onRecogniseRequested,
                this::onWrongRequested);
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
            engine = startEngine();
        } catch (Throwable t) {
            Log.e(TAG, "engine failed to start", t);
            if (overlay != null) {
                overlay.showMessage("引擎启动失败：" + t.getMessage());
            }
        }

        if (overlay != null) {
            overlay.showBubble("点击识别");
        }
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

    /** Build and start a fresh engine, or throw with the reason. */
    private PikafishEngine startEngine() {
        PikafishEngine e = new PikafishEngine(this);
        int configured = Advisor.getSettings().getEngineThreads();
        e.start(configured > 0 ? configured : DEFAULT_THREADS);
        return e;
    }

    /**
     * Search {@code fen}, and if the engine has died, replace it and try once more. A dead search
     * used to surface as an empty result, indistinguishable from a real "no move"; returning null
     * here means the engine could not be revived and the caller has already been told.
     */
    private Analysis analyseWithRestart(PikafishEngine eng, String fen) {
        try {
            return eng.analyse(fen, PikafishEngine.THINK_TIME_MS, 24, MULTI_PV);
        } catch (RuntimeException first) {
            Log.w(TAG, "engine search failed, restarting: " + first.getMessage());
            PikafishEngine fresh;
            try {
                PikafishEngine old = engine;
                engine = null;
                if (old != null) {
                    old.close();
                }
                fresh = startEngine();
                engine = fresh;
            } catch (Throwable t) {
                Log.e(TAG, "engine restart failed", t);
                if (overlay != null) {
                    overlay.showMessage("引擎已退出，请重开悬浮窗");
                }
                return null;
            }
            try {
                return fresh.analyse(fen, PikafishEngine.THINK_TIME_MS, 24, MULTI_PV);
            } catch (RuntimeException second) {
                Log.e(TAG, "engine search failed again", second);
                if (overlay != null) {
                    overlay.showMessage("引擎异常，请重开悬浮窗");
                }
                return null;
            }
        }
    }

    /**
     * Called by the floating 记错 button. Saves the last recommendation the player says was wrong,
     * with the frame it was read from, so it can be pulled over adb. Nothing is written until this
     * is tapped.
     */
    public void onWrongRequested() {
        executor.execute(() -> {
            BoardReading reading = lastReading;
            Analysis analysis = lastAnalysis;
            if (reading == null && analysis == null) {
                if (overlay != null) {
                    overlay.showMessage("还没有可记的结果，先点「支招」");
                }
                return;
            }
            StringBuilder reason = new StringBuilder("user-reported wrong move");
            if (analysis != null && analysis.best != null) {
                reason.append(": ").append(analysis.best.chinese)
                        .append(' ').append(analysis.best.uci);
            }
            java.io.File saved = Diagnostics.report(this, "overlay-wrong", reason.toString(),
                    reading, analysis, lastTranscript, lastFrame);
            if (overlay != null) {
                overlay.showMessage(saved != null ? "已记录：" + saved.getName() : "记录失败");
            }
        });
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
                runPipeline();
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
            reading = Recognition.readForPlayer(
                    recogniser(), mat, Advisor.getSettings().geometry());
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
            body.append("\n问题:");
            for (String p : problems) {
                body.append("\n· ").append(p);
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
     * <p>Run once per tap of the floating button. A frame whose board cannot be validated is
     * dumped for inspection and reported on the caption instead of being sent to the engine.
     */
    private void runPipeline() {
        ImageReader reader = imageReader;
        if (reader == null) {
            if (overlay != null) {
                overlay.showMessage("屏幕捕获未就绪");
            }
            return;
        }
        if (overlay != null) {
            overlay.showBubble("识别中…");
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
            reading = Recognition.readForPlayer(
                    recogniser(), mat, Advisor.getSettings().geometry());
        } finally {
            mat.release();
        }
        Advisor.publishReading(reading);

        // The board area must hold a plausible position before anything else happens.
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
            // Say which check failed rather than a bare "可能有误": the message is the only
            // clue the user has about whether to recalibrate, re-shoot or check the board.
            if (overlay != null) {
                overlay.showMessage("识别有误：" + problems.get(0));
            }
            return;
        }

        String fen = reading.toFen();
        PikafishEngine eng = engine;
        if (eng == null) {
            if (overlay != null) {
                overlay.showMessage("引擎未就绪");
            }
            return;
        }

        if (overlay != null) {
            overlay.showBubble("思考中…");
        }
        Analysis analysis = analyseWithRestart(eng, fen);
        if (analysis == null) {
            return;
        }
        // Keep this result until the next one, so 记错 can save exactly what was shown.
        remember(reading, analysis, engine, bmp);
        Advisor.publishAnalysis(analysis);
        MoveAdvice best = analysis.best;
        if (best == null) {
            Log.w(TAG, "no advice: fen=" + fen + " noLegalMoves=" + analysis.noLegalMoves
                    + " depth=" + analysis.depth + " nodes=" + analysis.nodes);
            if (overlay != null) {
                overlay.showMessage(analysis.noLegalMoves
                        ? "引擎没有给出走法（已经绝杀或将死）"
                        : "引擎没有给出可执行的着法");
            }
            return;
        }
        Log.i(TAG, "advice " + best.chinese + " score=" + best.scoreText() + " depth=" + analysis.depth);
        if (overlay != null) {
            // The move itself becomes the caption; showAdvice leaves it up.
            overlay.showAdvice(analysis);
        }
    }

    /**
     * Hold the last result for the 记错 button. {@code frame} is the exact capture the board was
     * recognised from; the previous frame, if any, is recycled.
     */
    private synchronized void remember(BoardReading reading, Analysis analysis,
                                       PikafishEngine eng, Bitmap frame) {
        Bitmap old = lastFrame;
        lastReading = reading;
        lastAnalysis = analysis;
        lastTranscript = eng != null ? new ArrayList<>(eng.lastExchange()) : null;
        lastFrame = frame;
        if (old != null && old != frame) {
            old.recycle();
        }
    }

    /** Sanity checks on a recognised board. */
    private List<String> validate(BoardReading r) {
        return BoardValidator.validate(r);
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
        Bitmap frame = lastFrame;
        lastFrame = null;
        if (frame != null) {
            frame.recycle();
        }
        lastReading = null;
        lastAnalysis = null;
        lastTranscript = null;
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
