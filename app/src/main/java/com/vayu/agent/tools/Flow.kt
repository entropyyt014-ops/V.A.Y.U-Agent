package com.vayu.agent.tools

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.widget.Toast
import com.vayu.agent.core.Agent
import com.vayu.agent.tools.ToolRouter.Out
import com.vayu.agent.tools.ToolRouter.app
import com.vayu.agent.tools.ToolRouter.diffSince
import com.vayu.agent.tools.ToolRouter.settledSnap
import com.vayu.agent.tools.ToolRouter.snap
import com.vayu.agent.tools.ToolRouter.step
import com.vayu.agent.tools.ToolRouter.svc
import com.vayu.agent.tools.ToolRouter.tracker
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Several presses in one call, saved routines (new buttons the AI makes), and the human in the loop. */
internal object Flow {
    private var file: File? = null
    private var routines = JSONObject()
    private val READS = setOf("find", "get_screen")
    private val PARAM = Regex("\\{\\{\\s*(\\w+)\\s*\\}\\}")

    fun load(ctx: Context) {
        val f = File(ctx.filesDir, "routines.json")
        file = f
        routines = try { JSONObject(f.readText()) } catch (_: Exception) { JSONObject() }
    }

    private fun persist() { file?.writeText(routines.toString(1)) }

    suspend fun runSteps(a: JSONObject, title: String = ""): Out {
        val steps = a.optJSONArray("steps") ?: throw ToolError("steps must be an array of {tool, args, expect?}")
        val n = steps.length()
        if (n == 0) throw ToolError("steps is empty")
        val before = tracker.last
        val report = StringBuilder()
        val head = if (title.isEmpty()) "" else "$title: "
        try {
            for (i in 0 until n) {
                val st = steps.optJSONObject(i) ?: throw ToolError("step ${i + 1} is not an object")
                val tool = st.optString("tool")
                if (tool == "run_steps" || tool == "routine") throw ToolError("step ${i + 1}: $tool cannot run inside steps")
                val args = st.optJSONObject("args") ?: JSONObject()
                Agent.step.value = (i + 1) to n
                val r = step(tool, args)
                if (r.isError) {
                    return Out("✗ ${head}step ${i + 1}/$n $tool failed: ${r.text}\n" + report + "now:\n" + (tracker.last?.format() ?: ""), true)
                }
                val expect = st.optString("expect").trim()
                if (expect.isNotEmpty()) {
                    val ok = withTimeoutOrNull(4000) {
                        while (true) {
                            val s = snap()
                            if (s.elements.any { it.label.contains(expect, true) || (it.value?.contains(expect, true) ?: false) }) break
                            svc().settle(200, 800)
                        }
                        true
                    } ?: false
                    if (!ok) {
                        return Out("✗ ${head}step ${i + 1}/$n $tool ok but expected \"$expect\" is not on screen.\n" + report + "now:\n" + (tracker.last?.format() ?: ""), true)
                    }
                }
                // Reads (clipboard, find, notifications list...) keep their answer; actions keep one line.
                val shown = if (tool in READS || (tool == "edit" && args.optString("action") == "get_clipboard") ||
                    (tool == "notifications" && args.optString("action", "list") == "list") ||
                    (tool == "apps" && args.optString("action") in setOf("list", "current", "recent", "info"))
                ) r.text.take(600).trimEnd() else r.text.lineSequence().first()
                report.append("✓ ${i + 1}. ").append(shown.removePrefix("✓ ")).append('\n')
            }
        } finally {
            Agent.step.value = 0 to 0
        }
        val saveAs = a.optString("save_as").trim()
        if (saveAs.isNotEmpty()) save(saveAs, steps, a.optString("description"))
        // A fresh read: the last step's own snapshot can predate a slow screen change (Save closing a form).
        svc().settle(300, 1500, minMs = 0, since = ToolRouter.actedAt, firstEventMs = 0)
        val after = snap()
        return Out("✓ $head$n/$n steps" + (if (saveAs.isNotEmpty()) " · saved as routine \"$saveAs\"" else "") + "\n$report" + diffSince(before, after))
    }

    // ---------------------------------------------------------------- routines

    /** Saved routines and the arguments each needs, for the app's Run routine list. */
    fun saved(): List<Pair<String, List<String>>> =
        routines.keys().asSequence().toList().sorted().map { k ->
            k to (routines.optJSONObject(k)?.optJSONArray("steps")?.let { params(it) } ?: emptyList())
        }

    private fun params(steps: JSONArray) = PARAM.findAll(steps.toString()).map { it.groupValues[1] }.distinct().toList()

    private fun save(name: String, steps: JSONArray, description: String) {
        for (i in 0 until steps.length()) {
            val t = steps.optJSONObject(i)?.optString("tool") ?: throw ToolError("step ${i + 1} is not an object")
            if (t !in ToolRouter.NAMES && t != "tap_text" && t != "list_apps") throw ToolError("step ${i + 1}: unknown tool \"$t\"")
            if (t == "run_steps" || t == "routine") throw ToolError("step ${i + 1}: $t cannot be inside a routine")
        }
        routines.put(name, JSONObject().put("description", description).put("steps", steps).put("saved", System.currentTimeMillis()))
        persist()
    }

    suspend fun routine(a: JSONObject, top: Boolean): Out {
        val act = a.optString("action").ifBlank { "list" }
        val name = a.optString("name").trim()
        fun need(): JSONObject {
            if (name.isEmpty()) throw ToolError("Give the routine name.")
            return routines.optJSONObject(name) ?: throw ToolError("No routine \"$name\". Saved: ${routines.keys().asSequence().joinToString().ifEmpty { "none" }}")
        }
        return when (act) {
            "list" -> {
                if (routines.length() == 0) return Out("no routines saved yet (routine action=save, or run_steps save_as=)")
                Out(routines.keys().asSequence().joinToString("\n") { k ->
                    val r = routines.getJSONObject(k)
                    val p = params(r.getJSONArray("steps"))
                    "$k (${r.getJSONArray("steps").length()} steps${if (p.isNotEmpty()) "; args: ${p.joinToString()}" else ""})" +
                        r.optString("description").takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                })
            }
            "show" -> Out("$name:\n" + need().getJSONArray("steps").toString(1))
            "save" -> {
                if (name.isEmpty()) throw ToolError("Give name.")
                val steps = a.optJSONArray("steps") ?: throw ToolError("save needs steps = [{tool, args, expect?}], {{param}} for values given at run time")
                save(name, steps, a.optString("description"))
                val p = params(steps)
                Out("✓ saved routine \"$name\" (${steps.length()} steps${if (p.isNotEmpty()) "; args: ${p.joinToString()}" else ""})")
            }
            "delete" -> { need(); routines.remove(name); persist(); Out("✓ deleted routine \"$name\"") }
            "run" -> {
                if (!top) throw ToolError("routine run cannot be nested")
                val r = need()
                val args = a.optJSONObject("args") ?: JSONObject()
                var json = r.getJSONArray("steps").toString()
                val missing = params(r.getJSONArray("steps")).filter { !args.has(it) }
                if (missing.isNotEmpty()) throw ToolError("routine \"$name\" needs args: ${missing.joinToString()}")
                for (k in args.keys()) {
                    val q = JSONObject.quote(args.get(k).toString())
                    json = PARAM.replace(json) { m -> if (m.groupValues[1] == k) Regex.escapeReplacement(q.substring(1, q.length - 1)) else m.value }
                }
                runSteps(JSONObject().put("steps", JSONArray(json)), "routine $name")
            }
            else -> throw ToolError("action must be list, show, save, run or delete")
        }
    }

    // ---------------------------------------------------------------- human

    suspend fun askUser(a: JSONObject): Out {
        val msg = a.optString("message").ifBlank { "Please help with this step." }
        if (!a.optBoolean("wait", true)) {
            Agent.touch(msg.take(60))
            vibrate()
            Handler(Looper.getMainLooper()).post { Toast.makeText(app, "VAYU: $msg", Toast.LENGTH_LONG).show() }
            return Out("✓ shown to the user (not waiting): \"${msg.take(80)}\"")
        }
        val timeout = a.optLong("timeout_s", 300).coerceIn(10, 1800)
        Agent.touch("waiting for you")
        vibrate()
        val done = withTimeoutOrNull(timeout * 1000) { Agent.askUser(msg) }
        val (after, _) = settledSnap()
        val head = when (done) {
            true -> "✓ The user finished and tapped Done."
            false -> "✗ The user tapped Can't (or pressed STOP)."
            null -> "✗ No answer within ${timeout}s."
        }
        return Out("$head\nscreen:\n" + after.format(), done != true)
    }

    private fun vibrate() {
        try {
            app.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 120, 80, 120), -1))
        } catch (_: Exception) { }
    }
}
