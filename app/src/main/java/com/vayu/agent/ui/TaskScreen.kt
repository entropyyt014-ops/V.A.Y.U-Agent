package com.vayu.agent.ui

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vayu.agent.R
import com.vayu.agent.core.Agent
import com.vayu.agent.core.Control
import com.vayu.agent.core.StepState
import com.vayu.agent.core.TaskStep
import com.vayu.agent.overlay.Overlay

/** The live task: Aurora at work, the step timeline, steps and tokens, and the Stop button. */
@Composable
internal fun TaskScreen(onHome: () -> Unit) {
    val ctx = LocalContext.current
    val task by Agent.task.collectAsStateWithLifecycle()
    val control by Agent.control.collectAsStateWithLifecycle()
    val status by Agent.status.collectAsStateWithLifecycle()
    val step by Agent.step.collectAsStateWithLifecycle()
    val ask by Agent.handoffMessage.collectAsStateWithLifecycle()
    val t = task
    val active = t?.active == true

    val (chip, chipColor) = when {
        control == Control.KILLED -> "Off" to RedSoft
        control == Control.HANDOFF -> "Needs you" to V.Sun
        control == Control.STOPPED -> "Stopped" to RedSoft
        control == Control.PAUSED -> "You have it" to V.Hair
        active -> "Task active" to V.Sun
        t != null && !t.ok -> "Didn't finish" to RedSoft
        t != null -> "Done" to V.Hair
        else -> "" to V.Hair
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Header(chip, chipColor, onBack = onHome, title = "VAYU")
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(Modifier.height(4.dp))
            Aurora(
                if (active) R.drawable.aurora_work else R.drawable.aurora_wave, 150.dp,
                bob = active && control == Control.ACTIVE, lookDown = active,
            )
            Text(
                t?.title ?: "No task yet", color = V.Ink, fontSize = 21.sp, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
            )
            if (t == null) {
                Hint("When your AI uses this phone, every step shows up here as it happens.", center = true)
            } else {
                Timeline(t.steps, if (control == Control.ACTIVE) Overlay.human(status) else "")
                val n = t.steps.size
                val stepText = when {
                    step.second > 0 -> "Step ${step.first} of ${step.second}"
                    active -> "Step $n"
                    else -> "$n step${if (n == 1) "" else "s"}"
                }
                val tokens = if (t.tokens > 0) " • ${"%,d".format(t.tokens)} tokens" else ""
                Text(
                    stepText + tokens, color = V.Muted, fontSize = 13.sp,
                    modifier = Modifier.clip(CircleShape).border(1.5.dp, V.Hair, CircleShape).padding(horizontal = 14.dp, vertical = 6.dp),
                )
                if (!t.fromApp && t.tokens > 0) Hint("Tokens = the size of VAYU's replies to your AI.", center = true)
                t.result?.takeIf { !active }?.let { Hint(it, center = true) }
            }
            if (control == Control.HANDOFF) HandoffCard(ask)
            Spacer(Modifier.height(8.dp))
        }
        Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                control == Control.KILLED ->
                    InkButton("Turn VAYU back on", { Agent.rearm(ctx) }, Modifier.fillMaxWidth(), Btn.INK, height = 56.dp)
                control == Control.PAUSED || control == Control.STOPPED ->
                    InkButton("Hand back to AI", { Agent.resume() }, Modifier.fillMaxWidth(), Btn.INK, height = 56.dp)
                active -> {
                    InkButton(
                        "Stop Task", { Agent.stop() }, Modifier.fillMaxWidth(), Btn.INK, height = 56.dp,
                        lead = {
                            Box(Modifier.size(14.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(3.dp)).background(V.Sun))
                            Spacer(Modifier.width(10.dp))
                        },
                    )
                    InkButton("Take over", { Agent.takeOver() }, Modifier.fillMaxWidth())
                }
                else -> InkButton("Back home", onHome, Modifier.fillMaxWidth(), height = 54.dp)
            }
        }
    }
}

/** Steps as a vertical timeline: ✓ done, yellow dot running, red ✕ failed. Shows the last few. */
@Composable
private fun Timeline(steps: List<TaskStep>, live: String) {
    val max = 6
    val hidden = (steps.size - max).coerceAtLeast(0)
    val shown = steps.takeLast(max)
    Column(Modifier.fillMaxWidth().inked().padding(horizontal = 16.dp, vertical = 14.dp)) {
        if (hidden > 0) {
            Text("$hidden earlier step${if (hidden == 1) "" else "s"}", color = V.Muted, fontSize = 13.sp, modifier = Modifier.padding(start = 36.dp, bottom = 8.dp))
        }
        if (shown.isEmpty()) Text("Starting…", color = V.Muted, fontSize = 15.sp)
        shown.forEachIndexed { i, s ->
            val running = s.state == StepState.RUNNING
            val label = if (running && live.isNotEmpty()) live else s.label
            Row(Modifier.fillMaxWidth()) {
                Column(Modifier.width(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    StepMark(s.state)
                    if (i < shown.lastIndex) Box(Modifier.width(1.8.dp).height(26.dp).background(V.Ink))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f).heightIn(min = 48.dp)) {
                    Text(label, color = V.Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        when (s.state) {
                            StepState.DONE -> {
                                Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = V.Ok, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Done", color = V.Muted, fontSize = 13.sp)
                            }
                            StepState.RUNNING -> Text("In progress", color = V.Muted, fontSize = 13.sp)
                            StepState.FAILED -> Text("Didn't work", color = V.Bad, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StepMark(state: StepState) {
    val (fill, icon, tint) = when (state) {
        StepState.DONE -> Triple(V.Card, R.drawable.ic_check, V.Ink)
        StepState.RUNNING -> Triple(V.Sun, null, V.Ink)
        StepState.FAILED -> Triple(V.Card, R.drawable.ic_close, V.Bad)
    }
    Box(
        Modifier.size(22.dp).clip(CircleShape).background(fill, CircleShape)
            .border(1.8.dp, if (state == StepState.FAILED) V.Bad else V.Ink, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = Modifier.size(13.dp))
    }
}

@Composable
private fun HandoffCard(ask: String?) {
    Column(Modifier.fillMaxWidth().inked(fill = V.SunSoft).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Your AI needs you", color = V.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Text(ask ?: "Do the step it asked for, then tap Done.", color = V.Ink, fontSize = 15.sp, lineHeight = 21.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            InkButton("Done", { Agent.finishHandoff(true) }, Modifier.weight(1f), Btn.INK)
            InkButton("I can't", { Agent.finishHandoff(false) }, Modifier.weight(1f))
        }
    }
}
