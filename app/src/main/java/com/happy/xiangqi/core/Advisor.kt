package com.happy.xiangqi.core

import android.content.Context
import android.content.SharedPreferences
import com.happy.xiangqi.engine.Analysis
import com.happy.xiangqi.vision.BoardGeometry
import com.happy.xiangqi.vision.BoardReading

/** User-tunable settings, persisted in SharedPreferences. */
class Settings(ctx: Context) {
    private val sp: SharedPreferences =
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Analysis budget per tap, in milliseconds. */
    var thinkTimeMs: Int
        get() = sp.getInt("think_ms", 1200)
        set(v) = sp.edit().putInt("think_ms", v.coerceIn(300, 10000)).apply()

    /** Which side the app is advising. */
    var playAsRed: Boolean
        get() = sp.getBoolean("play_red", true)
        set(v) = sp.edit().putBoolean("play_red", v).apply()

    /**
     * Whether red's back rank is at the bottom of the capture. Games played with the board
     * the other way round (for example when the app rotates the position) have to be read
     * with this off, otherwise the FEN comes out as the position mirrored top to bottom.
     */
    var redAtBottom: Boolean
        get() = sp.getBoolean("red_bottom", true)
        set(v) = sp.edit().putBoolean("red_bottom", v).apply()

    /** Keep the floating button on screen. */
    var floatingButton: Boolean
        get() = sp.getBoolean("floating", true)
        set(v) = sp.edit().putBoolean("floating", v).apply()

    var showAlternatives: Boolean
        get() = sp.getBoolean("alternatives", true)
        set(v) = sp.edit().putBoolean("alternatives", v).apply()

    /** Keep analysing every time a screenshot is taken, or only when tapped. */
    var autoAnalyse: Boolean
        get() = sp.getBoolean("auto", false)
        set(v) = sp.edit().putBoolean("auto", v).apply()

    var engineThreads: Int
        get() = sp.getInt("threads", 0)
        set(v) = sp.edit().putInt("threads", v).apply()

    /** Calibration overrides, stored as fractions; null means use the built-in default. */
    var customGeometry: BoardGeometry?
        get() {
            if (!sp.contains("geo")) return null
            return BoardGeometry(
                sp.getFloat("gx", 0f).toDouble(),
                sp.getFloat("gy", 0f).toDouble(),
                sp.getFloat("gw", 0f).toDouble(),
                sp.getFloat("gh", 0f).toDouble()
            )
        }
        set(v) {
            if (v == null) {
                sp.edit().remove("geo").remove("gx").remove("gy").remove("gw").remove("gh").apply()
            } else {
                sp.edit()
                    .putFloat("gx", v.originX.toFloat()).putFloat("gy", v.originY.toFloat())
                    .putFloat("gw", v.stepX.toFloat()).putFloat("gh", v.stepY.toFloat())
                    .putBoolean("geo", true).apply()
            }
        }

    fun geometry(): BoardGeometry = customGeometry ?: BoardGeometry.DEFAULT
}

/** Process-wide singletons shared by the activity, the service and the overlays. */
object Advisor {
    lateinit var settings: Settings
        private set

    @Volatile var lastReading: BoardReading? = null
        private set

    @Volatile var lastAnalysis: Analysis? = null
        private set

    fun init(context: Context) {
        if (!::settings.isInitialized) settings = Settings(context.applicationContext)
    }

    fun publishReading(r: BoardReading) { lastReading = r }
    fun publishAnalysis(a: Analysis) { lastAnalysis = a }
}
