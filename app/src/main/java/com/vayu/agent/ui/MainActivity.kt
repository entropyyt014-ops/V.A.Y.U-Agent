package com.vayu.agent.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vayu.agent.a11y.VayuAccessibilityService
import com.vayu.agent.core.Agent
import com.vayu.agent.core.AgentService
import com.vayu.agent.core.Conn
import com.vayu.agent.core.Control
import com.vayu.agent.core.LogEntry
import com.vayu.agent.core.NotifListener
import com.vayu.agent.core.Prefs
import com.vayu.agent.BuildConfig
import com.vayu.agent.net.Relay
import com.vayu.agent.net.RelayAddress
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private var resumeTick by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        handleLink(intent)
        AgentService.start(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Air.Cyan, background = Air.Night, surface = Air.Night)) {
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
        val url = RelayAddress.find(data.getQueryParameter("url")) ?: return
        if (url == Prefs.relayUrl) return // already on it: don't drop a working connection
        Prefs.relayUrl = url
        Relay.restart(this)
        resumeTick++
    }

    override fun onResume() {
        super.onResume()
        resumeTick++
    }
}

// ---------------------------------------------------------------- what is granted

private fun a11yOn(ctx: Context): Boolean {
    if (VayuAccessibilityService.instance != null) return true
    val s = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
    return s.split(':').any { it.startsWith(ctx.packageName + "/") }
}

private val CALL_PERMS = arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_CONTACTS)

private data class Access(
    val screen: Boolean, val battery: Boolean, val files: Boolean, val notifications: Boolean,
    val calls: Boolean, val settings: Boolean, val dnd: Boolean, val install: Boolean,
) {
    val essentials get() = screen && battery
    val all get() = screen && battery && files && notifications && calls && settings && dnd && install

    companion object {
        fun of(ctx: Context) = Access(
            screen = a11yOn(ctx),
            battery = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName),
            files = com.vayu.agent.tools.Files.hasAccess(ctx),
            notifications = NotifListener.enabled(ctx),
            calls = CALL_PERMS.all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED },
            settings = Settings.System.canWrite(ctx),
            dnd = ctx.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted,
            install = ctx.packageManager.canRequestPackageInstalls(),
        )
    }
}

/** "Galaxy A30" on Samsung (the name set in Settings › About phone), else the model. */
private fun deviceName(ctx: Context): String =
    Settings.Global.getString(ctx.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: Build.MODEL

private fun reducedMotion(ctx: Context) =
    Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

// ---------------------------------------------------------------- screen

@Composable
private fun Home(tick: Int) {
    val ctx = LocalContext.current
    val liveConn by Agent.conn.collectAsStateWithLifecycle()
    // Before the service has started, the socket state says nothing; no saved relay always means "set one up".
    val conn = if (Prefs.relayUrl.isEmpty()) Conn.NO_RELAY else liveConn
    val detail by Agent.connDetail.collectAsStateWithLifecycle()
    val control by Agent.control.collectAsStateWithLifecycle()
    val status by Agent.status.collectAsStateWithLifecycle()
    val ask by Agent.handoffMessage.collectAsStateWithLifecycle()
    val log by Agent.log.collectAsStateWithLifecycle()
    var access by remember { mutableStateOf(Access.of(ctx)) }
    LaunchedEffect(tick) {
        while (true) { access = Access.of(ctx); delay(1500) }
    }

    val air = remember { AirState() }
    // The air takes the color of the agent's state.
    val (t1, t2, t3) = when {
        control == Control.KILLED || control == Control.STOPPED -> Triple(Air.Red, Color(0xFF5B4B9A), Color(0xFF8A2440))
        control == Control.HANDOFF -> Triple(Air.Amber, Air.Rose, Air.Violet)
        control == Control.PAUSED -> Triple(Air.Amber, Air.Violet, Air.Cyan)
        conn != Conn.ONLINE -> Triple(Color(0xFF5E6A9C), Color(0xFF4A3F8F), Color(0xFF2F5E7A))
        else -> Triple(Air.Cyan, Air.Violet, Air.Rose)
    }
    LaunchedEffect(t1, t2, t3) {
        val s1 = air.c1; val s2 = air.c2; val s3 = air.c3
        animate(0f, 1f, animationSpec = tween(900)) { v, _ -> air.c1 = lerp(s1, t1, v); air.c2 = lerp(s2, t2, v); air.c3 = lerp(s3, t3, v) }
    }
    // One breeze each time the screen opens, then the air rests (no idle animation, no battery cost).
    LaunchedEffect(tick) {
        if (reducedMotion(ctx)) return@LaunchedEffect
        val from = air.phase
        animate(from, from + 0.4f, animationSpec = tween(4200, easing = FastOutSlowInEasing)) { v, _ -> air.phase = v }
    }

    Box(Modifier.fillMaxSize().background(Air.Deep).onSizeChanged { air.screen = it.toSize() }) {
        AirBackground(air)
        Column(
            // imePadding before the scroll shrinks the viewport, so a focused field scrolls up above the keyboard.
            Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())
                .statusBarsPadding().navigationBarsPadding().padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(Modifier.height(10.dp))
            TopBar(conn, control, air)
            Hero(conn, control, status, ask, air)
            // No relay yet: that is the first thing to do, so it comes before the permissions.
            val relayFirst = conn == Conn.NO_RELAY
            if (relayFirst) androidx.compose.runtime.key(tick) { ConnectSheet(conn, detail, air) }
            if (!access.all) SetupSheet(access, air)
            if (!relayFirst) androidx.compose.runtime.key(tick) { ConnectSheet(conn, detail, air) }
            PointerSheet(air)
            ActivitySheet(log, air)
            Text(
                "Kill switch without this app: hold STOP on the floating pill, the Kill VAYU tile in Quick Settings, " +
                    "Kill in VAYU's notification, or Volume Down three times fast.",
                color = Air.Mist, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(20.dp))
        }
        // Content scrolls under the system bars; fade it out there so icons and buttons stay legible.
        Box(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars)
                .background(Brush.verticalGradient(listOf(Air.Deep.copy(alpha = 0.85f), Air.Deep.copy(alpha = 0.0f)))),
        )
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().windowInsetsBottomHeight(WindowInsets.navigationBars)
                .background(Brush.verticalGradient(listOf(Air.Deep.copy(alpha = 0.0f), Air.Deep.copy(alpha = 0.92f)))),
        )
    }
}

@Composable
private fun TopBar(conn: Conn, control: Control, air: AirState) {
    val (label, color) = stateChip(conn, control)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                "vayu",
                style = TextStyle(
                    brush = Brush.linearGradient(listOf(Air.Ink, air.c1, air.c2)),
                    fontSize = 44.sp, fontWeight = FontWeight.Thin, letterSpacing = 9.sp,
                ),
            )
            Text(deviceName(LocalContext.current), color = Air.Mist, fontSize = 13.sp)
        }
        Row(
            Modifier.liquidGlass(air, 50.dp, color, 0.10f, lens = 1.2f, rim = 6.dp).padding(horizontal = 13.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(8.dp))
            Text(label, color = Air.Ink, fontWeight = FontWeight.Medium, fontSize = 13.sp)
        }
    }
}

private fun stateChip(conn: Conn, control: Control): Pair<String, Color> = when {
    control == Control.KILLED -> "Off" to Air.Red
    control == Control.PAUSED -> "You have it" to Air.Amber
    control == Control.STOPPED -> "Stopped" to Air.Red
    control == Control.HANDOFF -> "Needs you" to Air.Amber
    conn == Conn.ONLINE -> "Online" to Air.Mint
    conn == Conn.CONNECTING -> "Connecting" to Air.Amber
    conn == Conn.NO_RELAY -> "No relay" to Air.Amber
    else -> "Offline" to Air.Red
}

/** The one bold element: a thick lens saying who has the phone, with the controls that change it. */
@Composable
private fun Hero(conn: Conn, control: Control, status: String, ask: String?, air: AirState) {
    val ctx = LocalContext.current
    val (title, line) = when (control) {
        Control.KILLED -> "VAYU is off." to "Nothing runs and your AI is disconnected until you turn it back on."
        Control.STOPPED -> "Stopped." to "Your AI's actions are refused until you hand the phone back."
        Control.PAUSED -> "You have the phone." to "Your AI waits until you hand it back."
        Control.HANDOFF -> "Your AI needs you." to (ask ?: "Do the step it asked for, then tap Done.")
        Control.ACTIVE -> if (conn == Conn.ONLINE) "Your AI can use this phone." to "Now: $status"
        else if (conn == Conn.NO_RELAY) "Connect this phone first." to "Your AI needs a relay to reach it: a free server on your own Render account. About 5 minutes, below."
        else "Your AI can't reach this phone." to "Check the relay link below."
    }
    Column(
        Modifier.fillMaxWidth().liquidGlass(air, 34.dp, Color.White, 0.06f, lens = 1.17f, rim = 16.dp).padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(title, color = Air.Ink, fontSize = 29.sp, lineHeight = 34.sp, fontWeight = FontWeight.Light)
        Text(line, color = Air.Mist, fontSize = 15.sp, lineHeight = 21.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            when (control) {
                Control.KILLED -> Action("Turn VAYU back on", Air.Mint, air, Modifier.weight(1f)) { Agent.rearm(ctx) }
                Control.HANDOFF -> {
                    Action("Done", Air.Mint, air, Modifier.weight(1f)) { Agent.finishHandoff(true) }
                    Action("I can't", Color.White, air, Modifier.weight(1f)) { Agent.finishHandoff(false) }
                }
                Control.PAUSED, Control.STOPPED -> Action("Hand back to AI", Air.Mint, air, Modifier.weight(1f)) { Agent.resume() }
                Control.ACTIVE -> if (conn != Conn.NO_RELAY) {
                    Action("Take over", Color.White, air, Modifier.weight(1f)) { Agent.takeOver() }
                    Action("Stop", Air.Red, air, Modifier.weight(1f)) { Agent.stop() }
                }
            }
            if (control != Control.KILLED) {
                GlassButton(air, Modifier.size(50.dp).semantics { contentDescription = "Kill VAYU" }, tint = Air.Red, tintAlpha = 0.5f, onClick = { Agent.kill(ctx) }) {
                    PowerIcon(Color.White)
                }
            }
        }
    }
}

/** The power symbol, drawn: the font on Android 11 has no glyph for it. */
@Composable
private fun PowerIcon(color: Color, modifier: Modifier = Modifier.size(20.dp)) {
    Canvas(modifier) {
        val sw = size.minDimension * 0.11f
        val r = size.minDimension * 0.36f
        val c = center
        drawArc(
            color, startAngle = -50f, sweepAngle = 280f, useCenter = false,
            topLeft = Offset(c.x - r, c.y - r), size = Size(r * 2, r * 2), style = Stroke(sw, cap = StrokeCap.Round),
        )
        drawLine(color, Offset(c.x, c.y - r * 1.25f), Offset(c.x, c.y - r * 0.1f), strokeWidth = sw, cap = StrokeCap.Round)
    }
}

@Composable
private fun Action(text: String, tint: Color, air: AirState, modifier: Modifier, onClick: () -> Unit) {
    GlassButton(air, modifier.height(50.dp), tint = tint, tintAlpha = if (tint == Color.White) 0.10f else 0.40f, onClick = onClick) {
        Text(text, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1)
    }
}

/** A quieter glass sheet for everything below the hero. */
@Composable
private fun Sheet(title: String, air: AirState, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().liquidGlass(air, 26.dp, Color.White, 0.05f, lens = 1.07f, rim = 8.dp).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(title, color = Air.Ink, fontSize = 17.sp, fontWeight = FontWeight.Medium)
        content()
    }
}

@SuppressLint("BatteryLife")
@Composable
private fun SetupSheet(a: Access, air: AirState) {
    val ctx = LocalContext.current
    val pkg = ctx.packageName
    fun open(i: Intent, fallback: Intent? = null) {
        try { ctx.startActivity(i) } catch (_: Exception) { fallback?.let { f -> try { ctx.startActivity(f) } catch (_: Exception) { } } }
    }
    Sheet(if (a.essentials) "Give VAYU more reach" else "Finish setup", air) {
        Step(a.screen, "See and tap the screen", "Accessibility › Installed apps › VAYU › On", air) {
            open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        Step(a.battery, "Stay online all day", "Battery optimisation off for VAYU", air) {
            open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$pkg")))
        }
        Step(a.files, "Move files with your AI", "Send photos and videos both ways", air) {
            if (Build.VERSION.SDK_INT >= 30) {
                open(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$pkg")), Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } else {
                (ctx as? Activity)?.requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), 7)
            }
        }
        Step(a.notifications, "Read and answer notifications", "Reply, press buttons and clear them without opening apps", air) {
            val cn = ComponentName(ctx, NotifListener::class.java).flattenToString()
            if (Build.VERSION.SDK_INT >= 30) {
                open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, cn),
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            } else {
                open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }
        Step(a.calls, "Place and answer calls", "Phone and contacts permissions", air) {
            (ctx as? Activity)?.requestPermissions(CALL_PERMS, 9)
        }
        Step(a.settings, "Change system settings", "Brightness and auto-rotate", air) {
            open(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$pkg")))
        }
        Step(a.dnd, "Silence the ringer", "Do Not Disturb access", air) {
            open(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }
        // Android 11 restarts VAYU the moment this is switched on, so it is best done here, once.
        Step(a.install, "Install apps your AI sends", "Install unknown apps, for VAYU", air) {
            open(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$pkg")))
        }
    }
}

@Composable
private fun Step(done: Boolean, title: String, hint: String, air: AirState, button: String = "Allow", onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(24.dp).clip(CircleShape)
                .background(if (done) Air.Mint else Color.Transparent)
                .border(1.5.dp, if (done) Air.Mint else Air.Mist.copy(alpha = 0.5f), CircleShape),
            contentAlignment = Alignment.Center,
        ) { if (done) Text("✓", color = Air.Deep, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = if (done) Air.Mist else Air.Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (!done) Text(hint, color = Air.Mist, fontSize = 12.sp, lineHeight = 16.sp)
        }
        if (!done) {
            Spacer(Modifier.width(8.dp))
            GlassButton(air, tint = Air.Cyan, tintAlpha = 0.22f, onClick = onClick) {
                Text(button, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun ConnectSheet(conn: Conn, detail: String, air: AirState) {
    val ctx = LocalContext.current
    var relay by remember { mutableStateOf(Prefs.relayUrl) }
    var url by remember { mutableStateOf(Prefs.mcpUrl) }
    var copied by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var hasRelay by remember { mutableStateOf(Prefs.relayUrl.isNotEmpty()) }
    if (!hasRelay) {
        Sheet("Set up your relay", air) { RelaySetup(air) { relay = Prefs.relayUrl; url = Prefs.mcpUrl; hasRelay = true } }
        return
    }
    Sheet("Connect your AI", air) {
        Text("Relay server", color = Air.Mist, fontSize = 13.sp)
        OutlinedTextField(
            value = relay, onValueChange = { relay = it }, singleLine = true,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Relay server" },
            placeholder = { Text("https://your-relay.onrender.com", color = Air.Mist.copy(alpha = 0.6f)) },
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Air.Ink, unfocusedTextColor = Air.Ink, cursorColor = Air.Cyan,
                focusedBorderColor = Air.Cyan.copy(alpha = 0.8f), unfocusedBorderColor = Color.White.copy(alpha = 0.18f),
                focusedContainerColor = Color.Black.copy(alpha = 0.18f), unfocusedContainerColor = Color.Black.copy(alpha = 0.12f),
            ),
        )
        if (relay.trim().trimEnd('/') != Prefs.relayUrl) {
            GlassButton(air, tint = Air.Cyan, tintAlpha = 0.25f, onClick = {
                Prefs.relayUrl = relay
                url = Prefs.mcpUrl
                Relay.restart(ctx)
            }) { Text("Save and connect", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(if (conn == Conn.ONLINE) Air.Mint else Air.Mist))
            Spacer(Modifier.width(8.dp))
            Text(
                if (conn == Conn.ONLINE) "Connected to the relay" else detail.ifBlank { conn.name.lowercase().replace('_', ' ') },
                color = if (conn == Conn.ONLINE) Air.Mint else Air.Mist, fontSize = 13.sp,
            )
        }
        Text("Your MCP link: paste it into your AI", color = Air.Mist, fontSize = 13.sp)
        SelectionContainer {
            Text(
                url.ifEmpty { "Set the relay first" }, color = Air.Ink, fontSize = 13.sp, lineHeight = 18.sp,
                modifier = Modifier.fillMaxWidth().liquidGlass(air, 16.dp, Color.Black, 0.22f, lens = 1.05f, rim = 5.dp).padding(12.dp),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassButton(air, tint = Air.Cyan, tintAlpha = 0.25f, onClick = {
                ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("VAYU MCP", url))
                copied = true
                scope.launch { delay(1500); copied = false }
            }) { Text(if (copied) "Copied" else "Copy", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp) }
            GlassButton(air, onClick = {
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), "VAYU MCP link"))
            }) { Text("Share", color = Color.White, fontSize = 14.sp) }
            GlassButton(air, onClick = { Prefs.regenerateKey(); url = Prefs.mcpUrl; Relay.restart(ctx) }) {
                Text("New link", color = Color.White, fontSize = 14.sp)
            }
        }
        Text(
            "Claude: Settings › Connectors › Add custom connector\n" +
                "ChatGPT: Settings › Connectors › Developer mode › Create\n" +
                "Claude Code: claude mcp add --transport http vayu <link>",
            color = Air.Mist, fontSize = 12.sp, lineHeight = 18.sp,
        )
    }
}

/**
 * First run of a public build: no relay yet. The user deploys one to their own Render account
 * with the Deploy button, then hands its address back by tapping Connect on the relay's page,
 * copying it (picked up when VAYU comes back to the front), or pasting it.
 */
@Composable
private fun RelaySetup(air: AirState, onConnected: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun connect(raw: String) {
        if (busy) return
        busy = true
        note = "Checking the relay… a sleeping free relay takes up to a minute to wake."
        scope.launch {
            val (ok, why) = Relay.probe(raw)
            busy = false
            if (ok != null) {
                Prefs.relayUrl = ok
                Relay.restart(ctx)
                note = ""
                onConnected()
            } else note = why
        }
    }
    // Back from Render with the relay's address copied: pick it up without a paste.
    LaunchedEffect(Unit) {
        delay(500) // Android only lets the app read the clipboard once its window has focus
        val found = RelayAddress.find(clipboardText(ctx))
        if (found != null && RelayAddress.isRender(found)) { address = found; connect(found) }
    }
    Text(
        "Your AI reaches this phone through a small relay server. It runs free on your own Render account, so only you use it.",
        color = Air.Mist, fontSize = 13.sp, lineHeight = 18.sp,
    )
    Step(false, "1. Deploy the relay", "Sign in to Render (free: GitHub, Google or email), tap Deploy Blueprint, and wait until it says Live, about 3 minutes.", air, button = "Deploy") {
        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(BuildConfig.DEPLOY_URL))) } catch (_: Exception) { }
    }
    Step(false, "2. Connect it", "On the relay's Render page, open its address (it ends in onrender.com) and tap Connect VAYU. Or copy the address and come back.", air, button = "Paste") {
        val found = RelayAddress.find(clipboardText(ctx))
        if (found != null) { address = found; connect(found) } else note = "Nothing to paste: copy the relay's address first."
    }
    OutlinedTextField(
        value = address, onValueChange = { address = it }, singleLine = true,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Relay address" },
        placeholder = { Text("https://vayu-relay-xxxx.onrender.com", color = Air.Mist.copy(alpha = 0.6f)) },
        shape = RoundedCornerShape(16.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = Air.Ink, unfocusedTextColor = Air.Ink, cursorColor = Air.Cyan,
            focusedBorderColor = Air.Cyan.copy(alpha = 0.8f), unfocusedBorderColor = Color.White.copy(alpha = 0.18f),
            focusedContainerColor = Color.Black.copy(alpha = 0.18f), unfocusedContainerColor = Color.Black.copy(alpha = 0.12f),
        ),
    )
    if (address.isNotBlank()) {
        GlassButton(air, tint = Air.Cyan, tintAlpha = 0.25f, onClick = { connect(address) }) {
            Text(if (busy) "Checking…" else "Connect", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        }
    }
    if (note.isNotEmpty()) Text(note, color = if (busy) Air.Mist else Air.Amber, fontSize = 12.sp, lineHeight = 17.sp)
}

private fun clipboardText(ctx: Context): String? = try {
    ctx.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }
        ?.getItemAt(0)?.coerceToText(ctx)?.toString()
} catch (_: Exception) { null }

@Composable
private fun PointerSheet(air: AirState) {
    var show by remember { mutableStateOf(Prefs.showMode) }
    var pointer by remember { mutableStateOf(Prefs.pointerEnabled) }
    var vol by remember { mutableStateOf(Prefs.volumeKill) }
    val scope = rememberCoroutineScope()
    Sheet("Pointer and safety", air) {
        Toggle("Show the AI's pointer", "The glowing cursor, its target and every tap", pointer) { pointer = it; Prefs.pointerEnabled = it }
        Toggle("Show mode", "Slower, smoother moves for screen recordings", show) { show = it; Prefs.showMode = it }
        Toggle("Volume Down kill switch", "Press Volume Down three times within 1.5 s", vol) { vol = it; Prefs.volumeKill = it }
        GlassButton(air, onClick = {
            val svc = VayuAccessibilityService.instance ?: return@GlassButton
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
        }) { Text("Try the pointer", color = Color.White, fontSize = 14.sp) }
    }
}

@Composable
private fun Toggle(title: String, hint: String, value: Boolean, onChange: (Boolean) -> Unit) {
    // The whole row is the switch, so screen readers (and VAYU itself) read "title · hint  on".
    Row(
        Modifier.toggleable(value = value, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Air.Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(hint, color = Air.Mist, fontSize = 12.sp, lineHeight = 16.sp)
        }
        Switch(
            checked = value, onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White, checkedTrackColor = Air.Cyan.copy(alpha = 0.55f), checkedBorderColor = Color.White.copy(alpha = 0.35f),
                uncheckedThumbColor = Air.Mist, uncheckedTrackColor = Color.White.copy(alpha = 0.08f), uncheckedBorderColor = Color.White.copy(alpha = 0.25f),
            ),
        )
    }
}

@Composable
private fun ActivitySheet(log: List<LogEntry>, air: AirState) {
    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    val tnum = TextStyle(fontFeatureSettings = "tnum")
    Sheet("What your AI did", air) {
        if (log.isEmpty()) Text("Nothing yet. Actions appear here as your AI works.", color = Air.Mist, fontSize = 13.sp)
        log.take(25).forEach { e ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(fmt.format(Date(e.time)), color = Air.Mist, fontSize = 12.sp, style = tnum)
                Spacer(Modifier.width(10.dp))
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (e.ok) Air.Mint else Air.Red))
                Spacer(Modifier.width(10.dp))
                Text(e.tool, color = Air.Ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.width(8.dp))
                Text(e.note, color = Air.Mist, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text("${e.ms} ms", color = Air.Mist, fontSize = 11.sp, style = tnum)
            }
        }
    }
}
