package com.vayu.agent.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vayu.agent.BuildConfig
import com.vayu.agent.R
import com.vayu.agent.a11y.VayuAccessibilityService
import com.vayu.agent.core.Agent
import com.vayu.agent.core.Conn
import com.vayu.agent.core.Control
import com.vayu.agent.core.LogEntry
import com.vayu.agent.core.NotifListener
import com.vayu.agent.core.Prefs
import com.vayu.agent.core.Tasks
import com.vayu.agent.net.Relay
import com.vayu.agent.net.RelayAddress
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun SettingsScreen(access: Access, tick: Int, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val liveConn by Agent.conn.collectAsStateWithLifecycle()
    val conn = if (Prefs.relayUrl.isEmpty()) Conn.NO_RELAY else liveConn
    val detail by Agent.connDetail.collectAsStateWithLifecycle()
    val control by Agent.control.collectAsStateWithLifecycle()
    val log by Agent.log.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Header("", V.Hair, onBack = onBack, title = "Settings")
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(deviceName(ctx), color = V.Muted, fontSize = 13.sp)
            // No relay yet: that is the first thing to do, so it comes before the permissions.
            if (conn == Conn.NO_RELAY) key(tick) { ConnectSection(conn, detail) }
            if (!access.all) SetupSection(access)
            if (conn != Conn.NO_RELAY) key(tick) { ConnectSection(conn, detail) }
            AuroraSection()
            ActivitySection(log)
            KillSection(control)
            Hint(
                "Kill switch without this app: hold STOP on the floating pill, the Kill VAYU tile in Quick Settings, " +
                    "Kill in VAYU's notification, or Volume Down three times fast.",
                Modifier.padding(horizontal = 4.dp),
            )
            Text("VAYU ${BuildConfig.VERSION_NAME}", color = V.Faint, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 4.dp))
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ---------------------------------------------------------------- permissions

@SuppressLint("BatteryLife")
@Composable
private fun SetupSection(a: Access) {
    val ctx = LocalContext.current
    val pkg = ctx.packageName
    fun open(i: Intent, fallback: Intent? = null) {
        try { ctx.startActivity(i) } catch (_: Exception) { fallback?.let { f -> try { ctx.startActivity(f) } catch (_: Exception) { } } }
    }
    Section(if (a.essentials) "Give VAYU more reach" else "Finish setup · ${a.count} of 8") {
        Step(a.screen, "See and tap the screen", "Accessibility › Installed apps › VAYU › On") {
            open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        Step(a.battery, "Stay online all day", "Battery optimisation off for VAYU") {
            open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$pkg")))
        }
        Step(a.files, "Move files with your AI", "Send photos and videos both ways") {
            if (Build.VERSION.SDK_INT >= 30) {
                open(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$pkg")), Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } else {
                (ctx as? Activity)?.requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), 7)
            }
        }
        Step(a.notifications, "Read and answer notifications", "Reply, press buttons and clear them without opening apps") {
            val cn = ComponentName(ctx, NotifListener::class.java).flattenToString()
            if (Build.VERSION.SDK_INT >= 30) {
                open(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, cn),
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
                )
            } else {
                open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }
        Step(a.calls, "Place and answer calls", "Phone and contacts permissions") {
            (ctx as? Activity)?.requestPermissions(CALL_PERMS, 9)
        }
        Step(a.settings, "Change system settings", "Brightness and auto-rotate") {
            open(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$pkg")))
        }
        Step(a.dnd, "Silence the ringer", "Do Not Disturb access") {
            open(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }
        // Android 11 restarts VAYU the moment this is switched on, so it is best done here, once.
        Step(a.install, "Install apps your AI sends", "Install unknown apps, for VAYU") {
            open(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$pkg")))
        }
    }
}

@Composable
private fun Step(done: Boolean, title: String, hint: String, button: String = "Allow", onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(24.dp).clip(CircleShape).background(if (done) V.Sun else V.Card, CircleShape)
                .border(1.8.dp, if (done) V.Ink else V.Faint, CircleShape),
            contentAlignment = Alignment.Center,
        ) { if (done) Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = V.Ink, modifier = Modifier.size(14.dp)) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = if (done) V.Muted else V.Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (!done) Text(hint, color = V.Muted, fontSize = 12.sp, lineHeight = 16.sp)
        }
        if (!done) {
            Spacer(Modifier.width(8.dp))
            InkButton(button, onClick, kind = Btn.SUN, height = 38.dp)
        }
    }
}

// ---------------------------------------------------------------- relay + MCP link

@Composable
private fun ConnectSection(conn: Conn, detail: String) {
    val ctx = LocalContext.current
    var relay by remember { mutableStateOf(Prefs.relayUrl) }
    var url by remember { mutableStateOf(Prefs.mcpUrl) }
    var copied by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var hasRelay by remember { mutableStateOf(Prefs.relayUrl.isNotEmpty()) }
    if (!hasRelay) {
        Section("Set up your relay") { RelaySetup { relay = Prefs.relayUrl; url = Prefs.mcpUrl; hasRelay = true } }
        return
    }
    Section("Connect your AI") {
        Hint("Relay server")
        InkField(relay, { relay = it }, "https://your-relay.onrender.com", label = "Relay server")
        if (relay.trim().trimEnd('/') != Prefs.relayUrl) {
            InkButton("Save and connect", {
                Prefs.relayUrl = relay
                url = Prefs.mcpUrl
                Relay.restart(ctx)
            }, kind = Btn.INK)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).clip(CircleShape).background(if (conn == Conn.ONLINE) V.Ok else V.Faint))
            Spacer(Modifier.width(8.dp))
            Text(
                if (conn == Conn.ONLINE) "Connected to the relay" else detail.ifBlank { conn.name.lowercase().replace('_', ' ') },
                color = if (conn == Conn.ONLINE) V.Ok else V.Muted, fontSize = 13.sp,
            )
        }
        Hint("Your MCP link: paste it into your AI")
        SelectionContainer {
            Text(
                url.ifEmpty { "Set the relay first" }, color = V.Ink, fontSize = 13.sp, lineHeight = 18.sp,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(V.Paper).border(1.5.dp, V.Hair, RoundedCornerShape(12.dp)).padding(12.dp),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InkButton(if (copied) "Copied" else "Copy", {
                ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("VAYU MCP", url))
                copied = true
                scope.launch { delay(1500); copied = false }
            }, kind = Btn.SUN, icon = R.drawable.ic_copy, height = 44.dp)
            InkButton("Share", {
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), "VAYU MCP link"))
            }, icon = R.drawable.ic_share, height = 44.dp)
            InkButton("New link", { Prefs.regenerateKey(); url = Prefs.mcpUrl; Relay.restart(ctx) }, height = 44.dp)
        }
        Hint(
            "Claude: Settings › Connectors › Add custom connector\n" +
                "ChatGPT: Settings › Connectors › Developer mode › Create\n" +
                "Claude Code: claude mcp add --transport http vayu <link>\n" +
                "Small-context models: add ?tools=core to the link (15 tools instead of 25, fewer tokens per conversation).",
        )
    }
}

/**
 * First run of a public build: no relay yet. The user deploys one to their own Render account
 * with the Deploy button, then hands its address back by tapping Connect on the relay's page,
 * copying it (picked up when VAYU comes back to the front), or pasting it.
 */
@Composable
private fun RelaySetup(onConnected: () -> Unit) {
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
    Hint("Your AI reaches this phone through a small relay server. It runs free on your own Render account, so only you use it.")
    Step(false, "1. Deploy the relay", "Sign in to Render (free: GitHub, Google or email), tap Deploy Blueprint, and wait until it says Live, about 3 minutes.", button = "Deploy") {
        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(BuildConfig.DEPLOY_URL))) } catch (_: Exception) { }
    }
    Step(false, "2. Connect it", "On the relay's Render page, open its address (it ends in onrender.com) and tap Connect VAYU. Or copy the address and come back.", button = "Paste") {
        val found = RelayAddress.find(clipboardText(ctx))
        if (found != null) { address = found; connect(found) } else note = "Nothing to paste: copy the relay's address first."
    }
    InkField(address, { address = it }, "https://vayu-relay-xxxx.onrender.com", label = "Relay address")
    if (address.isNotBlank()) InkButton(if (busy) "Checking…" else "Connect", { connect(address) }, kind = Btn.INK)
    if (note.isNotEmpty()) Hint(note, color = if (busy) V.Muted else V.Bad)
}

private fun clipboardText(ctx: Context): String? = try {
    ctx.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }
        ?.getItemAt(0)?.coerceToText(ctx)?.toString()
} catch (_: Exception) { null }

// ---------------------------------------------------------------- Aurora + safety

@Composable
private fun AuroraSection() {
    var show by remember { mutableStateOf(Prefs.showMode) }
    var pointer by remember { mutableStateOf(Prefs.pointerEnabled) }
    var vol by remember { mutableStateOf(Prefs.volumeKill) }
    var note by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Section("Aurora and safety") {
        Toggle("Show Aurora on screen", "The bot that points at every tap, swipe and field", pointer) { pointer = it; Prefs.pointerEnabled = it }
        Toggle("Show mode", "Slower, clearer moves for screen recordings", show) { show = it; Prefs.showMode = it }
        Toggle("Volume Down kill switch", "Press Volume Down three times within 1.5 s", vol) { vol = it; Prefs.volumeKill = it }
        InkButton("Try Aurora", {
            val svc = VayuAccessibilityService.instance
            if (svc == null) { note = "Turn on screen access first."; return@InkButton }
            note = ""
            scope.launch {
                val b = svc.screenBox()
                Agent.touch("tapping \"a button\"")
                svc.overlay.pointAt(b.w / 4, b.h / 3, null, null)
                svc.overlay.tapFx(b.w / 4, b.h / 3, 0)
                delay(500)
                Agent.touch("long-pressed \"a photo\"")
                svc.overlay.pointAt(b.w * 3 / 4, b.h / 2, null, null)
                svc.overlay.tapFx(b.w * 3 / 4, b.h / 2, 700)
                delay(900)
                Agent.touch("swiping up")
                svc.overlay.pointAt(b.w / 2, b.h * 2 / 3, null, null)
                svc.overlay.swipeFx(b.w / 2, b.h * 2 / 3, b.w / 2, b.h / 3, 400)
                delay(600)
                Agent.touch("done")
            }
        }, icon = R.drawable.ic_play)
        if (note.isNotEmpty()) Hint(note, color = V.Bad)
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
            Text(title, color = V.Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(hint, color = V.Muted, fontSize = 12.sp, lineHeight = 16.sp)
        }
        Switch(
            checked = value, onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = V.Ink, checkedTrackColor = V.Sun, checkedBorderColor = V.Ink,
                uncheckedThumbColor = V.Faint, uncheckedTrackColor = V.Card, uncheckedBorderColor = V.Faint,
            ),
        )
    }
}

// ---------------------------------------------------------------- log + kill

@Composable
private fun ActivitySection(log: List<LogEntry>) {
    val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    val tnum = TextStyle(fontFeatureSettings = "tnum")
    Section("What your AI did") {
        if (log.isEmpty()) Hint("Nothing yet. Every call your AI makes appears here.")
        log.take(25).forEach { e ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(fmt.format(Date(e.time)), color = V.Muted, fontSize = 12.sp, style = tnum)
                Spacer(Modifier.width(10.dp))
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (e.ok) V.Ok else V.Bad))
                Spacer(Modifier.width(10.dp))
                Text(e.tool, color = V.Ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.width(8.dp))
                Text(e.note, color = V.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text("${e.ms} ms", color = V.Muted, fontSize = 11.sp, style = tnum)
            }
        }
        if (Agent.history.value.isNotEmpty()) InkButton("Clear recent tasks", { Tasks.clearHistory() }, height = 40.dp)
    }
}

@Composable
private fun KillSection(control: Control) {
    val ctx = LocalContext.current
    Section("Kill switch") {
        Hint("Disconnects your AI and refuses every action until you turn VAYU back on.")
        if (control == Control.KILLED) {
            InkButton("Turn VAYU back on", { Agent.rearm(ctx) }, Modifier.fillMaxWidth(), Btn.INK, icon = R.drawable.ic_power)
        } else {
            InkButton("Turn VAYU off", { Agent.kill(ctx) }, Modifier.fillMaxWidth(), Btn.DANGER, icon = R.drawable.ic_power)
        }
    }
}
