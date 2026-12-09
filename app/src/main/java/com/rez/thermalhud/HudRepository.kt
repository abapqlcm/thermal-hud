package com.rez.thermalhud

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow

data class HudState(
    val fps: Double? = null,
    val cpu: Double? = null,
    val bat: Double? = null,
    val fpsSrc: String = "none",
    val pkg: String = "",
    val layer: String = "",
    val zone: String = "",
    val focus: String = "",
    val err: String = "",
    val fpsHist: FloatArray = FloatArray(0),
    val cpuHist: FloatArray = FloatArray(0),
    val batHist: FloatArray = FloatArray(0),
    val shizuku: Boolean = false,
    val stamp: Long = 0L,
)

/** Samples every second on a worker thread while started. */
object HudRepository {
    val state = MutableStateFlow(HudState())

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private lateinit var app: Context
    private val thermal by lazy { ThermalReader(ShizukuBridge.runner) }
    private val fpsProbe by lazy { FpsProbe(ShizukuBridge.runner, app.packageName) }

    /** Last foreground package that is not this app (target for diagnostics). */
    @Volatile var lastForeignPkg: String = ""
        private set
    private var running = false
    private var lastPkg = ""

    private const val HIST = 40
    private val fpsH = ArrayDeque<Float>()
    private val cpuH = ArrayDeque<Float>()
    private val batH = ArrayDeque<Float>()

    /** Runs work on the sampling thread (shell calls must never run on main). */
    fun post(r: () -> Unit) {
        val h = handler
        if (h != null) h.post(r) else Thread(r, "hud-exec").start()
    }

    @Synchronized
    fun start(ctx: Context) {
        app = ctx.applicationContext
        if (running) return
        running = true
        val t = HandlerThread("hud-sampler").also { it.start() }
        thread = t
        handler = Handler(t.looper)
        handler!!.post(tick)
    }

    @Synchronized
    fun stop() {
        running = false
        handler?.removeCallbacksAndMessages(null)
        thread?.quitSafely()
        thread = null
        handler = null
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val t0 = android.os.SystemClock.uptimeMillis()
            try { sampleOnce() } catch (_: Throwable) {}
            val spent = android.os.SystemClock.uptimeMillis() - t0
            handler?.postDelayed(this, (1000 - spent).coerceIn(150, 1000))
        }
    }

    private fun batteryTemp(): Double? {
        val i: Intent = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val t = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        return if (t == Int.MIN_VALUE) null else t / 10.0
    }

    private fun push(q: ArrayDeque<Float>, v: Double?) {
        q.addLast(v?.toFloat() ?: Float.NaN)
        while (q.size > HIST) q.removeFirst()
    }

    private var crash: String? = null

    private fun errs(stage: String, t: Throwable) {
        crash = "${FpsProbe.stamp()} $stage crashed: ${t.javaClass.simpleName}: ${t.message}"
        android.util.Log.w("ThermalHUD", "sample $stage", t)
    }

    private fun sampleOnce() {
        val bat = batteryTemp()
        val pm = app.getSystemService(PowerManager::class.java)
        val interactive = pm?.isInteractive ?: true
        var fps: Double? = null
        var cpu: Double? = null
        var src = "none"
        var pkg = ""
        var layer = ""
        var zone = ""
        var focus = ""
        var err = ""
        var shz = false
        if (interactive) {
            if (ShizukuBridge.shell == null) ShizukuBridgeRefresher.maybeRefresh()
            if (ShizukuBridge.shell != null) {
                shz = true
                try {
                    cpu = thermal.cpuTemp()
                    zone = thermal.lastZone
                } catch (t: Throwable) {
                    errs("cpu", t)
                }
                try {
                    fps = fpsProbe.sample()
                    src = fpsProbe.method
                    pkg = fpsProbe.pkg ?: ""
                    layer = if (src == "layer") fpsProbe.layer ?: "" else ""
                    focus = fpsProbe.focus ?: ""
                } catch (t: Throwable) {
                    errs("fps", t)
                }
                err = listOfNotNull(crash, fpsProbe.lastError, thermal.lastError).joinToString("\n")
            } else {
                err = "Shizuku shell not connected"
            }
            push(fpsH, fps); push(cpuH, cpu); push(batH, bat)
        }
        if (pkg.isNotEmpty() && pkg != app.packageName) lastForeignPkg = pkg
        state.value = HudState(
            fps = fps, cpu = cpu, bat = bat, fpsSrc = src, pkg = pkg, layer = layer, zone = zone,
            focus = focus, err = err,
            fpsHist = fpsH.toFloatArray(), cpuHist = cpuH.toFloatArray(), batHist = batH.toFloatArray(),
            shizuku = shz, stamp = System.currentTimeMillis(),
        )
        if (pkg.isNotEmpty() && pkg != lastPkg) {
            lastPkg = pkg
            if (Prefs.unlocked.value) ThermalController.applyGameMode(app, pkg)
        }
    }
}

/** Rate-limited re-bind attempts from the sampling thread. */
object ShizukuBridgeRefresher {
    private var last = 0L
    fun maybeRefresh() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - last < 5000) return
        last = now
        android.os.Handler(android.os.Looper.getMainLooper()).post { ShizukuBridge.refresh() }
    }
}
