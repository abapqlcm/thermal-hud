package com.rez.thermalhud

import android.os.SystemClock

/**
 * Measures the REAL presented frame rate of the foreground app. Never the display refresh rate,
 * never the overlay's own rate. Sources, in order:
 *
 * 1. "layer": `dumpsys SurfaceFlinger --latency <layer>` for the foreground app's buffer layer
 *    (SurfaceView/BLAST layer for games, or the activity's own layer). SurfaceFlinger keeps the
 *    last ~127 frames per layer with their actual present timestamps (CLOCK_MONOTONIC ns); we
 *    count the frames presented in the last second.
 * 2. "gfxinfo": `dumpsys gfxinfo <pkg> framestats` (HWUI apps): frames with a FrameCompleted
 *    timestamp in the last second. Used only while the app is actually rendering through HWUI.
 * 3. "display": `service call SurfaceFlinger 1013` page-flip counter; delta per second is the
 *    number of frames SurfaceFlinger really presented on the display.
 * 4. Nothing works -> null (UI shows "--").
 *
 * Every source is retried with a back-off; nothing is disabled permanently.
 */
class FpsProbe(private val sh: ShellRunner, private val selfPkg: String) {
    @Volatile var pkg: String? = null; private set
    @Volatile var focus: String? = null; private set      // "pkg/activity" of the focused window
    @Volatile var layer: String? = null; private set
    @Volatile var method: String = "none"; private set
    @Volatile var lastError: String? = null; private set

    private var lastPkgCheck = 0L
    private var lastScan = 0L
    private var idleTicks = 0
    private var listCache: List<String> = emptyList()
    private var listAt = 0L
    private var gfxRetryAt = 0L
    private var flipRetryAt = 0L
    private var lastFlip = -1L
    private var lastFlipT = 0L

    private fun err(stage: String, msg: String?) {
        if (msg != null) lastError = "${stamp()} fps $stage: $msg"
    }

    fun sample(): Double? {
        val now = SystemClock.uptimeMillis()
        if (pkg == null || now - lastPkgCheck > 2000) {
            lastPkgCheck = now
            val p = foregroundPackage()
            if (p != null && p != pkg) { pkg = p; layer = null; idleTicks = 0; lastScan = 0L; gfxRetryAt = 0L }
            if (p == null && pkg == null) err("foreground", "no focused app found")
        }
        val p = pkg
        if (p != null) {
            val needScan = layer == null && now - lastScan > 2000 ||
                idleTicks >= 2 && now - lastScan > 3000 ||
                now - lastScan > 30_000
            if (needScan) { lastScan = now; scan(p) }
            val l = layer
            if (l != null) {
                val r = latency(l)
                if (r != null && r.valid > 0) {
                    idleTicks = if (r.fps == 0) idleTicks + 1 else 0
                    method = "layer"
                    return r.fps.toDouble().coerceAtMost(MAX_FPS)
                } else {
                    err("latency", "layer '$l' returned no frames")
                    layer = null
                }
            }
            if (now >= gfxRetryAt) {
                val g = gfxFps(p)
                if (g != null) { method = "gfxinfo"; return g.coerceAtMost(MAX_FPS) }
                gfxRetryAt = now + 5000
            }
        }
        val f = flipFps(now)
        if (f != null) { method = "display"; return f.coerceAtMost(MAX_FPS) }
        method = "none"
        return null
    }

    // ---------------------------------------------------------------- foreground app

    private fun foregroundPackage(): String? {
        var r = sh.run("dumpsys window displays | grep -E 'mCurrentFocus|mFocusedApp'", 6000)
        err("foreground", r.err)
        var c = pickFocus(r.out)
        if (c == null) {
            r = sh.run("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'", 8000)
            err("foreground", r.err)
            c = pickFocus(r.out)
        }
        if (c == null) {
            r = sh.run("dumpsys activity activities | grep -E -m3 'topResumedActivity|ResumedActivity'", 8000)
            err("foreground", r.err)
            c = COMPONENT_RE.find(r.out)?.let { it.groupValues[1] + "/" + it.groupValues[2] }
        }
        if (c == null) return null
        focus = c
        return c.substringBefore('/')
    }

    // ---------------------------------------------------------------- layer latency

    data class Lat(val fps: Int, val valid: Int, val newest: Long)

    private fun layerList(force: Boolean): List<String> {
        val now = SystemClock.uptimeMillis()
        if (!force && listCache.isNotEmpty() && now - listAt < 10_000) return listCache
        val r = sh.run("dumpsys SurfaceFlinger --list", 10_000)
        err("layer list", r.err)
        if (r.ok || listCache.isEmpty()) {
            listCache = r.out.lines().map { it.trim() }.filter { it.isNotEmpty() }
            listAt = now
        }
        return listCache
    }

    private fun scan(p: String) {
        var cands = candidates(layerList(false), p, focus)
        if (cands.isEmpty()) cands = candidates(layerList(true), p, focus)
        if (cands.isEmpty()) { layer = null; err("layer", "no SurfaceFlinger layer matches $p"); return }
        // One shell round-trip for all candidates.
        val script = StringBuilder()
        cands.forEachIndexed { i, n ->
            script.append("echo '@@HUD$i'; dumpsys SurfaceFlinger --latency ").append(quote(n)).append('\n')
        }
        val r = sh.run(script.toString(), 10_000)
        err("latency scan", r.err)
        var best: String? = null
        var bestScore = -1L
        for (part in r.out.split("@@HUD")) {
            val nl = part.indexOf('\n')
            if (nl <= 0) continue
            val idx = part.substring(0, nl).trim().toIntOrNull() ?: continue
            val lat = parseLatency(part.substring(nl + 1)) ?: continue
            if (lat.valid == 0) continue
            // prefer the layer presenting the most frames right now, then the most recent one
            val score = lat.fps.toLong() * 1_000_000_000_000L + (lat.newest / 1000L).coerceAtLeast(0)
            if (score > bestScore) { bestScore = score; best = cands.getOrNull(idx) }
        }
        if (best == null) err("layer", "${cands.size} candidate layers of $p have no present timestamps")
        layer = best
    }

    private fun latency(name: String): Lat? {
        val r = sh.run("dumpsys SurfaceFlinger --latency " + quote(name), 4000)
        err("latency", r.err)
        return parseLatency(r.out)
    }

    // ---------------------------------------------------------------- gfxinfo (HWUI apps)

    private fun gfxFps(p: String): Double? {
        if (p == selfPkg) return null
        val r = sh.run("dumpsys gfxinfo ${quote(p)} framestats", 5000)
        err("gfxinfo", r.err)
        val ts = parseFramestats(r.out)
        if (ts.isEmpty()) return null
        val now = System.nanoTime()
        // Only trust it while the app is really drawing via HWUI (a frame in the last 3 s);
        // otherwise a SurfaceView game would read as ~0 here.
        if (ts.max() < now - 3_000_000_000L) return null
        return countWindow(ts, now).toDouble()
    }

    // ---------------------------------------------------------------- display page flips

    private fun flipFps(nowMs: Long): Double? {
        if (nowMs < flipRetryAt) return null
        val r = sh.run("service call SurfaceFlinger 1013", 3000)
        val v = parseFlip(r.out)
        if (v == null) {
            err("flip 1013", r.err ?: "unexpected output: ${r.out.trim().take(100)}")
            flipRetryAt = nowMs + 10_000      // retry later, never permanently disabled
            lastFlip = -1
            return null
        }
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

    companion object {
        const val MAX_FPS = 240.0

        fun stamp(): String = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())

        val COMPONENT_RE = Regex("""([a-zA-Z][\w]*(?:\.[\w]+)+)/([\w.$]+)""")

        fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"

        /** "pkg/activity" from `dumpsys window` focus lines (mCurrentFocus preferred). */
        fun pickFocus(text: String): String? {
            for (key in listOf("mCurrentFocus=", "mFocusedApp=")) {
                for (line in text.lines()) {
                    val i = line.indexOf(key)
                    if (i < 0) continue
                    val rest = line.substring(i + key.length)
                    if (rest.startsWith("null")) continue
                    val m = COMPONENT_RE.find(rest) ?: continue
                    var act = m.groupValues[2]
                    if (act.startsWith(".")) act = m.groupValues[1] + act
                    return m.groupValues[1] + "/" + act
                }
            }
            return null
        }

        /** Candidate buffer layers of [p], best guesses first. */
        fun candidates(list: List<String>, p: String, focus: String?): List<String> {
            val act = focus?.substringAfter('/', "")?.takeIf { it.isNotEmpty() }
            return list.map { it.trim() }.filter { n ->
                n.isNotEmpty() && n.contains(p) &&
                    !n.startsWith("Bounds for") && !n.startsWith("Dim ") &&
                    !n.startsWith("Background for") && !n.contains("Splash Screen") &&
                    !n.startsWith("ActivityRecord") && !n.startsWith("Task=") &&
                    !n.startsWith("WindowToken") && !n.contains("Letterbox") &&
                    !n.startsWith("Display ") && !n.startsWith("Input") && n.length < 300
            }.distinct().sortedByDescending { n ->
                var s = 0
                if (n.startsWith("SurfaceView")) s += 4
                if (n.contains("BLAST")) s += 2
                if (act != null && n.contains(act)) s += 1
                s
            }.take(12)
        }

        /**
         * `--latency` output: first line = refresh period (ns); then lines
         * "desiredPresent actualPresent frameReady". Pending/invalid entries are 0 or INT64_MAX.
         */
        fun parseLatency(text: String): Lat? {
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) return null
            if (lines[0].toLongOrNull() == null) return null
            val ts = ArrayList<Long>(128)
            for (k in 1 until lines.size) {
                val f = lines[k].split(Regex("\\s+"))
                if (f.size < 3) continue
                val actual = f[1].toLongOrNull() ?: continue
                if (actual <= 0L || actual == Long.MAX_VALUE) continue
                ts.add(actual)
            }
            if (ts.isEmpty()) return Lat(0, 0, 0)
            ts.sort()
            return Lat(countWindow(ts, System.nanoTime()), ts.size, ts.last())
        }

        /** Distinct CLOCK_MONOTONIC timestamps in the last second (minus 40 ms for pending fences). */
        fun countWindow(ts: List<Long>, nowNs: Long): Int {
            val end = nowNs - 40_000_000L
            val start = end - 1_000_000_000L
            var count = 0
            var prev = Long.MIN_VALUE
            for (t in ts.sorted()) {
                if (t == prev) continue
                prev = t
                if (t in (start + 1)..end) count++
            }
            return count
        }

        /** FrameCompleted timestamps of normal (Flags == 0) frames in `gfxinfo framestats`. */
        fun parseFramestats(text: String): List<Long> {
            val out = ArrayList<Long>()
            var col = -1
            for (raw in text.lines()) {
                val line = raw.trim()
                if (line.isEmpty()) continue
                if (line.startsWith("Flags,")) {
                    col = line.split(',').indexOfFirst { it.trim() == "FrameCompleted" }
                    continue
                }
                if (line.startsWith("---PROFILEDATA---")) continue
                if (col < 0) continue
                val f = line.split(',')
                if (f.size <= col) { if (!line.first().isDigit()) col = -1; continue }
                if (f[0].trim() != "0") continue
                val t = f[col].trim().toLongOrNull() ?: continue
                if (t > 0) out.add(t)
            }
            return out
        }

        private val PARCEL_RE = Regex("""Parcel\((.*?)\)""", RegexOption.DOT_MATCHES_ALL)
        private val OFFSET_RE = Regex("""0x[0-9a-fA-F]+:""")
        private val QUOTED_RE = Regex("""'[^']*'""")
        private val WORD_RE = Regex("""\b([0-9a-fA-F]{8})\b""")

        /**
         * `service call SurfaceFlinger 1013` -> page flip counter. Handles the one-line form
         * "Result: Parcel(0000abcd    '....')" and the multi-line form with "0x00000000:" offsets.
         * Returns null on "Parcel(Error: ...)" or anything unparsable.
         */
        fun parseFlip(text: String): Long? {
            val body = PARCEL_RE.find(text)?.groupValues?.get(1) ?: return null
            if (body.contains("Error", ignoreCase = true)) return null
            val clean = QUOTED_RE.replace(OFFSET_RE.replace(body, " "), " ")
            val w = WORD_RE.find(clean)?.groupValues?.get(1) ?: return null
            return w.toLong(16)
        }
    }
}
