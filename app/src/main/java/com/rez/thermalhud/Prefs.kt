package com.rez.thermalhud

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow

object Prefs {
    private lateinit var sp: SharedPreferences

    val scale = MutableStateFlow(1.0f)
    val unlocked = MutableStateFlow(false)
    val overlayOn = MutableStateFlow(false)

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("hud", Context.MODE_PRIVATE)
        scale.value = sp.getFloat("scale", 1.0f)
        unlocked.value = sp.getBoolean("unlocked", false)
    }

    fun setScale(v: Float) {
        val c = v.coerceIn(MIN_SCALE, MAX_SCALE)
        scale.value = c
        sp.edit().putFloat("scale", c).apply()
    }

    fun setUnlocked(v: Boolean) {
        unlocked.value = v
        sp.edit().putBoolean("unlocked", v).apply()
    }

    var pendingRestore: Boolean
        get() = sp.getBoolean("pendingRestore", false)
        set(v) { sp.edit().putBoolean("pendingRestore", v).apply() }

    var gameModePkgs: Set<String>
        get() = sp.getStringSet("gameModePkgs", emptySet())?.toSet() ?: emptySet()
        set(v) { sp.edit().putStringSet("gameModePkgs", v).apply() }

    var posX: Int
        get() = sp.getInt("x", 40)
        set(v) { sp.edit().putInt("x", v).apply() }
    var posY: Int
        get() = sp.getInt("y", 160)
        set(v) { sp.edit().putInt("y", v).apply() }

    var lastUnlockLog: String
        get() = sp.getString("unlockLog", "") ?: ""
        set(v) { sp.edit().putString("unlockLog", v).apply() }

    const val MIN_SCALE = 0.6f
    const val MAX_SCALE = 1.6f
}
