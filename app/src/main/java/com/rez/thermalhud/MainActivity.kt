package com.rez.thermalhud

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

private val Bg = Color(0xFF0B0D14)
private val CardBg = Color(0xFF12141E)
private val Stroke = Color(0xFF2C2F40)
private val Muted = Color(0xFFA0A4B4)
private val Green = Color(0xFF46E696)
private val Amber = Color(0xFFFFBE46)
private val Cyan = Color(0xFF50C8FF)
private val Orange = Color(0xFFFF7A50)

class MainActivity : ComponentActivity() {
    private var resumeTick by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme(colorScheme = darkColorScheme(background = Bg)) { Screen() } }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** `am start ... --ez show_overlay true` starts the overlay (used by the CI screenshot job). */
    private fun handleIntent(i: Intent?) {
        if (i?.getBooleanExtra("show_overlay", false) == true && Settings.canDrawOverlays(this)) {
            HudService.send(this, HudService.ACTION_SHOW)
        }
    }

    override fun onResume() {
        super.onResume()
        ShizukuBridge.refresh()
        resumeTick++
    }

    private fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
    }

    @Composable
    private fun Screen() {
        val tick = resumeTick
        val shz by ShizukuBridge.status.collectAsState()
        val uid by ShizukuBridge.shellUid.collectAsState()
        val st by HudRepository.state.collectAsState()
        val overlayOn by Prefs.overlayOn.collectAsState()
        val unlocked by Prefs.unlocked.collectAsState()
        val scale by Prefs.scale.collectAsState()
        val canOverlay = remember(tick, overlayOn) { Settings.canDrawOverlays(this) }
        var log by remember { mutableStateOf(Prefs.lastUnlockLog) }
        LaunchedEffect(unlocked, tick, st.stamp) { log = Prefs.lastUnlockLog }

        Column(
            Modifier.fillMaxSize().background(Bg).systemBarsPadding()
                .verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("Thermal HUD", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text("Live FPS · CPU · battery temperature overlay", color = Muted, fontSize = 13.sp)

            // live values
            Card {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Metric("FPS", st.fps?.roundToInt()?.toString() ?: "--", Green)
                    Metric("CPU", st.cpu?.let { String.format("%.1f°", it) } ?: "--", Amber)
                    Metric("BAT", st.bat?.let { String.format("%.1f°", it) } ?: "--", Cyan)
                }
                Spacer(Modifier.height(8.dp))
                val method = when (st.fpsSrc) {
                    "layer" -> "FPS: SurfaceFlinger present timestamps of ${st.pkg}"
                    "gfxinfo" -> "FPS: HWUI frames completed by ${st.pkg} (gfxinfo framestats)"
                    "display" -> "FPS: SurfaceFlinger display frame counter (all presented frames)"
                    else -> if (HudService.running) "FPS: no real measurement available (shows --)" else "Start the overlay to sample"
                }
                Text(method, color = Muted, fontSize = 11.sp)
                if (st.zone.isNotEmpty()) Text("CPU sensor: ${st.zone}", color = Muted, fontSize = 11.sp)
            }

            // Shizuku
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(if (shz == ShizukuBridge.Status.READY) Green else if (shz == ShizukuBridge.Status.NOT_RUNNING) Color(0xFFFF5A5A) else Amber)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Shizuku", color = Color.White, fontWeight = FontWeight.SemiBold)
                        Text(
                            when (shz) {
                                ShizukuBridge.Status.READY -> "Connected · shell uid ${if (uid >= 0) uid else "?"}"
                                ShizukuBridge.Status.CONNECTING -> "Starting shell service…"
                                ShizukuBridge.Status.NO_PERMISSION -> "Permission needed"
                                ShizukuBridge.Status.NOT_RUNNING -> "Not running — start Shizuku first"
                            }, color = Muted, fontSize = 12.sp
                        )
                    }
                    when (shz) {
                        ShizukuBridge.Status.NO_PERMISSION -> Btn("Grant") { ShizukuBridge.requestPermission() }
                        ShizukuBridge.Status.NOT_RUNNING -> Btn("Open") {
                            val i = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                            if (i != null) startActivity(i) else ShizukuBridge.refresh()
                        }
                        else -> {}
                    }
                }
            }

            // Overlay permission + start/stop
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(if (canOverlay) Green else Amber)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Overlay", color = Color.White, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (!canOverlay) "Display over other apps permission needed"
                            else if (overlayOn) "Showing · drag, tap to expand, pinch to resize" else "Hidden",
                            color = Muted, fontSize = 12.sp
                        )
                    }
                    if (!canOverlay) Btn("Grant") {
                        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                    } else if (overlayOn) Btn("Stop") { HudService.send(this@MainActivity, HudService.ACTION_HIDE) }
                    else Btn("Start", Green) {
                        askNotifications()
                        HudService.send(this@MainActivity, HudService.ACTION_SHOW)
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Size", color = Color.White, modifier = Modifier.weight(1f))
                    Text(String.format("%.2fx", scale), color = Muted, fontSize = 12.sp)
                }
                Slider(
                    value = scale, onValueChange = { Prefs.setScale(it) },
                    valueRange = Prefs.MIN_SCALE..Prefs.MAX_SCALE,
                    colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Green, inactiveTrackColor = Stroke)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("S" to 0.8f, "M" to 1.0f, "L" to 1.3f).forEach { (n, v) ->
                        val sel = abs(scale - v) < 0.02f
                        Box(
                            Modifier.clip(RoundedCornerShape(10.dp))
                                .background(if (sel) Color(0xFF23263A) else Color.Transparent)
                                .border(1.dp, if (sel) Green else Stroke, RoundedCornerShape(10.dp))
                                .clickable { Prefs.setScale(v) }
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                        ) { Text(n, color = Color.White, fontSize = 13.sp) }
                    }
                }
            }

            DiagnosticsCard(st)

            // Thermal unlock
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Thermal unlock", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text(
                            if (unlocked) "On · auto-off if battery hits 45 °C" else "Off",
                            color = if (unlocked) Orange else Muted, fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = unlocked,
                        enabled = shz == ShizukuBridge.Status.READY || unlocked,
                        onCheckedChange = { on ->
                            if (on) {
                                askNotifications()
                                HudService.send(this@MainActivity, HudService.ACTION_UNLOCK_ON)
                            } else HudService.send(this@MainActivity, HudService.ACTION_UNLOCK_OFF)
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White, checkedTrackColor = Orange,
                            uncheckedThumbColor = Muted, uncheckedTrackColor = Stroke, uncheckedBorderColor = Stroke
                        )
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Shell-level only (Shizuku): thermal service status override, fixed performance mode and " +
                        "game performance mode. Kernel-level Xiaomi throttling needs root and is not changed. " +
                        "Restored automatically when you turn it off, stop the service, or the battery reaches 45 °C.",
                    color = Muted, fontSize = 11.sp, lineHeight = 15.sp
                )
                if (log.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(log, color = Color(0xFF7C8096), fontSize = 10.sp, lineHeight = 13.sp)
                }
            }
        }
    }

    @Composable
    private fun DiagnosticsCard(st: HudState) {
        var report by remember { mutableStateOf("") }
        var running by remember { mutableStateOf(false) }
        Card {
            Text("Diagnostics", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Spacer(Modifier.height(6.dp))
            val src = when (st.fpsSrc) {
                "layer" -> "SurfaceFlinger layer latency"
                "gfxinfo" -> "gfxinfo framestats"
                "display" -> "display page-flip counter"
                else -> "none"
            }
            DiagLine("FPS source", src)
            DiagLine("Foreground", st.pkg.ifEmpty { "-" })
            DiagLine("Layer", st.layer.ifEmpty { "-" })
            DiagLine("CPU zone", st.zone.ifEmpty { "-" })
            DiagLine("Last error", st.err.ifEmpty { "none" })
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Btn(if (running) "Running…" else "Run diagnostics", Green) {
                    if (running) return@Btn
                    running = true
                    report = ""
                    val self = packageName
                    Thread({
                        val r = try { Diagnostics.run(self) } catch (t: Throwable) { "Diagnostics failed: $t" }
                        runOnUiThread { report = r; running = false }
                    }, "hud-diag").start()
                }
            }
            if (report.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Btn("Copy") {
                        val cm = getSystemService(android.content.ClipboardManager::class.java)
                        cm?.setPrimaryClip(android.content.ClipData.newPlainText("Thermal HUD diagnostics", report))
                        android.widget.Toast.makeText(this@MainActivity, "Copied", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    Btn("Share") {
                        val i = Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, "Thermal HUD diagnostics")
                            .putExtra(Intent.EXTRA_TEXT, report)
                        startActivity(Intent.createChooser(i, "Share diagnostics"))
                    }
                }
            }
            if (!running && report.isEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "Open the game or app you want to measure first, then come back and run diagnostics.",
                    color = Muted, fontSize = 11.sp
                )
            }
            if (report.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier.fillMaxWidth().heightIn(max = 380.dp).clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF07080D)).border(1.dp, Stroke, RoundedCornerShape(12.dp))
                        .verticalScroll(rememberScrollState())
                        .horizontalScroll(rememberScrollState())
                        .padding(10.dp)
                ) {
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(
                            report, color = Color(0xFFD6D9E6), fontSize = 10.sp, lineHeight = 13.sp,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, softWrap = false
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun DiagLine(k: String, v: String) {
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
            Text(k, color = Muted, fontSize = 11.sp, modifier = Modifier.width(84.dp))
            Text(v, color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, modifier = Modifier.weight(1f))
        }
    }

    @Composable
    private fun Card(content: @Composable ColumnScope.() -> Unit) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(CardBg)
                .border(1.dp, Stroke, RoundedCornerShape(20.dp)).padding(16.dp),
            content = content
        )
    }

    @Composable
    private fun Metric(label: String, v: String, color: Color) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(color, 8)
                Spacer(Modifier.width(6.dp))
                Text(label, color = Muted, fontSize = 12.sp)
            }
            Text(v, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        }
    }

    @Composable
    private fun StatusDot(c: Color, size: Int = 10) {
        Box(Modifier.size(size.dp).clip(CircleShape).background(c))
    }

    @Composable
    private fun Btn(text: String, color: Color = Color(0xFF2A2D40), onClick: () -> Unit) {
        Button(
            onClick = onClick,
            colors = ButtonDefaults.buttonColors(
                containerColor = color, contentColor = if (color == Green) Color(0xFF0B0D14) else Color.White
            ),
            shape = RoundedCornerShape(12.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)
        ) { Text(text, fontWeight = FontWeight.SemiBold) }
    }
}

private fun abs(f: Float) = kotlin.math.abs(f)

