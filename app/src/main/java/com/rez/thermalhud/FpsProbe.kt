package com.rez.thermalhud

import android.os.SystemClock

/**
 * Measures the REAL presented frame rate of the foreground app.
 *
 * 1. Primary: `dumpsys SurfaceFlinger --latency <layer>` for the foreground app's buffer layer
 *    (SurfaceView layer for games, or the activity's own layer). SurfaceFlinger keeps the last
 *    ~127 frames per layer with their actual present timestamps (CLOCK_MONOTONIC ns). We count the
 *    frames that were actually presented in the last second. Not the display refresh rate, not
 *    the overlay's own rate.
 * 2. Fallback: `service call SurfaceFlinger 1013` (display page-flip counter); the delta per second
 *    is the number of frames SurfaceFlinger really composited/presented on the display.
 * 3. Nothing works -> null (UI shows "--").
 */
class FpsProbe(private val sh: PersistentShell) {
    var pkg: String? = null; private set
    var layer: String? = null; private set
    var method: String = "none"; private set

    private var lastPkgCheck = 0L
    private var lastScan = 0L
    private var idleTicks = 0
    private var latencyEverWorked = false
    private var flipBroken = false
    private var lastFlip = -1L
    private var lastFlipT = 0L

    fun sample(): Double? {
        val now = SystemClock.uptimeMillis()
        if (pkg == null || now - lastPkgCheck > 2000) {
            lastPkgCheck = now
            val p = foregroundPackage()
            if (p != pkg) { pkg = p; layer = null; idleTicks = 0 }
        }
        val p = pkg
        if (p != null) {
            val needScan = layer == null && now - lastScan > 1500 ||
                idleTicks >= 2 && now - lastScan > 3000 ||
                now - lastScan > 20000
            if (needScan) { lastScan = now; scan(p) }
            val l = layer
            if (l != null) {
                val r = latency(l)
                if (r != null && r.valid > 0) {
                    latencyEverWorked = true
                    idleTicks = if (r.fps == 0) idleTicks + 1 else 0
                    method = "layer"
                    return r.fps.toDouble().coerceAtMost(MAX_FPS)
                } else {
                    layer = null
                }
            }
        }
        val f = flipFps()
        if (f != null) { method = "display"; return f.coerceAtMost(MAX_FPS) }
        method = "none"
        return null
    }

    // ---------------------------------------------------------------- foreground app

    private val pkgRe = Regex("""\s([a-zA-Z][\w]*(?:\.[\w]+)+)/[\w.$]+""")

    private fun foregroundPackage(): String? {
        val w = sh.run("dumpsys window displays | grep -E 'mFocusedApp=|mCurrentFocus='", 3000)
        pick(w, "mFocusedApp=")?.let { return it }
        pick(w, "mCurrentFocus=")?.let { return it }
        val a = sh.run("dumpsys activity activities | grep -E -m3 'topResumedActivity|ResumedActivity'", 3000)
        return pkgRe.find(a)?.groupValues?.get(1)
    }

    private fun pick(text: String, key: String): String? {
        for (line in text.lines()) {
            if (!line.contains(key)) continue
            val m = pkgRe.find(line.substring(line.indexOf(key))) ?: continue
            return m.groupValues[1]
        }
        return null
    }

    // ---------------------------------------------------------------- layer latency

    data class Lat(val fps: Int, val valid: Int, val newest: Long)

    private fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private fun scan(p: String) {
        val list = sh.run("dumpsys SurfaceFlinger --list", 4000)
        val cands = list.lines().map { it.trim() }.filter { n ->
            n.isNotEmpty() && n.contains(p) &&
                !n.startsWith("Bounds for") && !n.startsWith("Dim ") &&
                !n.startsWith("Background for") && !n.contains("Splash Screen") &&
                !n.startsWith("ActivityRecord") && !n.startsWith("Task=") &&
                !n.startsWith("WindowToken") && !n.contains("Letterbox") &&
                !n.startsWith("Display ") && n.length < 300
        }.distinct().sortedByDescending { if (it.startsWith("SurfaceView")) 2 else if (it.contains("BLAST")) 1 else 0 }
            .take(10)
        if (cands.isEmpty()) { layer = null; return }
        // One shell round-trip for all candidates.
        val script = StringBuilder()
        cands.forEachIndexed { i, n ->
            script.append("echo '@@HUD$i'; dumpsys SurfaceFlinger --latency ").append(quote(n)).append('\n')
        }
        val out = sh.run(script.toString(), 5000)
        var best: String? = null
        var bestScore = -1L
        val parts = out.split("@@HUD")
        for (part in parts) {
            val nl = part.indexOf('\n')
            if (nl <= 0) continue
            val idx = part.substring(0, nl).trim().toIntOrNull() ?: continue
            val r = parseLatency(part.substring(nl + 1)) ?: continue
            if (r.valid == 0) continue
            // prefer the layer presenting the most frames right now, then the most recent one
            val score = r.fps.toLong() * 1_000_000_000_000L + (r.newest / 1000L).coerceAtLeast(0)
            if (score > bestScore) { bestScore = score; best = cands.getOrNull(idx) }
        }
        layer = best
    }

    private fun latency(name: String): Lat? =
        parseLatency(sh.run("dumpsys SurfaceFlinger --latency " + quote(name), 3000))

    /**
     * Output: first line = refresh period (ns); then lines "desiredPresent actualPresent frameReady".
     * Pending/invalid entries are 0 or INT64_MAX.
     */
    private fun parseLatency(text: String): Lat? {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        if (lines[0].toLongOrNull() == null) return null
        val ts = ArrayList<Long>(128)
        for (k in 1 until lines.size) {
            val f = lines[k].split(Regex("\\s+"))
            if (f.size < 3) continue
            val actual = f[1].toLongOrNull() ?: continue
            val t = if (actual in 1 until Long.MAX_VALUE) actual else continue
            ts.add(t)
        }
        if (ts.isEmpty()) return Lat(0, 0, 0)
        ts.sort()
        // SurfaceFlinger timestamps are CLOCK_MONOTONIC, same as System.nanoTime().
        val now = System.nanoTime()
        val end = now - 40_000_000L          // leave room for fences still pending
        val start = end - 1_000_000_000L
        var count = 0
        var prev = Long.MIN_VALUE
        for (t in ts) {
            if (t == prev) continue
            prev = t
            if (t in (start + 1)..end) count++
        }
        return Lat(count, ts.size, ts.last())
    }

    // ---------------------------------------------------------------- display page flips

    private val flipRe = Regex("""Parcel\(\s*([0-9a-fA-F]{8})""")

    private fun flipFps(): Double? {
        if (flipBroken) return null
        val out = sh.run("service call SurfaceFlinger 1013", 2000)
        val m = flipRe.find(out)
        if (m == null || out.contains("Error", ignoreCase = true)) {
            flipBroken = true
            return null
        }
        val v = m.groupValues[1].toLong(16)
        val t = System.nanoTime()
        val prev = lastFlip
        val prevT = lastFlipT
        lastFlip = v; lastFlipT = t
        if (prev < 0 || t - prevT > 5_000_000_000L) return null
        var d = v - prev
        if (d < 0) d += 1L shl 32
        val dt = (t - prevT) / 1e9
        if (dt <= 0.2) return null
        return d / dt
    }

    companion object { const val MAX_FPS = 240.0 }
}
