package com.rez.thermalhud

import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/** Output of one shell command. [err] is non-null when the command did not finish cleanly. */
class ShellResult(val out: String, val err: String?) {
    val ok get() = err == null

    /** Wire format used over the AIDL boundary (see IHudShell.execT). */
    fun encode(): String = if (err == null) out else "$ERR_PREFIX$err\n$out"

    companion object {
        const val ERR_PREFIX = "\u0001ERR "
        fun decode(s: String?): ShellResult {
            if (s == null) return ShellResult("", "binder call failed")
            if (!s.startsWith(ERR_PREFIX)) return ShellResult(s, null)
            val nl = s.indexOf('\n')
            return if (nl < 0) ShellResult("", s.substring(ERR_PREFIX.length))
            else ShellResult(s.substring(nl + 1), s.substring(ERR_PREFIX.length, nl))
        }
    }
}

/** Something that runs shell commands as the shell uid. */
interface ShellRunner {
    fun run(cmd: String, timeoutMs: Long): ShellResult
}

/**
 * One long-lived `sh` process (running as the Shizuku shell uid) that executes commands
 * sequentially. Avoids spawning a new Shizuku process every second.
 * Every command runs with stdin from /dev/null so it can never swallow the shell's own input
 * (the next command and our end marker).
 */
class PersistentShell : ShellRunner {
    private var proc: Process? = null
    private var out: OutputStream? = null
    private var inp: InputStream? = null
    private var seq = 0L
    private var startedAt = 0L

    private fun ensure() {
        val p = proc
        if (p != null && isAlive(p)) return
        close()
        val pb = ProcessBuilder("sh").redirectErrorStream(true)
        pb.environment()["PATH"] = "/system/bin:/system/xbin:/vendor/bin:/product/bin:/apex/com.android.runtime/bin"
        val np = pb.start()
        proc = np
        out = np.outputStream
        inp = np.inputStream
        startedAt = SystemClock.uptimeMillis()
    }

    private fun isAlive(p: Process): Boolean = try {
        p.exitValue(); false
    } catch (e: IllegalThreadStateException) {
        true
    }

    /** Legacy helper: output only. */
    fun runText(cmd: String, timeoutMs: Long = 4000): String = run(cmd, timeoutMs).out

    @Synchronized
    override fun run(cmd: String, timeoutMs: Long): ShellResult {
        val buf = ByteArrayOutputStream(8192)
        return try {
            ensure()
            // A freshly started shell gets extra time for its first command.
            val extra = if (SystemClock.uptimeMillis() - startedAt < 3000) 5000L else 0L
            val marker = "__HUD_END_${++seq}__"
            val o = out!!
            val i = inp!!
            o.write("{\n$cmd\n} </dev/null 2>&1\necho\necho $marker\n".toByteArray())
            o.flush()
            val tmp = ByteArray(32768)
            val mb = "$marker\n".toByteArray()
            val deadline = SystemClock.uptimeMillis() + timeoutMs + extra
            while (true) {
                val avail = i.available()
                if (avail > 0) {
                    val n = i.read(tmp, 0, minOf(avail, tmp.size))
                    if (n < 0) { close(); return ShellResult(text(buf, 0), "shell closed its output") }
                    buf.write(tmp, 0, n)
                    if (endsWith(buf, mb)) {
                        val all = buf.toByteArray()
                        // strip "\n" + marker + "\n" added by our echo lines
                        var end = all.size - mb.size
                        if (end > 0 && all[end - 1] == '\n'.code.toByte()) end--
                        return ShellResult(String(all, 0, maxOf(end, 0), Charsets.UTF_8), null)
                    }
                } else {
                    if (SystemClock.uptimeMillis() > deadline) {
                        // Hung command: throw the shell away, a new one is started next time.
                        close()
                        return ShellResult(text(buf, 4000), "timeout after ${timeoutMs + extra} ms: ${cmd.take(60)}")
                    }
                    val p = proc
                    if (p == null || !isAlive(p)) { close(); return ShellResult(text(buf, 4000), "shell process died") }
                    Thread.sleep(3)
                }
            }
            @Suppress("UNREACHABLE_CODE")
            ShellResult("", "unreachable")
        } catch (t: Throwable) {
            close()
            ShellResult(text(buf, 4000), "shell error: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun text(buf: ByteArrayOutputStream, max: Int): String {
        val s = String(buf.toByteArray(), Charsets.UTF_8)
        return if (max > 0 && s.length > max) s.take(max) else s
    }

    private fun endsWith(buf: ByteArrayOutputStream, suffix: ByteArray): Boolean {
        if (buf.size() < suffix.size) return false
        val a = buf.toByteArray()
        val off = a.size - suffix.size
        for (k in suffix.indices) if (a[off + k] != suffix[k]) return false
        return true
    }

    @Synchronized
    fun close() {
        try { out?.close() } catch (_: Throwable) {}
        try { proc?.destroy() } catch (_: Throwable) {}
        proc = null; out = null; inp = null
    }
}
