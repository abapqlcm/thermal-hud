package com.rez.thermalhud

import java.io.File

/**
 * Reads CPU temperature from /sys/class/thermal. Picks every zone whose type looks like a CPU
 * sensor (cpu*, soc_max, mtktscpu, cpu-*-*, tsens cpu...) and returns the hottest.
 * Works from the Shizuku shell uid; in the app process it is a best-effort fallback
 * (Android 14 SELinux usually denies untrusted apps).
 */
class ThermalReader(private val shell: PersistentShell? = null) {
    data class Zone(val path: String, val type: String)

    private var zones: List<Zone>? = null
    var lastZone: String = ""
        private set

    private fun readText(path: String): String? {
        try {
            return File(path).readText().trim()
        } catch (_: Throwable) {}
        val sh = shell ?: return null
        val r = sh.run("cat '$path' 2>/dev/null", 1500).trim()
        return r.ifEmpty { null }
    }

    private fun discover(): List<Zone> {
        val all = ArrayList<Zone>()
        val dir = File("/sys/class/thermal")
        val names = try { dir.list()?.toList() } catch (_: Throwable) { null }
        if (names != null && names.isNotEmpty()) {
            for (n in names) {
                if (!n.startsWith("thermal_zone")) continue
                val p = "/sys/class/thermal/$n"
                val t = readText("$p/type") ?: continue
                all.add(Zone("$p/temp", t))
            }
        } else if (shell != null) {
            val out = shell.run(
                "for z in /sys/class/thermal/thermal_zone*; do echo \"\$z|\$(cat \$z/type 2>/dev/null)\"; done",
                3000
            )
            for (line in out.lines()) {
                val i = line.indexOf('|')
                if (i <= 0) continue
                val t = line.substring(i + 1).trim()
                if (t.isNotEmpty()) all.add(Zone(line.substring(0, i).trim() + "/temp", t))
            }
        }
        val cpu = all.filter { isCpu(it.type) }
        if (cpu.isNotEmpty()) return cpu
        return all.filter {
            val t = it.type.lowercase()
            t.contains("soc") || t.contains("tsens") || t == "ap" || t.contains("cluster")
        }
    }

    private fun isCpu(type: String): Boolean {
        val t = type.lowercase()
        if (t.contains("cpufreq") || t.contains("usb") || t.contains("batt")) return false
        return t.contains("cpu") || t == "soc_max" || t.contains("mtktscpu") ||
            t.startsWith("cpu-") || t.contains("cpuss") || t.contains("apc") && t.contains("tsens")
    }

    /** Hottest CPU zone in °C, or null. */
    fun cpuTemp(): Double? {
        var z = zones
        if (z == null || z.isEmpty()) {
            z = discover()
            zones = z
            if (z.isEmpty()) return null
        }
        var best: Double? = null
        var bestType = ""
        for (zone in z) {
            val raw = readText(zone.path)?.toDoubleOrNull() ?: continue
            val c = normalize(raw) ?: continue
            if (best == null || c > best) { best = c; bestType = zone.type }
        }
        if (best == null) zones = null // rediscover next time
        lastZone = bestType
        return best
    }

    companion object {
        fun normalize(raw: Double): Double? {
            val c = when {
                raw >= 1000.0 || raw <= -1000.0 -> raw / 1000.0   // millidegrees
                raw >= 200.0 -> raw / 10.0                        // decidegrees
                else -> raw
            }
            return if (c in 1.0..150.0) c else null
        }
    }
}
