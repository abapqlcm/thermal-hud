package com.rez.thermalhud

import android.content.Context

/**
 * Shell-level (no root) thermal unlock via Shizuku:
 *  - cmd thermalservice override-status 0   (restore: cmd thermalservice reset)
 *  - cmd power set-fixed-performance-mode-enabled true|false
 *  - cmd game mode performance <foreground pkg>  (restore: standard)
 * Kernel-level Xiaomi/MediaTek throttling is NOT affected (needs root).
 */
object ThermalController {

    private fun run(cmd: String): String {
        val out = ShizukuBridge.exec("$cmd 2>&1; echo \"rc=\$?\"") ?: return "no shell"
        return out.trim().lines().filter { it.isNotBlank() }.joinToString(" | ").take(160)
    }

    /** Must be called on a worker thread. Returns a short log. */
    @Synchronized
    fun enable(ctx: Context): Boolean {
        if (ShizukuBridge.shell == null) {
            Prefs.lastUnlockLog = "Shizuku not connected"
            return false
        }
        val log = StringBuilder()
        log.append("thermalservice: ").append(run("cmd thermalservice override-status 0")).append('\n')
        log.append("fixed-perf: ").append(run("cmd power set-fixed-performance-mode-enabled true")).append('\n')
        Prefs.lastUnlockLog = log.toString().trim()
        Prefs.pendingRestore = false
        val pkg = HudRepository.state.value.pkg
        if (pkg.isNotEmpty()) applyGameMode(ctx, pkg)
        return true
    }

    fun applyGameMode(ctx: Context, pkg: String) {
        if (pkg == ctx.packageName || pkg.startsWith("com.android.systemui") || pkg.contains("launcher") ||
            pkg == "com.miui.home") return
        if (ShizukuBridge.shell == null) return
        val r = run("cmd game mode performance $pkg")
        if (!r.contains("rc=0")) return
        Prefs.gameModePkgs = Prefs.gameModePkgs + pkg
    }

    /** Must be called on a worker thread. */
    @Synchronized
    fun restore(): Boolean {
        if (ShizukuBridge.shell == null) {
            Prefs.pendingRestore = true
            return false
        }
        val log = StringBuilder("restored: ")
        log.append("thermalservice ").append(run("cmd thermalservice reset")).append('\n')
        log.append("fixed-perf ").append(run("cmd power set-fixed-performance-mode-enabled false"))
        for (p in Prefs.gameModePkgs) run("cmd game mode standard $p")
        Prefs.gameModePkgs = emptySet()
        Prefs.pendingRestore = false
        Prefs.lastUnlockLog = log.toString().trim()
        return true
    }
}
