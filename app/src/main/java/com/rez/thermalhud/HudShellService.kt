package com.rez.thermalhud

import android.content.Context
import android.os.Process
import kotlin.system.exitProcess

/** Shizuku UserService: runs in a separate process with the shell uid (2000). */
class HudShellService() : IHudShell.Stub() {

    @Suppress("UNUSED_PARAMETER")
    constructor(context: Context) : this()

    private val shell = PersistentShell()
    private val thermal = ThermalReader(shell)
    private val fps = FpsProbe(shell)

    override fun destroy() {
        shell.close()
        exitProcess(0)
    }

    @Synchronized
    override fun sample(): String {
        val sb = StringBuilder()
        try {
            thermal.cpuTemp()?.let { sb.append("cpu=").append(it).append('\n') }
            sb.append("zone=").append(thermal.lastZone).append('\n')
        } catch (_: Throwable) {}
        try {
            val f = fps.sample()
            if (f != null) sb.append("fps=").append(f).append('\n')
            sb.append("src=").append(fps.method).append('\n')
            sb.append("pkg=").append(fps.pkg ?: "").append('\n')
            sb.append("layer=").append(fps.layer ?: "").append('\n')
        } catch (_: Throwable) {}
        return sb.toString()
    }

    override fun exec(cmd: String?): String {
        if (cmd.isNullOrBlank()) return ""
        return shell.run(cmd, 8000)
    }

    override fun uid(): Int = Process.myUid()
}
