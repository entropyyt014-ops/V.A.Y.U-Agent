package com.vayu.agent.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vayu.agent.R
import com.vayu.agent.core.Agent
import com.vayu.agent.a11y.VayuAccessibilityService
import com.vayu.agent.core.Tasks
import com.vayu.agent.tools.ToolRouter
import kotlinx.coroutines.launch
import org.json.JSONObject
import com.vayu.agent.core.Conn
import com.vayu.agent.core.Control
import com.vayu.agent.core.Prefs
import com.vayu.agent.core.TaskRun
import com.vayu.agent.tools.Flow

internal val RedSoft = Color(0xFFFFDCD8)

/** The chip in the header: who can use the phone right now. */
internal fun stateChip(conn: Conn, control: Control, task: TaskRun?, access: Access, live: Boolean = false): Pair<String, Color> = when {
    control == Control.KILLED -> "Off" to RedSoft
    control == Control.HANDOFF -> "Needs you" to V.Sun
    control == Control.PAUSED -> "You have it" to V.Hair
    control == Control.STOPPED -> "Stopped" to RedSoft
    live && conn == Conn.ONLINE -> "● Live: AI sees screen" to V.Sun
    task?.active == true -> "Task active" to V.Sun
    !access.screen -> "Setup" to V.Hair
    conn == Conn.ONLINE -> "Ready" to V.Sun
    conn == Conn.CONNECTING -> "Connecting" to V.Hair
    else -> "Offline" to V.Hair
}

/**
 * Home: Aurora, who has the phone, the MCP link, routines and recent tasks. Tasks start in the
 * user's AI app (Claude, ChatGPT, Claude Code) over MCP; there is no brain inside VAYU.
 */
@Composable
internal fun HomeScreen(access: Access, openTask: () -> Unit, openSettings: () -> Unit) {
    val liveConn by Agent.conn.collectAsStateWithLifecycle()
    val conn = if (Prefs.relayUrl.isEmpty()) Conn.NO_RELAY else liveConn
    val control by Agent.control.collectAsStateWithLifecycle()
    val task by Agent.task.collectAsStateWithLifecycle()
    val history by Agent.history.collectAsStateWithLifecycle()
    val streaming by com.vayu.agent.live.LiveStream.on.collectAsStateWithLifecycle()
    var routinesOpen by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    val (chip, chipColor) = stateChip(conn, control, task, access, streaming)

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Header(chip, chipColor, onSettings = openSettings)

        if (!access.essentials || conn == Conn.NO_RELAY) SetupBanner(access, conn, openSettings)
        val live = task
        if (live != null && live.active) LiveRow(live, openTask)

        Box(Modifier.fillMaxWidth().padding(top = 2.dp), contentAlignment = Alignment.Center) {
            Aurora(R.drawable.aurora_wave, 168.dp)
        }

        StatusCard(conn, control, openSettings)

        ActionRow("Run routine", R.drawable.ic_routine, onClick = { routinesOpen = !routinesOpen })
        if (routinesOpen) Routines(
            onRun = { name -> val why = runRoutine(name); if (why == null) { note = ""; openTask() } else note = why },
        )
        if (note.isNotEmpty()) Hint(note, color = V.Bad)

        Spacer(Modifier.height(4.dp))
        SectionLabel("Recent tasks")
        if (history.isEmpty()) {
            Hint("Nothing yet. Every task your AI runs on this phone shows up here.")
        } else {
            Column {
                val shown = history.take(6)
                shown.forEachIndexed { i, t -> RecentRow(t, first = i == 0, last = i == shown.lastIndex) }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** What the user can do right now, in one card. */
@Composable
private fun StatusCard(conn: Conn, control: Control, openSettings: () -> Unit) {
    val ctx = LocalContext.current
    val ask by Agent.handoffMessage.collectAsStateWithLifecycle()
    var copied by remember { mutableStateOf(false) }
    val (title, line) = when (control) {
        Control.KILLED -> "VAYU is off" to "Nothing runs and your AI is disconnected until you turn it back on."
        Control.STOPPED -> "Stopped" to "Your AI's actions are refused until you hand the phone back."
        Control.PAUSED -> "You have the phone" to "Your AI waits until you hand it back."
        Control.HANDOFF -> "Your AI needs you" to (ask ?: "Do the step it asked for, then tap Done.")
        Control.ACTIVE -> when (conn) {
            Conn.ONLINE -> "Ready for your AI" to "Ask Claude, ChatGPT or Claude Code to do something on this phone. Aurora shows every tap."
            Conn.NO_RELAY -> "Connect your AI" to "Your AI reaches this phone through a free relay on your own Render account. About 5 minutes."
            Conn.CONNECTING -> "Connecting…" to "Reaching your relay. A sleeping free relay takes up to a minute to wake."
            else -> "Your AI can't reach this phone" to "The relay isn't answering. Check it in Settings."
        }
    }
    Column(Modifier.fillMaxWidth().inked().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, color = V.Ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        Hint(line)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                control == Control.KILLED -> InkButton("Turn VAYU back on", { Agent.rearm(ctx) }, Modifier.weight(1f), Btn.INK)
                control == Control.HANDOFF -> {
                    InkButton("Done", { Agent.finishHandoff(true) }, Modifier.weight(1f), Btn.SUN)
                    InkButton("I can't", { Agent.finishHandoff(false) }, Modifier.weight(1f))
                }
                control == Control.PAUSED || control == Control.STOPPED ->
                    InkButton("Hand back to AI", { Agent.resume() }, Modifier.weight(1f), Btn.INK)
                conn == Conn.NO_RELAY || conn == Conn.ERROR || conn == Conn.OFF ->
                    InkButton("Set up", openSettings, Modifier.weight(1f), Btn.INK)
                else -> {
                    InkButton(if (copied) "Copied" else "Copy MCP link", {
                        ctx.getSystemService(android.content.ClipboardManager::class.java)
                            .setPrimaryClip(android.content.ClipData.newPlainText("VAYU MCP", Prefs.mcpUrl))
                        copied = true
                    }, Modifier.weight(1f), Btn.SUN, icon = R.drawable.ic_copy)
                    InkButton("Share", {
                        ctx.startActivity(
                            android.content.Intent.createChooser(
                                android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                                    .putExtra(android.content.Intent.EXTRA_TEXT, Prefs.mcpUrl),
                                "VAYU MCP link",
                            ),
                        )
                    }, icon = R.drawable.ic_share)
                }
            }
        }
    }
}

/** Runs a saved routine on the phone: no AI, no tokens. Returns why it can't, or null. */
private fun runRoutine(name: String): String? {
    if (Agent.task.value?.active == true) return "A task is already running."
    if (VayuAccessibilityService.instance == null) return "Turn on screen access first (Settings)."
    if (Agent.control.value != Control.ACTIVE) return "Hand the phone back to VAYU first."
    Tasks.startOwn("Routine “$name”")
    ToolRouter.work.launch {
        val r = ToolRouter.call("routine", JSONObject().put("action", "run").put("name", name))
        val text = r.optJSONArray("content")?.optJSONObject(0)?.optString("text").orEmpty()
        Tasks.finish(ok = !r.optBoolean("isError"), result = text.lineSequence().firstOrNull()?.take(120))
    }
    return null
}

@Composable
private fun SetupBanner(access: Access, conn: Conn, open: () -> Unit) {
    val left = buildList {
        if (!access.screen) add("turn on screen access")
        if (!access.battery) add("keep VAYU running")
        if (conn == Conn.NO_RELAY) add("connect your AI")
    }
    Row(
        Modifier.fillMaxWidth().inked(fill = V.SunSoft).clickable(onClick = open).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Finish setup", color = V.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(left.joinToString(", ").replaceFirstChar { it.uppercase() }, color = V.Muted, fontSize = 13.sp, lineHeight = 18.sp)
        }
        Spacer(Modifier.width(10.dp))
        InkButton("Open", onClick = open, kind = Btn.INK, height = 40.dp)
    }
}

@Composable
private fun LiveRow(t: TaskRun, open: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().inked().clickable(onClick = open).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(12.dp).clip(CircleShape).background(V.Sun).padding(1.dp))
        Spacer(Modifier.width(12.dp))
        Text(t.title, color = V.Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text("Watch", color = V.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Routines(onRun: (String) -> Unit) {
    val saved = remember { Flow.saved() }
    Column(Modifier.fillMaxWidth().inked().padding(vertical = 6.dp)) {
        if (saved.isEmpty()) {
            Hint(
                "No routines yet. Ask your AI to save one (run_steps with save_as, or routine action=save). " +
                    "A routine replays its steps with no AI at all: zero tokens.",
                Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
        saved.forEach { (name, params) ->
            Row(
                Modifier.fillMaxWidth().clickable(enabled = params.isEmpty()) { onRun(name) }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.material3.Icon(
                    androidx.compose.ui.res.painterResource(R.drawable.ic_play), contentDescription = null, tint = V.Ink,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(name, color = V.Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(
                        if (params.isEmpty()) "Runs on the phone: no AI, no tokens" else "Needs ${params.joinToString()}: ask your AI to run it",
                        color = V.Muted, fontSize = 12.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun RecentRow(t: TaskRun, first: Boolean, last: Boolean) {
    Row(Modifier.fillMaxWidth().height(46.dp), verticalAlignment = Alignment.CenterVertically) {
        // A dot on a thin line: the list reads as one timeline.
        Box(Modifier.width(18.dp).fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.width(1.5.dp).weight(1f).background(if (first) Color.Transparent else V.Hair))
                Box(Modifier.width(1.5.dp).weight(1f).background(if (last) Color.Transparent else V.Hair))
            }
            Box(
                Modifier.size(10.dp).clip(CircleShape).background(if (t.ok) V.Faint else V.Bad, RoundedCornerShape(50)),
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(t.title, color = V.Ink, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(10.dp))
        Text(ago(t.endedAt.takeIf { it > 1 } ?: t.startedAt), color = V.Muted, fontSize = 13.sp)
    }
}
