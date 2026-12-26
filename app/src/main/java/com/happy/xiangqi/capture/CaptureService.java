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
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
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
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;

import androidx.core.app.NotificationCompat;

import com.happy.xiangqi.core.Advisor;
import com.happy.xiangqi.core.Settings;
import com.happy.xiangqi.engine.Analysis;
import com.happy.xiangqi.engine.MoveAdvice;
import com.happy.xiangqi.engine.PikafishEngine;
import com.happy.xiangqi.ui.MainActivity;
import com.happy.xiangqi.vision.AndroidTemplateSource;
import com.happy.xiangqi.vision.BoardFrameSampler;
import com.happy.xiangqi.vision.BoardGeometry;
import com.happy.xiangqi.vision.BoardReading;
import com.happy.xiangqi.vision.BoardRecogniser;
import com.happy.xiangqi.vision.BoardValidator;
import com.happy.xiangqi.vision.Recognition;
import com.happy.xiangqi.vision.TurnIndicator;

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
    /** Ask the engine for the single best move; deeper than MultiPV 2 at the same depth. */
    private static final int MULTI_PV = 1;
    /** Auto mode samples the screen at a fixed interval. */
    private static final long AUTO_CHECK_INTERVAL_MS = 2_000L;

    public static final String ACTION_START = "com.happy.xiangqi.START_CAPTURE";
    public static final String ACTION_STOP = "com.happy.xiangqi.STOP_CAPTURE";
    public static final String ACTION_RESTART_ENGINE = "com.happy.xiangqi.RESTART_ENGINE";
    public static final String ACTION_CLEAR_MARKS = "com.happy.xiangqi.CLEAR_MARKS";
    public static final String ACTION_REFRESH_MODES = "com.happy.xiangqi.REFRESH_MODES";
    public static final String EXTRA_RESULT_CODE = "resultCode";
    public static final String EXTRA_RESULT_DATA = "resultData";

    /** True while the foreground service exists, so the settings screen can restart its engine. */
    private static volatile boolean running;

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

    private final ShakeDetector shakeDetector = new ShakeDetector();
    private SensorManager sensorManager;
    private boolean shakeRegistered;
    private final SensorEventListener shakeListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            float x = event.values[0];
            float y = event.values[1];
            float z = event.values[2];
            if (shakeDetector.onSample(x, y, z, SystemClock.elapsedRealtime())) {
                Log.i(TAG, "shake triggered capture");
                onCaptureRequested();
            }
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {
        }
    };
    private volatile boolean autoEnabled;
    private final AutoTurnTracker autoTurns = new AutoTurnTracker();
    private final FrameChangeDetector autoFrameChanges = new FrameChangeDetector();
    /** Last recognised valid board; reused on ticks where only the turn indicator changed. */
    private volatile BoardReading autoLastReading;
    private final Runnable autoCheckTick = new Runnable() {
        @Override
        public void run() {
            if (!autoEnabled || !Advisor.getSettings().isAutoCapture() || projection == null) {
                return;
            }
            if (busy) {
                scheduleNextAutoCheck();
                return;
            }
            busy = true;
            executor.execute(() -> {
                try {
                    runAutoCheck();
                } catch (Throwable t) {
                    Log.w(TAG, "auto check failed", t);
                } finally {
                    busy = false;
                    // Re-arm on the handler thread at the fixed 2 s cadence.
                    handler.post(() -> {
                        if (autoEnabled && Advisor.getSettings().isAutoCapture()
                                && projection != null) {
                            scheduleNextAutoCheck();
                        }
                    });
                }
            });
        }
    };

    private void scheduleNextAutoCheck() {
        handler.removeCallbacks(autoCheckTick);
        handler.postDelayed(autoCheckTick, AUTO_CHECK_INTERVAL_MS);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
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
        } else if (ACTION_RESTART_ENGINE.equals(action)) {
            executor.execute(this::restartEngineNow);
        } else if (ACTION_CLEAR_MARKS.equals(action)) {
            if (overlay != null) {
                overlay.clearMarks();
            }
        } else if (ACTION_REFRESH_MODES.equals(action)) {
            applyTriggerModes();
        }
        return START_NOT_STICKY;
    }

    /**
     * Start or stop the optional trigger modes (shake, auto) to match Settings. Called after the
     * projection is ready and whenever the settings checkboxes change while running.
     */
    private void applyTriggerModes() {
        handler.post(() -> {
            Settings settings = Advisor.getSettings();
            if (settings.isShakeTrigger()) {
                registerShake();
            } else {
                unregisterShake();
            }
            boolean wantAuto = settings.isAutoCapture() && projection != null;
            if (wantAuto) {
                if (!autoEnabled) {
                    autoEnabled = true;
                    // The first valid board is only the baseline; a move changes it and triggers.
                    autoTurns.reset();
                    autoFrameChanges.reset();
                    autoLastReading = null;
                    scheduleNextAutoCheck();
                }
            } else {
                autoEnabled = false;
                autoTurns.reset();
                autoFrameChanges.reset();
                autoLastReading = null;
                handler.removeCallbacks(autoCheckTick);
            }
        });
    }

    private void registerShake() {
        if (shakeRegistered) {
            return;
        }
        if (sensorManager == null) {
            sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        }
        Sensor accelerometer = sensorManager != null
                ? sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) : null;
        if (accelerometer == null) {
            Log.w(TAG, "no accelerometer; shake trigger unavailable");
            return;
        }
        shakeDetector.reset();
        shakeRegistered = sensorManager.registerListener(
                shakeListener, accelerometer, SensorManager.SENSOR_DELAY_GAME, handler);
        if (!shakeRegistered) {
            Log.w(TAG, "could not register accelerometer listener");
        }
    }

    private void unregisterShake() {
        if (!shakeRegistered) {
            return;
        }
        if (sensorManager != null) {
            sensorManager.unregisterListener(shakeListener);
        }
        shakeRegistered = false;
        shakeDetector.reset();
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
        // Decoding the 33 templates is ~35-80 ms. Doing it now, while the user is still
        // switching back to the game, keeps it off the first tap.
        try {
            recogniser().load();
        } catch (Throwable t) {
            Log.e(TAG, "templates failed to load", t);
        }

        if (overlay != null) {
            overlay.showBubble("点击识别");
        }
        applyTriggerModes();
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
        e.start(PikafishEngine.resolveThreads(configured));
        return e;
    }

    /** Restart the engine with the thread count currently saved in Settings. */
    private void restartEngineNow() {
        if (projection == null) {
            return;
        }
        PikafishEngine old = engine;
        engine = null;
        if (old != null) {
            try {
                old.close();
            } catch (Exception ignored) {
            }
        }
        try {
            engine = startEngine();
            if (overlay != null) {
                overlay.showMessage("引擎已按新的线程数重启");
            }
        } catch (Throwable t) {
            Log.e(TAG, "engine restart failed", t);
            if (overlay != null) {
                overlay.showMessage("引擎重启失败：" + t.getMessage());
            }
        }
    }

    /**
     * Search {@code fen}, and if the engine has died, replace it and try once more. A dead search
     * used to surface as an empty result, indistinguishable from a real "no move"; returning null
     * here means the engine could not be revived and the caller has already been told.
     */
    private Analysis analyseWithRestart(PikafishEngine eng, String fen) {
        int depth = Advisor.getSettings().getSearchDepth();
        PikafishEngine local = eng;
        if (local == null) {
            try {
                local = startEngine();
                engine = local;
            } catch (Throwable t) {
                Log.e(TAG, "local engine could not start", t);
                if (overlay != null) {
                    overlay.showMessage("引擎不可用：" + t.getMessage());
                }
                return null;
            }
        }
        try {
            return local.analyseDepth(fen, depth, MULTI_PV);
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
                return fresh.analyseDepth(fen, depth, MULTI_PV);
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
        int frameW = bmp.getWidth();
        int frameH = bmp.getHeight();

        BoardReading reading;
        boolean ourTurn;
        Mat mat = BmpMat.toMat(bmp);
        try {
            reading = recogniseFrame(mat);
            ourTurn = TurnIndicator.isBottomPlayersTurn(mat, reading.geometry);
        } finally {
            mat.release();
            bmp.recycle();
        }

        // The board area must hold a plausible position before anything else happens.
        List<String> problems = validate(reading);
        if (!problems.isEmpty()) {
            Log.w(TAG, "recognition problems: " + problems);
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
        // Record the position, but only mark it as advised once this capture really asks for a
        // move; a tap during the opponent's turn must not silence the auto tick on our turn.
        autoTurns.noteSeen(fen, ourTurn);
        if (!ourTurn) {
            Log.i(TAG, "capture ignored: bottom player is not to move (opponent turn or replay)");
            if (overlay != null) {
                overlay.showMessage("还没轮到我方走棋（对方行棋或回放）");
            }
            return;
        }
        autoTurns.noteAdvised(fen);
        Advisor.publishReading(reading);
        if (overlay != null) {
            if (Advisor.getSettings().isShowRecognition()) {
                overlay.showMarks(reading, frameW, frameH);
            } else {
                overlay.clearMarks();
            }
        }
        advise(fen);
    }

    /**
     * Auto mode: sample every 2 s. Full recognition runs only when the board pixels changed;
     * on unchanged frames the turn indicator is still checked against the cached board, because
     * the opponent can move during their own countdown and then the countdown switches to us
     * without any further board change. Advice is requested once per position when the bottom
     * player's countdown is showing; the first valid board only establishes the baseline.
     */
    private void runAutoCheck() {
        ImageReader reader = imageReader;
        if (reader == null) {
            return;
        }
        Bitmap bmp = grabOnce(reader);
        if (bmp == null) {
            return;
        }
        int frameW = bmp.getWidth();
        int frameH = bmp.getHeight();
        Mat mat = BmpMat.toMat(bmp);
        try {
            BoardGeometry geometry = BoardGeometry.fromFractions(
                    frameW, frameH, Advisor.getSettings().geometry());
            byte[] snapshot = BoardFrameSampler.sample(mat, geometry);
            boolean boardPixelsChanged = snapshot == null || autoFrameChanges.observe(snapshot);
            BoardReading reading;
            boolean shouldAdvise;
            if (boardPixelsChanged) {
                boolean ourTurn;
                try {
                    reading = recogniseFrame(mat);
                    ourTurn = TurnIndicator.isBottomPlayersTurn(mat, reading.geometry);
                } catch (Throwable t) {
                    autoLastReading = null;
                    Log.w(TAG, "auto check recognition failed", t);
                    return;
                }
                List<String> problems = validate(reading);
                if (!problems.isEmpty()) {
                    autoLastReading = null;
                    Log.d(TAG, "auto check: no valid board (" + problems.get(0) + ")");
                    return;
                }
                String fen = reading.toFen();
                shouldAdvise = autoTurns.observeRecognition(fen, ourTurn);
                autoLastReading = reading;
                if (shouldAdvise) {
                    Log.i(TAG, "auto check: advise " + fen.split(" ")[0]);
                } else {
                    Log.d(TAG, "auto check: position " + fen.split(" ")[0]
                            + (ourTurn ? " already advised / settling" : " not our turn"));
                    return;
                }
            } else {
                reading = autoLastReading;
                if (reading == null) {
                    return;
                }
                boolean ourTurn = TurnIndicator.isBottomPlayersTurn(mat, reading.geometry);
                shouldAdvise = autoTurns.observeUnchangedFrame(ourTurn);
                if (!shouldAdvise) {
                    return;
                }
                Log.i(TAG, "auto check: our turn on unchanged board "
                        + reading.toFen().split(" ")[0]);
            }
            Advisor.publishReading(reading);
            if (overlay != null) {
                if (Advisor.getSettings().isShowRecognition()) {
                    overlay.showMarks(reading, frameW, frameH);
                } else {
                    overlay.clearMarks();
                }
            }
            advise(reading.toFen());
        } finally {
            mat.release();
            bmp.recycle();
        }
    }

    /** Decode one already-converted frame into a player-oriented board reading. */
    private BoardReading recogniseFrame(Mat mat) {
        return Recognition.readForPlayer(
                recogniser(), mat, Advisor.getSettings().geometry());
    }

    /** Search {@code fen} and put the recommendation (or failure) in the caption. */
    private void advise(String fen) {
        PikafishEngine eng = engine;
        if (overlay != null) {
            overlay.showBubble("本地思考中…");
        }
        Analysis analysis = analyseWithRestart(eng, fen);
        if (analysis == null) {
            return;
        }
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
            // The move itself becomes the caption; showAdvice leaves it up. The book lines were
            // already on screen a moment ago and stay under the recommendation.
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
        running = false;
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
        running = false;
        autoEnabled = false;
        autoTurns.reset();
        autoFrameChanges.reset();
        autoLastReading = null;
        if (handler != null) {
            handler.removeCallbacks(autoCheckTick);
        }
        unregisterShake();
        if (overlay != null) {
            overlay.destroy();
        }
        teardown();
        executor.shutdownNow();
        super.onDestroy();
    }

    /** True while the capture service is alive. */
    public static boolean isRunning() {
        return running;
    }

    /** Rebuild the engine with the current settings; a no-op while the service is not running. */
    public static void restartEngine(Context context) {
        if (!running) {
            return;
        }
        try {
            Intent i = new Intent(context, CaptureService.class);
            i.setAction(ACTION_RESTART_ENGINE);
            context.startService(i);
        } catch (Exception ignored) {
        }
    }

    /** Re-read the shake/timer settings; a no-op while the service is not running. */
    public static void refreshModes(Context context) {
        if (!running) {
            return;
        }
        try {
            Intent i = new Intent(context, CaptureService.class);
            i.setAction(ACTION_REFRESH_MODES);
            context.startService(i);
        } catch (Exception ignored) {
        }
    }

    /** Hide the recognition marks; a no-op while the service is not running. */
    public static void clearMarks(Context context) {
        if (!running) {
            return;
        }
        try {
            Intent i = new Intent(context, CaptureService.class);
            i.setAction(ACTION_CLEAR_MARKS);
            context.startService(i);
        } catch (Exception ignored) {
        }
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
