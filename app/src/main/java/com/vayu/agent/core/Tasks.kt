package com.vayu.agent.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Turns tool calls into tasks the user can follow: the live timeline and the Recent tasks list.
 *
 * A task typed into VAYU starts and ends with its brain run. Calls from an AI over MCP have no
 * "task" around them, so a burst of calls is one task: it starts with the first call and ends
 * after [MCP_GAP_MS] without one.
 */
object Tasks {
    private const val MCP_GAP_MS = 45_000L
    private const val KEEP_STEPS = 40
    private const val KEEP_HISTORY = 20
    /** Same conversion as docs/RESULTS.md: characters of reply per token. */
    private const val CHARS_PER_TOKEN = 3.6

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var file: File? = null
    private val apps = LinkedHashSet<String>()
    /** Calls started and not yet ended, queued ones included. Guarded by this object's lock. */
    private var inFlight = 0
    private var lastStep = 0L
    private val endMcp = Runnable { endIfIdle() }

    fun init(ctx: Context) {
        val f = File(ctx.filesDir, "tasks.json")
        file = f
        io.execute {
            val list = try { parse(JSONArray(f.readText())) } catch (_: Exception) { emptyList() }
            Agent.history.value = list
        }
    }

    // ---------------------------------------------------------------- VAYU's own brain

    @Synchronized
    fun startOwn(title: String) {
        if (Agent.task.value?.active == true) finish(ok = true, result = null)
        main.removeCallbacks(endMcp)
        synchronized(apps) { apps.clear() }
        Agent.task.value = TaskRun(id = System.currentTimeMillis(), title = title, fromApp = true)
    }

    fun addTokens(n: Int) = Agent.task.update { t -> if (t == null || !t.active) t else t.copy(tokens = t.tokens + n) }

    fun note(text: String) = Agent.task.update { t -> if (t == null || !t.active) t else t.copy(result = text) }

    // ---------------------------------------------------------------- every tool call

    /**
     * Calls can arrive together (the relay runs each MCP message as it comes) and then wait on
     * ToolRouter's lock, so each call gets its own step id, and an MCP task ends only after
     * [MCP_GAP_MS] with no call running or queued. Returns the id to pass to [callEnded].
     */
    @Synchronized
    fun callStarted(): Long {
        inFlight++
        main.removeCallbacks(endMcp)
        val t = Agent.task.value
        if (t == null || !t.active) {
            synchronized(apps) { apps.clear() }
            Agent.task.value = TaskRun(id = System.currentTimeMillis(), title = "Your AI is working", fromApp = false)
        }
        val id = ++lastStep
        Agent.task.update { it?.copy(steps = (it.steps + TaskStep("Working…", StepState.RUNNING, id)).takeLast(KEEP_STEPS)) }
        return id
    }

    @Synchronized
    fun callEnded(step: Long, ok: Boolean, label: String, replyChars: Int, app: String?) {
        if (inFlight > 0) inFlight--
        if (app != null && app != "unknown") synchronized(apps) { apps += app }
        Agent.task.update { t ->
            if (t == null || !t.active) return@update t
            val steps = t.steps.toMutableList()
            val i = steps.indexOfFirst { it.id == step }
            // Not in this task: it was ended under the call (a routine started from the app).
            if (i < 0) return@update t
            steps[i] = TaskStep(label, if (ok) StepState.DONE else StepState.FAILED, step)
            val tokens = if (t.fromApp) t.tokens else t.tokens + (replyChars / CHARS_PER_TOKEN).toInt()
            val title = if (t.fromApp) t.title else liveTitle()
            t.copy(steps = steps, tokens = tokens, title = title)
        }
        if (inFlight == 0 && Agent.task.value?.fromApp == false) main.postDelayed(endMcp, MCP_GAP_MS)
    }

    @Synchronized
    private fun endIfIdle() {
        if (inFlight == 0) finish(ok = true, result = null)
    }

    /** Ends the running task and files it under Recent tasks. */
    @Synchronized
    fun finish(ok: Boolean, result: String?) {
        main.removeCallbacks(endMcp)
        val t = Agent.task.value ?: return
        if (!t.active) return
        val title = if (t.fromApp) t.title else doneTitle(t)
        val steps = t.steps.map { if (it.state == StepState.RUNNING) it.copy(state = StepState.FAILED) else it }
        // An AI over MCP retries failed steps on its own: judge its task by how the last step went.
        val good = if (t.fromApp) ok else ok && steps.lastOrNull()?.state != StepState.FAILED
        val done = t.copy(title = title, steps = steps, endedAt = System.currentTimeMillis(), ok = good, result = result ?: t.result)
        Agent.task.value = done
        Agent.history.update { (listOf(done.copy(steps = emptyList(), total = steps.size)) + it).take(KEEP_HISTORY) }
        save()
    }

    fun clearHistory() {
        Agent.history.value = emptyList()
        save()
    }

    private fun liveTitle(): String {
        val a = synchronized(apps) { apps.lastOrNull() }
        return if (a == null) "Your AI is working" else "Working in $a"
    }

    private fun doneTitle(t: TaskRun): String {
        val list = synchronized(apps) { apps.toList() }.filterNot { it.contains("Home", true) || it == "System UI" }
        return when {
            list.isEmpty() -> "Your AI used the phone"
            list.size == 1 -> "Used ${list[0]}"
            else -> "Used ${list.dropLast(1).take(2).joinToString(", ")} and ${list.last()}"
        } + if (t.steps.size > 1) " · ${t.steps.size} steps" else ""
    }

    // ---------------------------------------------------------------- storage

    private fun save() {
        val f = file ?: return
        val snapshot = Agent.history.value
        io.execute {
            val arr = JSONArray()
            for (t in snapshot) arr.put(
                JSONObject().put("id", t.id).put("title", t.title).put("app", t.fromApp).put("n", t.total)
                    .put("tokens", t.tokens).put("start", t.startedAt).put("end", t.endedAt).put("ok", t.ok)
                    .put("result", t.result ?: ""),
            )
            try { f.writeText(arr.toString()) } catch (_: Exception) { }
        }
    }

    private fun parse(arr: JSONArray): List<TaskRun> = (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        TaskRun(
            id = o.optLong("id"), title = o.optString("title"), fromApp = o.optBoolean("app"), total = o.optInt("n"),
            tokens = o.optInt("tokens"), startedAt = o.optLong("start"), endedAt = o.optLong("end").coerceAtLeast(1),
            ok = o.optBoolean("ok", true), result = o.optString("result").ifBlank { null },
        )
    }
}
