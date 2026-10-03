package com.happy.xiangqi.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.happy.xiangqi.core.Advisor
import com.happy.xiangqi.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Foreground service that owns the MediaProjection, shows a floating capture button and
 * runs the whole "screenshot -> recognise -> analyse -> advise" pipeline.
 *
 * The projection token can only be obtained from an Activity, so MainActivity obtains the
 * consent and then hands it to this service. Everything after that stays in the service,
 * which avoids cross-process plumbing.
 */
class CaptureService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var engine: com.happy.xiangqi.engine.PikafishEngine? = null

    /**
     * One recogniser for the life of the service: building it decodes and resizes all
     * piece templates, which is far too slow to repeat on every capture.
     */
    private val recogniser: com.happy.xiangqi.vision.BoardRecogniser by lazy {
        com.happy.xiangqi.vision.BoardRecogniser(
            com.happy.xiangqi.vision.AndroidTemplateSource(this)
        )
    }
    private var overlay: OverlayController? = null
    private var busy = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()
        overlay = OverlayController(this) { onCaptureRequested() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val code = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                @Suppress("DEPRECATION")
                val data = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
                if (code != 0 && data != null) {
                    scope.launch { startProjection(code, data) }
                } else {
                    Log.e(TAG, "missing projection token")
                    stopSelf()
                }
            }
            ACTION_STOP -> stopSelf()
        }
        return START_NOT_STICKY
    }

    // ------------------------------------------------------------------ setup
    private suspend fun startProjection(resultCode: Int, data: Intent) = withContext(Dispatchers.IO) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val p = runCatching { mpm.getMediaProjection(resultCode, data) }.getOrNull()
        if (p == null) {
            Log.e(TAG, "getMediaProjection returned null")
            stopSelf(); return@withContext
        }
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                Log.i(TAG, "projection stopped by the system")
                teardown()
                stopSelf()
            }
        }, handler)

        val (w, h) = screenSize()
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        imageReader = reader
        virtualDisplay = p.createVirtualDisplay(
            "xiangqi", w, h, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, handler
        )

        runCatching {
            val e = com.happy.xiangqi.engine.PikafishEngine(this@CaptureService)
            e.start(Advisor.settings.engineThreads.takeIf { it > 0 } ?: DEFAULT_THREADS)
            engine = e
        }.onFailure {
            Log.e(TAG, "engine failed to start", it)
            overlay?.showMessage("引擎启动失败：${it.message}")
        }

        overlay?.showBubble("点击识别")
        Log.i(TAG, "ready at ${w}x$h")
    }

    private fun screenSize(): Pair<Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.maximumWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    // --------------------------------------------------------------- pipeline
    /** Called by the floating button. */
    fun onCaptureRequested() {
        if (busy) return
        scope.launch {
            busy = true
            try {
                runPipeline()
            } catch (t: Throwable) {
                Log.e(TAG, "pipeline failed", t)
                overlay?.showMessage("出错了：${t.message ?: t::class.java.simpleName}")
            } finally {
                busy = false
            }
        }
    }

    private suspend fun runPipeline() {
        val reader = imageReader
        if (reader == null) { overlay?.showMessage("屏幕捕获未就绪"); return }
        overlay?.showBubble("识别中…")
        val bmp = withContext(Dispatchers.IO) { grabOnce(reader) }
        if (bmp == null) { overlay?.showMessage("截图失败，请重试"); return }

        val reading = com.happy.xiangqi.vision.BoardValidator.oriented(
            withContext(Dispatchers.Default) {
                val mat = com.happy.xiangqi.capture.BmpMat.toMat(bmp)
                try {
                    recogniser.recognise(
                        mat, Advisor.settings.playAsRed, Advisor.settings.geometry(),
                        flipped = !Advisor.settings.redAtBottom
                    )
                } finally {
                    mat.release()
                }
            }
        )
        Advisor.publishReading(reading)

        val problems = validate(reading)
        if (problems.isNotEmpty()) {
            Log.w(TAG, "recognition problems: $problems")
            // Say which check failed rather than a bare "可能有误": the message is the only
            // clue the user has about whether to recalibrate, re-shoot or check the board.
            overlay?.showMessage("识别有误：" + problems.first())
            return
        }

        val eng = engine
        if (eng == null) {
            overlay?.showMessage("引擎未就绪")
            return
        }

        overlay?.showBubble("思考中…")
        val fen = reading.toFen()
        val analysis = eng.analyse(fen, Advisor.settings.thinkTimeMs.toLong())
        Advisor.publishAnalysis(analysis)
        val best = analysis.best
        if (best == null) {
            overlay?.showMessage("引擎没有给出走法（可能已经绝杀或仅剩将死）")
            return
        }
        Log.i(TAG, "advice ${best.chinese} score=${best.scoreText()} depth=${analysis.depth}")
        overlay?.showAdvice(analysis)
    }

    /** Sanity checks on a recognised board. */
    private fun validate(r: com.happy.xiangqi.vision.BoardReading): List<String> =
        com.happy.xiangqi.vision.BoardValidator.validate(r)

    /** Acquire one image and convert to a bitmap. */
    private fun grabOnce(reader: ImageReader): Bitmap? {
        repeat(12) {
            val image: Image? = runCatching { reader.acquireLatestImage() }.getOrNull()
            if (image != null) {
                return try {
                    BitmapConverter.toBitmap(image)
                } finally {
                    image.close()
                }
            }
            Thread.sleep(25)
        }
        return null
    }

    // ------------------------------------------------------------------ misc
    private val handler by lazy { Handler(HandlerThread("cap").also { it.start() }.looper) }

    private fun startForegroundNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "屏幕捕获", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("象棋支招运行中")
            .setContentText("点击悬浮按钮即可识别棋盘并给出最佳走法")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    fun teardown() {
        runCatching { virtualDisplay?.release() }; virtualDisplay = null
        runCatching { imageReader?.close() }; imageReader = null
        runCatching { projection?.stop() }; projection = null
        runCatching { engine?.close() }; engine = null
    }

    override fun onDestroy() {
        overlay?.destroy()
        teardown()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CaptureService"
        private const val CHANNEL_ID = "capture"
        private const val NOTIFICATION_ID = 4711
        private const val DEFAULT_THREADS = 2

        const val ACTION_START = "com.happy.xiangqi.START_CAPTURE"
        const val ACTION_STOP = "com.happy.xiangqi.STOP_CAPTURE"
        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_RESULT_DATA = "resultData"

        fun start(context: Context, resultCode: Int, data: Intent) {
            val i = Intent(context, CaptureService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.startService(
                    Intent(context, CaptureService::class.java).apply { action = ACTION_STOP }
                )
            }
        }
    }
}
