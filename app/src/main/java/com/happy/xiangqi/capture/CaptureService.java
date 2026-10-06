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
import com.happy.xiangqi.vision.BoardValidator;
import com.happy.xiangqi.vision.Recognition;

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
        overlay = new OverlayController(this, this::onCaptureRequested);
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
            // A tap that reads a board but fails validation is still archived: every 支招 is
            // recorded, so a bad reading can be reviewed too.
            Log.w(TAG, "reading fen=" + reading.toFen().split(" ")[0]
                    + " conf=" + reading.confidence + " flipped=" + reading.flipped
                    + " geo=" + reading.geometry);
            Diagnostics.record(this, "overlay", "识别有误：" + problems.get(0),
                    reading, null, null, bmp);
            bmp.recycle();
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
            Diagnostics.record(this, "overlay", "引擎未就绪", reading, null, null, bmp);
            bmp.recycle();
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
            Diagnostics.record(this, "overlay", "引擎异常", reading, null, null, bmp);
            bmp.recycle();
            return;
        }
        // Record every completed recommendation so it can be reviewed from the main screen, then
        // free the frame: nothing needs to be held after the record is written.
        PikafishEngine done = engine;
        List<String> transcript = done != null ? new ArrayList<>(done.lastExchange()) : null;
        Diagnostics.record(this, "overlay", "auto", reading, analysis, transcript, bmp);
        bmp.recycle();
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

    /** Sanity checks on a recognised board. */
    private List<String> validate(BoardReading r) {
        return BoardValidator.validate(r);
    }

    /**
     * Acquire one image and convert it to a bitmap.
     *
     * <p>The reader is only touched when the user taps a button, so while the app sits on a
     * position the producer fills its buffers with whatever was on the display when the queue
     * last filled; frames after that have nowhere to go and are dropped. Reading straight away
     * would hand back one of those older frames — a board from before the latest move, which the
     * engine then answers for and the player cannot play. Take the queued frame out of the way so
     * the producer can composite the screen as it is now, wait for that fresh frame, and keep the
     * old one only as a fallback for a screen that really is not repainting.
     */
    private Bitmap grabOnce(ImageReader reader) {
        Image stale = null;
        try {
            stale = reader.acquireLatestImage();
        } catch (Exception ignored) {
        }
        for (int attempt = 0; attempt < 12; attempt++) {
            Image image = null;
            try {
                image = reader.acquireLatestImage();
            } catch (Exception ignored) {
            }
            if (image != null) {
                if (stale != null) {
                    stale.close();
                }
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
                break;
            }
        }
        if (stale != null) {
            try {
                return BitmapConverter.toBitmap(stale);
            } finally {
                stale.close();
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
