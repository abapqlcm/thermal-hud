package com.rez.thermalhud

import android.os.SystemClock

/**
 * CPU temperature via the Shizuku shell (the app's own uid is denied by SELinux on Android 14).
 *
 * Discovery: one batched shell command lists every thermal zone as "path|type|temp"
 * (/sys/class/thermal, falling back to /sys/devices/virtual/thermal), plus MediaTek's
 * /proc/mtktz/mtktscpu when present. Zones whose type looks like a CPU sensor are used; if none
 * match, the hottest plausible non-battery/charger/modem zone is used and labelled as such.
 * Each sample reads only the chosen zones, again in one shell call.
 */
class ThermalReader(private val sh: ShellRunner) {
    data class Zone(val path: String, val type: String)

    private var zones: List<Zone>? = null
    private var fallbackAll = false
    private var lastDiscover = 0L
    var lastZone: String = ""
        private set
    var lastError: String? = null
        private set

    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private fun discover(): List<Zone> {
        val cmd = """
            found=0
            for d in /sys/class/thermal /sys/devices/virtual/thermal; do
              for z in ${'$'}d/thermal_zone*; do
                [ -e "${'$'}z/temp" ] || continue
                found=1
                echo "Z|${'$'}z/temp|${'$'}(cat ${'$'}z/type 2>&1)|${'$'}(cat ${'$'}z/temp 2>&1)"
              done
              [ ${'$'}found = 1 ] && break
            done
            for f in /proc/mtktz/mtktscpu /proc/mtktz/mtktsAP; do
              [ -e "${'$'}f" ] && echo "Z|${'$'}f|${'$'}{f##*/}|${'$'}(cat ${'$'}f 2>&1 | head -1)"
            done
            echo "Z_END"
        """.trimIndent()
        val r = sh.run(cmd, 8000)
        if (!r.ok) lastError = FpsProbe.stamp() + " cpu discover: ${r.err}"
        val all = ArrayList<Zone>()
        val plausible = HashMap<String, Double>()
        var denied = 0
        for (line in r.out.lines()) {
            if (!line.startsWith("Z|")) continue
            val f = line.split('|')
            if (f.size < 4) continue
            val path = f[1].trim(); val type = f[2].trim(); val temp = f[3].trim()
            if (type.contains("denied", true) || temp.contains("denied", true)) { denied++; continue }
            if (type.isEmpty()) continue
            all.add(Zone(path, type))
            temp.toDoubleOrNull()?.let { normalize(it) }?.let { plausible[path] = it }
        }
        if (all.isEmpty()) {
            if (r.ok) lastError = FpsProbe.stamp() + if (denied > 0) " cpu: permission denied on $denied thermal zones" else
                " cpu: no thermal zones found (${r.out.take(120).replace('\n', ' ')})"
            return emptyList()
        }
        val cpu = all.filter { isCpu(it.type) && plausible.containsKey(it.path) }
        if (cpu.isNotEmpty()) { fallbackAll = false; return cpu }
        val cpu2 = all.filter { isCpu(it.type) }
        if (cpu2.isNotEmpty()) { fallbackAll = false; return cpu2 }
        // No CPU-named zone: hottest plausible zone that is not battery/charger/radio/ambient.
        fallbackAll = true
        return all.filter { plausible.containsKey(it.path) && !isExcluded(it.type) }
    }

    private fun isCpu(type: String): Boolean {
        val t = type.lowercase()
        if (t.contains("cpufreq") || t.contains("usb") || t.contains("batt")) return false
        return t.contains("cpu") || t == "soc_max" || t.contains("mtktscpu") || t.contains("cpuss") ||
            t.contains("apc") && t.contains("tsens") || t.startsWith("mcu") || t.contains("cluster") ||
            t.contains("big") && t.contains("core") || t.contains("little") && t.contains("core")
    }

    private fun isExcluded(type: String): Boolean {
        val t = type.lowercase()
        val bad = listOf(
            "batt", "bms", "charger", "chg", "usb", "pmic", "pa_", "pa-", "modem", "md", "nrpa", "wifi", "wlan",
            "ambient", "skin", "quiet", "xo", "flash", "camera", "board", "conn", "dsp", "ibat", "vbat", "rf",
            "shell", "back", "front", "display_therm", "charge"
        )
        return bad.any { t.contains(it) }
    }

    /** Hottest CPU zone in °C, or null. Must run on a worker thread. */
    fun cpuTemp(): Double? {
        val now = SystemClock.uptimeMillis()
        var z = zones
        if (z == null || z.isEmpty()) {
            if (z != null && now - lastDiscover < 10_000) return null   // back off rediscovery
            lastDiscover = now
            z = discover()
            zones = z
            if (z.isEmpty()) return null
        }
        val sb = StringBuilder()
        for (zone in z) sb.append("echo \"T|$(cat ").append(q(zone.path)).append(" 2>/dev/null | head -1)\"\n")
        val r = sh.run(sb.toString(), 4000)
        val vals = r.out.lines().filter { it.startsWith("T|") }.map { it.substring(2).trim() }
        var best: Double? = null
        var bestType = ""
        for ((k, zone) in z.withIndex()) {
            val raw = vals.getOrNull(k)?.toDoubleOrNull() ?: continue
            val c = normalize(raw) ?: continue
            if (best == null || c > best) { best = c; bestType = zone.type }
        }
        if (best == null) {
            lastError = FpsProbe.stamp() + " cpu read: " + (r.err ?: "no plausible value from ${z.size} zones")
            zones = null // rediscover (rate limited)
            lastDiscover = now
            lastZone = ""
            return null
        }
        lastZone = if (fallbackAll) "$bestType (hottest zone, no CPU-named zone)" else bestType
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
