package com.rez.thermalhud

import android.os.Build

/** "Run diagnostics": raw shell output of every probe, for copy/share. Worker thread only. */
object Diagnostics {
    private const val SECTION_MAX = 6000
    private const val TOTAL_MAX = 48_000

    fun run(selfPkg: String): String {
        val st = HudRepository.state.value
        val sb = StringBuilder()
        sb.append("Thermal HUD ").append(BuildConfig.VERSION_NAME).append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append(" · Android ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n")
        sb.append("Time: ").append(FpsProbe.stamp()).append('\n')
        sb.append("Shizuku: ").append(ShizukuBridge.status.value).append(" uid=").append(ShizukuBridge.shellUid.value).append('\n')
        sb.append("Sampler: fps=").append(st.fps ?: "--").append(" src=").append(st.fpsSrc)
            .append(" pkg=").append(st.pkg.ifEmpty { "-" }).append(" layer=").append(st.layer.ifEmpty { "-" })
            .append(" cpu=").append(st.cpu ?: "--").append(" zone=").append(st.zone.ifEmpty { "-" }).append('\n')
        if (st.err.isNotEmpty()) sb.append("Last error:\n").append(st.err).append('\n')
        if (ShizukuBridge.shell == null) {
            sb.append("\nShizuku shell not connected; nothing else to run.\n")
            return sb.toString()
        }

        fun section(title: String, cmd: String, timeout: Long = 15_000): String {
            val r = ShizukuBridge.execAux(cmd, timeout)
            var out = r.out.trimEnd()
            if (out.length > SECTION_MAX) out = out.take(SECTION_MAX) + "\n… (truncated, ${r.out.length} chars)"
            sb.append("\n### ").append(title).append("\n$ ").append(cmd.trim().replace("\n", "\n  ")).append('\n')
            sb.append(out.ifEmpty { "(no output)" }).append('\n')
            if (r.err != null) sb.append("!! ").append(r.err).append('\n')
            return r.out
        }

        section("identity", "id; getenforce")
        section(
            "thermal zones (first 60): name|type|temp",
            "i=0; for z in /sys/class/thermal/thermal_zone*; do i=\$((i+1)); [ \$i -gt 60 ] && break; " +
                "echo \"\${z##*/}|\$(cat \$z/type 2>&1)|\$(cat \$z/temp 2>&1)\"; done; " +
                "ls /proc/mtktz 2>&1 | head -20"
        )
        val focusOut = section("focus", "dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'")
        val focus = FpsProbe.pickFocus(focusOut)
        // When this screen is open the focused app is Thermal HUD itself: target the last other app.
        val pkg = HudRepository.lastForeignPkg.ifEmpty { focus?.substringBefore('/') ?: selfPkg }
        sb.append("\nTarget package: ").append(pkg).append(if (pkg == selfPkg) " (this app)" else "").append('\n')
        val q = FpsProbe.quote(pkg)
        val listOut = section("layers matching $pkg", "dumpsys SurfaceFlinger --list | grep -i -F $q | head -20")
        val cand = FpsProbe.candidates(listOut.lines(), pkg, if (focus?.startsWith("$pkg/") == true) focus else null).firstOrNull()
        if (cand != null) {
            val cq = FpsProbe.quote(cand)
            section(
                "latency of first candidate: $cand",
                "dumpsys SurfaceFlinger --latency $cq | head -5; echo \"lines: \$(dumpsys SurfaceFlinger --latency $cq | wc -l)\""
            )
            val all = ShizukuBridge.execAux("dumpsys SurfaceFlinger --latency $cq", 15_000)
            val lat = FpsProbe.parseLatency(all.out)
            sb.append("parsed: ").append(lat?.let { "fps(last 1 s)=${it.fps} validFrames=${it.valid}" } ?: "unparsable")
                .append(all.err?.let { " !! $it" } ?: "").append('\n')
        } else {
            sb.append("\n### latency\n(no candidate layer for $pkg)\n")
        }
        val flip = section("page flip counter (1 s apart)", "service call SurfaceFlinger 1013; sleep 1; service call SurfaceFlinger 1013")
        val flips = Regex("""Result:[^\n]*(?:\n\s+0x[^\n]*)*""").findAll(flip).mapNotNull { FpsProbe.parseFlip(it.value) }.toList()
        sb.append("parsed: ").append(if (flips.size == 2) "${flips[0]} -> ${flips[1]} (delta ${flips[1] - flips[0]})" else flips.toString()).append('\n')
        val gfx = section("gfxinfo framestats", "dumpsys gfxinfo $q framestats | head -20")
        sb.append("framestats rows in head: ").append(FpsProbe.parseFramestats(gfx).size).append('\n')

        return if (sb.length > TOTAL_MAX) sb.substring(0, TOTAL_MAX) + "\n… (report truncated)" else sb.toString()
    }
}
