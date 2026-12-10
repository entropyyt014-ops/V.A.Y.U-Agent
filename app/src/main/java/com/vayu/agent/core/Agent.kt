package com.vayu.agent.core

import android.content.Context
import com.vayu.agent.net.Relay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * ACTIVE   AI may act.
 * PAUSED   user pressed "Take over": actions wait (up to a minute) for Resume.
 * STOPPED  user pressed STOP: current action cancelled, further actions refused until Resume.
 * HANDOFF  AI called ask_user: waiting for the user to press Done.
 * KILLED   kill switch: relay disconnected, everything refused until re-armed in the app.
 */
enum class Control { ACTIVE, PAUSED, STOPPED, HANDOFF, KILLED }

enum class Conn { NO_RELAY, OFF, CONNECTING, ONLINE, ERROR }

data class LogEntry(val time: Long, val tool: String, val ok: Boolean, val ms: Long, val note: String)

enum class StepState { RUNNING, DONE, FAILED }

/** [id] ties a step to the tool call that runs it (see Tasks.callStarted). */
data class TaskStep(val label: String, val state: StepState, val id: Long = 0)

/**
 * One task as the user sees it: a request typed into VAYU, or a burst of calls from an AI over MCP.
 * [tokens] is real usage for VAYU's own brain and an estimate of VAYU's replies (chars / 3.6) for MCP.
 */
data class TaskRun(
    val id: Long,
    val title: String,
    val fromApp: Boolean,
    val steps: List<TaskStep> = emptyList(),
    val tokens: Int = 0,
    /** Known step count (run_steps / routine), else 0. */
    val total: Int = 0,
    val startedAt: Long = System.currentTimeMillis(),
    val endedAt: Long = 0,
    val ok: Boolean = true,
    val result: String? = null,
) {
    val active get() = endedAt == 0L
}

object Agent {
    val control = MutableStateFlow(Control.ACTIVE)
    val conn = MutableStateFlow(Conn.OFF)
    val connDetail = MutableStateFlow("")
    /** Short human text for the status pill, e.g. tapping "Post". */
    val status = MutableStateFlow("Idle")
    /** (current, total) while run_steps runs; (0,0) otherwise. */
    val step = MutableStateFlow(0 to 0)
    val lastActivity = MutableStateFlow(0L)
    val handoffMessage = MutableStateFlow<String?>(null)
    val log = MutableStateFlow<List<LogEntry>>(emptyList())
    /** The task running now (or the last one, until the next starts). */
    val task = MutableStateFlow<TaskRun?>(null)
    /** Finished tasks, newest first (persisted, see [Tasks]). */
    val history = MutableStateFlow<List<TaskRun>>(emptyList())

    @Volatile private var handoff: CompletableDeferred<Boolean>? = null
    @Volatile var stopHook: (() -> Unit)? = null
    /**
     * Until this uptime, volume drops come from the AI's own actions (device volume, ringer, DND,
     * a volume slider), so the volume-broadcast kill detector must not count them.
     */
    @Volatile var aiAudioUntil: Long = 0L

    /**
     * Marks the next 2.5 s as the AI's own audio change. Set per action, not per call, so the
     * user's Volume Down presses still kill VAYU while a long call waits (ask_user, wait_for).
     */
    fun quietAudio() { aiAudioUntil = android.os.SystemClock.uptimeMillis() + 2500 }

    fun init() {
        control.value = if (Prefs.armed) Control.ACTIVE else Control.KILLED
    }

    fun touch(text: String) {
        status.value = text
        lastActivity.value = System.currentTimeMillis()
    }

    fun record(tool: String, ok: Boolean, ms: Long, note: String) {
        log.update { (listOf(LogEntry(System.currentTimeMillis(), tool, ok, ms, note)) + it).take(60) }
    }

    fun stop() {
        if (control.value == Control.KILLED) return
        control.value = Control.STOPPED
        handoff?.complete(false)
        stopHook?.invoke()
        touch("Stopped")
    }

    fun takeOver() {
        if (control.value == Control.ACTIVE) control.value = Control.PAUSED
        stopHook?.invoke()
        touch("You have control")
    }

    fun resume() {
        if (control.value == Control.PAUSED || control.value == Control.STOPPED) control.value = Control.ACTIVE
        touch("Resumed")
    }

    suspend fun askUser(message: String): Boolean {
        val d = CompletableDeferred<Boolean>()
        handoff = d
        handoffMessage.value = message
        control.value = Control.HANDOFF
        try {
            return d.await()
        } finally {
            handoff = null
            handoffMessage.value = null
            if (control.value == Control.HANDOFF) control.value = Control.ACTIVE
        }
    }

    fun finishHandoff(done: Boolean) {
        handoff?.complete(done)
    }

    fun kill(ctx: Context) {
        Prefs.armed = false
        control.value = Control.KILLED
        handoff?.complete(false)
        stopHook?.invoke()
        Relay.stop()
        AgentService.stop(ctx)
        touch("Killed")
    }

    fun rearm(ctx: Context) {
        Prefs.armed = true
        control.value = Control.ACTIVE
        AgentService.start(ctx)
        touch("Armed")
    }
}
