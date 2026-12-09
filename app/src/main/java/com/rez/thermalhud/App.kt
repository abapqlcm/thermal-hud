package com.rez.thermalhud

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_SERVICE, "HUD service", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERT, "Thermal safety alerts", NotificationManager.IMPORTANCE_HIGH)
        )
        ShizukuBridge.init(this)
    }

    companion object {
        const val CH_SERVICE = "hud_service"
        const val CH_ALERT = "thermal_alert"
    }
}
