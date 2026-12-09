package com.rez.thermalhud

import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * One long-lived `sh` process (running as the Shizuku shell uid) that executes commands
 * sequentially. Avoids spawning a new Shizuku process every second.
 */
class PersistentShell {
    private var proc: Process? = null
    private var out: OutputStream? = null
    private var inp: InputStream? = null
    private var seq = 0L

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
    }

    private fun isAlive(p: Process): Boolean = try {
        p.exitValue(); false
    } catch (e: IllegalThreadStateException) {
        true
    }

    @Synchronized
    fun run(cmd: String, timeoutMs: Long = 4000): String {
        return try {
            ensure()
            val marker = "__HUD_END_${++seq}__"
            val o = out!!
            val i = inp!!
            o.write("$cmd\necho\necho $marker\n".toByteArray())
            o.flush()
            val buf = ByteArrayOutputStream(8192)
            val tmp = ByteArray(32768)
            val mb = "$marker\n".toByteArray()
            val deadline = SystemClock.uptimeMillis() + timeoutMs
            while (true) {
                val avail = i.available()
                if (avail > 0) {
                    val n = i.read(tmp, 0, minOf(avail, tmp.size))
                    if (n < 0) { close(); return "" }
                    buf.write(tmp, 0, n)
                    if (endsWith(buf, mb)) {
                        val all = buf.toByteArray()
                        // strip "\n" + marker + "\n" added by our echo lines
                        var end = all.size - mb.size
                        if (end > 0 && all[end - 1] == '\n'.code.toByte()) end--
                        return String(all, 0, maxOf(end, 0), Charsets.UTF_8)
                    }
                } else {
                    if (SystemClock.uptimeMillis() > deadline) {
                        // Hung command: throw the shell away, a new one is started next time.
                        close()
                        return ""
                    }
                    val p = proc
                    if (p == null || !isAlive(p)) { close(); return "" }
                    Thread.sleep(3)
                }
            }
            ""
        } catch (t: Throwable) {
            close()
            ""
        }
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
