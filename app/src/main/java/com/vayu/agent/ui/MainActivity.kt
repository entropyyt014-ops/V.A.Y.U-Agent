package com.vayu.agent.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vayu.agent.a11y.VayuAccessibilityService
import com.vayu.agent.core.Agent
import com.vayu.agent.core.AgentService
import com.vayu.agent.core.Conn
import com.vayu.agent.core.Control
import com.vayu.agent.core.Prefs
import com.vayu.agent.net.Relay
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Bg = Color(0xFF0E0C14)
private val Card = Color(0xFF17141F)
private val Line = Color(0xFF2A2536)
private val Accent = Color(0xFF8B5CF6)
private val Muted = Color(0xFF9A93A8)
private val Good = Color(0xFF22C55E)
private val Warn = Color(0xFFF59E0B)
private val Bad = Color(0xFFEF4444)

class MainActivity : ComponentActivity() {
    private var resumeTick by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        handleLink(intent)
        AgentService.start(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Bg, surface = Card)) {
                Home(resumeTick)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLink(intent)
    }

    /** vayu://relay?url=https://my-relay.onrender.com */
    private fun handleLink(i: Intent?) {
        val data = i?.data ?: return
        if (data.scheme != "vayu" || data.host != "relay") return
        val url = data.getQueryParameter("url")?.trim().orEmpty()
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        Prefs.relayUrl = url
        Relay.restart(this)
        resumeTick++
    }

    override fun onResume() {
        super.onResume()
        resumeTick++
    }
}

private fun a11yOn(ctx: Context): Boolean {
    if (VayuAccessibilityService.instance != null) return true
    val s = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
    return s.split(':').any { it.startsWith(ctx.packageName + "/") }
}

private fun batteryOk(ctx: Context) = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)

@Composable
private fun Home(tick: Int) {
    val ctx = LocalContext.current
    val conn by Agent.conn.collectAsStateWithLifecycle()
    val detail by Agent.connDetail.collectAsStateWithLifecycle()
    val control by Agent.control.collectAsStateWithLifecycle()
    val status by Agent.status.collectAsStateWithLifecycle()
    val log by Agent.log.collectAsStateWithLifecycle()
    var a11y by remember { mutableStateOf(a11yOn(ctx)) }
    var battery by remember { mutableStateOf(batteryOk(ctx)) }
    var files by remember { mutableStateOf(com.vayu.agent.tools.Files.hasAccess(ctx)) }
    LaunchedEffect(tick) {
        while (true) {
            a11y = a11yOn(ctx); battery = batteryOk(ctx); files = com.vayu.agent.tools.Files.hasAccess(ctx)
            delay(1500)
        }
    }

    Column(
        Modifier.fillMaxSize().background(Bg).statusBarsPadding().navigationBarsPadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Header(conn, control)
        if (!a11y || !battery || !files) SetupCard(a11y, battery, files)
        ControlCard(control, status)
        androidx.compose.runtime.key(tick) { ConnectCard(conn, detail) }
        PointerCard()
        ActivityCard(log)
        Text(
            "Kill switch: hold STOP on the pill, the \"Kill VAYU\" Quick Settings tile, Kill in the notification, or Volume Down 3× fast.",
            color = Muted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 12.dp),
        )
    }
}

@Composable
private fun Header(conn: Conn, control: Control) {
    val (label, color) = when {
        control == Control.KILLED -> "Killed" to Bad
        control == Control.PAUSED -> "You have control" to Warn
        control == Control.STOPPED -> "Stopped" to Bad
        control == Control.HANDOFF -> "Needs you" to Warn
        conn == Conn.ONLINE -> "Online" to Good
        conn == Conn.CONNECTING -> "Connecting" to Warn
        conn == Conn.NO_RELAY -> "No relay set" to Warn
        else -> "Offline" to Bad
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("VAYU", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Black)
            Text("${Build.MANUFACTURER} ${Build.MODEL} · AI phone agent", color = Muted, fontSize = 13.sp)
        }
        Row(
            Modifier.clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.15f)).padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(7.dp))
            Text(label, color = color, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Card)
            .border(1.dp, Line, RoundedCornerShape(18.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title.uppercase(), color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
        content()
    }
}

@SuppressLint("BatteryLife")
@Composable
private fun SetupCard(a11y: Boolean, battery: Boolean, files: Boolean) {
    val ctx = LocalContext.current
    Section("Setup") {
        Step(
            done = a11y, title = "Allow VAYU to use the screen",
            hint = "Accessibility › Installed apps › VAYU agent › On", action = "Open",
        ) { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        Step(
            done = battery, title = "Keep VAYU running",
            hint = "Ignore battery optimisation so it stays online 24/7", action = "Allow",
        ) {
            ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName)))
        }
        Step(
            done = files, title = "Let VAYU move files",
            hint = "Send videos/photos between your AI and this phone", action = "Allow",
        ) {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                try {
                    ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + ctx.packageName)))
                } catch (_: Exception) {
                    ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            } else {
                (ctx as? android.app.Activity)?.requestPermissions(
                    arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 7,
                )
            }
        }
    }
}

@Composable
private fun Step(done: Boolean, title: String, hint: String, action: String, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(22.dp).clip(CircleShape).background(if (done) Good else Line),
            contentAlignment = Alignment.Center,
        ) { Text(if (done) "✓" else "", color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontWeight = FontWeight.SemiBold)
            Text(hint, color = Muted, fontSize = 12.sp)
        }
        if (!done) Pill(action, Accent, onClick)
    }
}

@Composable
private fun ControlCard(control: Control, status: String) {
    val ctx = LocalContext.current
    Section("Control") {
        Text(
            when (control) {
                Control.ACTIVE -> "AI may use the phone. Now: $status"
                Control.PAUSED -> "You have control. The AI waits until you resume."
                Control.STOPPED -> "Stopped. The AI's actions are refused until you resume."
                Control.HANDOFF -> "The AI asked for your help — see the pill on screen."
                Control.KILLED -> "Kill switch is on: disconnected, nothing runs."
            },
            color = Color.White, fontSize = 14.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (control) {
                Control.KILLED -> Big("Re-arm VAYU", Good, Modifier.weight(1f)) { Agent.rearm(ctx) }
                else -> {
                    if (control == Control.PAUSED || control == Control.STOPPED) {
                        Big("▶ Resume", Good, Modifier.weight(1f)) { Agent.resume() }
                    } else {
                        Big("✋ Take over", Warn, Modifier.weight(1f)) { Agent.takeOver() }
                        Big("■ Stop", Bad, Modifier.weight(1f)) { Agent.stop() }
                    }
                    Big("⏻ Kill", Color(0xFF7F1D1D), Modifier.weight(1f)) { Agent.kill(ctx) }
                }
            }
        }
    }
}

@Composable
private fun ConnectCard(conn: Conn, detail: String) {
    val ctx = LocalContext.current
    var relay by remember { mutableStateOf(Prefs.relayUrl) }
    var url by remember { mutableStateOf(Prefs.mcpUrl) }
    var copied by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Section("Connect your AI") {
        Text("1 · Relay server", color = Color.White, fontWeight = FontWeight.SemiBold)
        OutlinedTextField(
            value = relay, onValueChange = { relay = it }, singleLine = true,
            placeholder = { Text("https://your-relay.onrender.com", color = Muted) },
            modifier = Modifier.fillMaxWidth(),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                focusedBorderColor = Accent, unfocusedBorderColor = Line,
            ),
        )
        if (relay.trim().trimEnd('/') != Prefs.relayUrl) {
            Pill("Save & connect", Accent) {
                Prefs.relayUrl = relay
                url = Prefs.mcpUrl
                Relay.restart(ctx)
            }
        }
        Text(
            if (conn == Conn.ONLINE) "● Connected" else "○ ${detail.ifBlank { conn.name.lowercase() }}",
            color = if (conn == Conn.ONLINE) Good else Muted, fontSize = 12.sp,
        )
        Text("2 · Paste this MCP link into your AI", color = Color.White, fontWeight = FontWeight.SemiBold)
        Text(
            url.ifEmpty { "Set the relay first" },
            color = Accent, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Bg).padding(10.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(if (copied) "Copied ✓" else "Copy", Accent) {
                ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("VAYU MCP", url))
                copied = true
                scope.launch { delay(1500); copied = false }
            }
            Pill("Share", Line) {
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), "VAYU MCP link"))
            }
            Pill("New link", Line) {
                Prefs.regenerateKey(); url = Prefs.mcpUrl; Relay.restart(ctx)
            }
        }
        Text(
            "Claude: Settings › Connectors › Add custom connector.\n" +
                "ChatGPT: Settings › Connectors › Developer mode › Create.\n" +
                "Claude Code: claude mcp add --transport http vayu <link>",
            color = Muted, fontSize = 12.sp, lineHeight = 17.sp,
        )
    }
}

@Composable
private fun PointerCard() {
    var show by remember { mutableStateOf(Prefs.showMode) }
    var pointer by remember { mutableStateOf(Prefs.pointerEnabled) }
    var vol by remember { mutableStateOf(Prefs.volumeKill) }
    val scope = rememberCoroutineScope()
    Section("Pointer & safety") {
        Toggle("Show the AI's pointer", "Cursor, target box, taps and swipes on screen", pointer) { pointer = it; Prefs.pointerEnabled = it }
        Toggle("Show mode (for recordings)", "Slower, smoother moves. Off = Fast mode", show) { show = it; Prefs.showMode = it }
        Toggle("Volume-down kill switch", "Press Volume Down 3× within 1.5 s", vol) { vol = it; Prefs.volumeKill = it }
        Pill("Test pointer", Line) {
            val svc = VayuAccessibilityService.instance ?: return@Pill
            scope.launch {
                val b = svc.screenBox()
                Agent.touch("pointer test")
                svc.overlay.pointAt(b.w / 4, b.h / 3, null, null)
                svc.overlay.tapFx(b.w / 4, b.h / 3, 0)
                delay(500)
                svc.overlay.pointAt(b.w * 3 / 4, b.h / 2, null, null)
                svc.overlay.tapFx(b.w * 3 / 4, b.h / 2, 700)
                delay(900)
                svc.overlay.swipeFx(b.w / 2, b.h * 2 / 3, b.w / 2, b.h / 3, 400)
            }
        }
    }
}

@Composable
private fun Toggle(title: String, hint: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontWeight = FontWeight.SemiBold)
            Text(hint, color = Muted, fontSize = 12.sp)
        }
        Switch(
            checked = value, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = Accent, uncheckedTrackColor = Line),
        )
    }
}

@Composable
private fun ActivityCard(log: List<com.vayu.agent.core.LogEntry>) {
    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    Section("Activity") {
        if (log.isEmpty()) Text("No actions yet.", color = Muted, fontSize = 13.sp)
        log.take(25).forEach { e ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(fmt.format(Date(e.time)), color = Muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                Spacer(Modifier.width(8.dp))
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (e.ok) Good else Bad))
                Spacer(Modifier.width(8.dp))
                Text(e.tool, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(8.dp))
                Text(e.note, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text("${e.ms}ms", color = Muted, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun Pill(text: String, color: Color, onClick: () -> Unit) {
    Text(
        text, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(color).clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

@Composable
private fun Big(text: String, color: Color, modifier: Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick, modifier = modifier.height(48.dp), shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = Color.White),
    ) { Text(text, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1) }
}
