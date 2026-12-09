package com.rez.thermalhud

import android.content.Context
import android.os.Process
import kotlin.system.exitProcess

/**
 * Shizuku UserService: runs in a separate process with the shell uid (2000).
 * Two independent shells: one for the 1 Hz sampler, one for everything else (thermal unlock,
 * diagnostics), so a slow diagnostic command never stalls sampling and vice versa.
 * Since 1.0.1 all parsing happens in the app process, where errors are visible.
 */
class HudShellService() : IHudShell.Stub() {

    @Suppress("UNUSED_PARAMETER")
    constructor(context: Context) : this()

    private val main = PersistentShell()
    private val aux = PersistentShell()

    override fun destroy() {
        main.close()
        aux.close()
        exitProcess(0)
    }

    override fun sample(): String = ""

    override fun exec(cmd: String?): String {
        if (cmd.isNullOrBlank()) return ""
        return aux.run(cmd, 8000).out
    }

    override fun execT(cmd: String?, timeoutMs: Long): String {
        if (cmd.isNullOrBlank()) return ""
        return main.run(cmd, timeoutMs.coerceIn(500L, 60_000L)).encode()
    }

    override fun execAux(cmd: String?, timeoutMs: Long): String {
        if (cmd.isNullOrBlank()) return ""
        return aux.run(cmd, timeoutMs.coerceIn(500L, 60_000L)).encode()
    }

    override fun uid(): Int = Process.myUid()
}
