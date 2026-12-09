package com.rez.thermalhud

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Foreground service: owns the overlay window, the sampler, and the battery-temperature
 * safety watchdog for the thermal unlock.
 */
class HudService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wm: WindowManager? = null
    private var view: HudOverlayView? = null
    private var tripped = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        startFg()
        HudRepository.start(this)
        ShizukuBridge.onReady = {
            if (Prefs.pendingRestore && !Prefs.unlocked.value) HudRepository.post { ThermalController.restore() }
        }
        scope.launch {
            HudRepository.state.collect { st ->
                view?.update(st)
                watchdog(st)
            }
        }
        scope.launch {
            Prefs.scale.collect { s -> view?.setHudScale(s) }
        }
        scope.launch {
            combine(Prefs.overlayOn, Prefs.unlocked) { a, b -> a || b }.collect { needed ->
                if (!needed) stopSelf() else updateNotification()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SHOW -> showOverlay()
            ACTION_HIDE -> hideOverlay()
            ACTION_UNLOCK_ON -> {
                tripped = false
                HudRepository.post {
                    val ok = ThermalController.enable(this)
                    if (!ok) Prefs.setUnlocked(false)
                }
            }
            ACTION_UNLOCK_OFF -> Thread { ThermalController.restore() }.start()
            ACTION_STOP -> {
                Prefs.overlayOn.value = false
                if (Prefs.unlocked.value) {
                    Prefs.setUnlocked(false)
                    Thread { ThermalController.restore() }.start()
                }
                hideOverlay()
                stopSelf()
            }
            null -> {
                // Restarted by the system after being killed: keep the watchdog alive.
                if (Prefs.overlayOn.value) showOverlay()
            }
        }
        return START_STICKY
    }

    private fun watchdog(st: HudState) {
        val b = st.bat ?: return
        if (Prefs.unlocked.value && b >= LIMIT_C && !tripped) {
            tripped = true
            Prefs.setUnlocked(false)
            Thread { ThermalController.restore() }.start()
            val n = NotificationCompat.Builder(this, App.CH_ALERT)
                .setSmallIcon(R.drawable.ic_stat_hud)
                .setContentTitle("Thermal unlock turned off")
                .setContentText(String.format("Battery reached %.1f °C. Normal thermal control restored.", b))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(openApp())
                .build()
            try { getSystemService(NotificationManager::class.java).notify(2, n) } catch (_: Throwable) {}
        }
        if (!Prefs.unlocked.value) tripped = false
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun buildNotification(): Notification {
        val text = buildString {
            append(if (Prefs.overlayOn.value) "Overlay on" else "Overlay off")
            if (Prefs.unlocked.value) append(" · Thermal unlock ON (auto-off at 45 °C battery)")
        }
        val stop = PendingIntent.getService(
            this, 1, Intent(this, HudService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, App.CH_SERVICE)
            .setSmallIcon(R.drawable.ic_stat_hud)
            .setContentTitle("Thermal HUD")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openApp())
            .addAction(0, "Stop", stop)
            .build()
    }

    private fun startFg() {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, 1, buildNotification(), type)
    }

    private fun updateNotification() {
        try { getSystemService(NotificationManager::class.java).notify(1, buildNotification()) } catch (_: Throwable) {}
    }

    private fun showOverlay() {
        if (view != null) { Prefs.overlayOn.value = true; return }
        if (!Settings.canDrawOverlays(this)) { Prefs.overlayOn.value = false; return }
        val w = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = Prefs.posX
        lp.y = Prefs.posY
        lp.title = "ThermalHUD"
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val v = HudOverlayView(this, w, lp)
        v.setHudScale(Prefs.scale.value)
        v.update(HudRepository.state.value)
        try {
            w.addView(v, lp)
            wm = w; view = v
            Prefs.overlayOn.value = true
            updateNotification()
        } catch (t: Throwable) {
            Prefs.overlayOn.value = false
        }
    }

    private fun hideOverlay() {
        val v = view ?: run { Prefs.overlayOn.value = false; return }
        try { wm?.removeView(v) } catch (_: Throwable) {}
        view = null
        Prefs.overlayOn.value = false
    }

    override fun onDestroy() {
        running = false
        if (Prefs.unlocked.value) {
            Prefs.setUnlocked(false)
            Thread { ThermalController.restore() }.start()
        }
        hideOverlay()
        scope.cancel()
        HudRepository.stop()
        ShizukuBridge.onReady = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_SHOW = "show"
        const val ACTION_HIDE = "hide"
        const val ACTION_UNLOCK_ON = "unlock_on"
        const val ACTION_UNLOCK_OFF = "unlock_off"
        const val ACTION_STOP = "stop"
        const val LIMIT_C = 45.0

        @Volatile
        var running = false
            private set

        fun send(ctx: Context, action: String) {
            when (action) {
                ACTION_SHOW -> Prefs.overlayOn.value = true
                ACTION_UNLOCK_ON -> Prefs.setUnlocked(true)
                ACTION_UNLOCK_OFF -> Prefs.setUnlocked(false)
            }
            val i = Intent(ctx, HudService::class.java).setAction(action)
            androidx.core.content.ContextCompat.startForegroundService(ctx, i)
        }
    }
}
