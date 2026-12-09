package com.vayu.agent.tools

import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.accessibility.AccessibilityNodeInfo
import com.vayu.agent.a11y.VayuAccessibilityService
import com.vayu.agent.core.Agent
import com.vayu.agent.core.Control
import com.vayu.agent.screen.Box
import com.vayu.agent.screen.Element
import com.vayu.agent.screen.ScreenTracker
import com.vayu.agent.screen.Snapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * The executor: every tool call from any brain goes through [call]. One action at a time,
 * gated by the user's controls (Take over / STOP / kill switch), animated on the overlay,
 * and answered with the smallest useful text (usually a diff).
 */
object ToolRouter {
    private lateinit var app: Context
    private val mutex = Mutex()
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var current: Deferred<Out>? = null
    private val tracker = ScreenTracker()
    /** OCR lines from the last get_screen(ocr=true), tappable by id. */
    private var ocrTargets: Map<Int, Ocr.Line> = emptyMap()

    private val READ_ONLY = setOf("get_screen", "screenshot", "find", "list_apps")

    /** Must match relay/shared/tools.json (checked by a unit test). */
    val NAMES = listOf(
        "get_screen", "find", "tap", "tap_text", "type_text", "swipe", "press_key",
        "open_app", "open_link", "list_apps", "scroll_until", "wait_for", "run_steps", "ask_user", "file",
    )

    class Out(val text: String, val isError: Boolean = false, val image: Pair<String, String>? = null)

    fun init(ctx: Context) {
        app = ctx.applicationContext
        Agent.stopHook = { current?.cancel() }
    }

    suspend fun call(name: String, args: JSONObject): JSONObject {
        val t0 = SystemClock.uptimeMillis()
        val out = mutex.withLock {
            val job = work.async { guarded(name, args, top = true) }
            current = job
            try { job.await() } catch (_: CancellationException) { interrupted() } finally { current = null }
        }
        val ms = SystemClock.uptimeMillis() - t0
        Agent.record(name, !out.isError, ms, out.text.lineSequence().firstOrNull()?.take(80) ?: "")
        if (Agent.control.value == Control.ACTIVE) Agent.touch(if (out.isError) "⚠ ${out.text.take(40)}" else "done")
        return toJson(out)
    }

    private fun interrupted(): Out = when (Agent.control.value) {
        Control.PAUSED -> Out("The user took control of the phone and interrupted this action. Wait for them; do not retry yet.", true)
        Control.KILLED -> Out("Kill switch pressed on the phone. Stop now.", true)
        else -> Out("The user pressed STOP on the phone. Stop and wait for their instructions.", true)
    }

    private fun toJson(o: Out): JSONObject {
        val content = JSONArray()
        o.image?.let { content.put(JSONObject().put("type", "image").put("data", it.first).put("mimeType", "image/jpeg")) }
        content.put(JSONObject().put("type", "text").put("text", o.text))
        return JSONObject().put("content", content).put("isError", o.isError)
    }

    private suspend fun guarded(name: String, a: JSONObject, top: Boolean): Out = try {
        gate(name)
        dispatch(name, a, top)
    } catch (e: ToolError) {
        Out(e.message ?: "error", true)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Out("Internal error in $name: ${e.javaClass.simpleName}: ${e.message}", true)
    }

    private suspend fun gate(name: String) {
        when (Agent.control.value) {
            Control.KILLED -> throw ToolError("VAYU kill switch is on. The user must re-arm it in the VAYU app.")
            Control.HANDOFF -> throw ToolError("Waiting for the user to finish (ask_user).")
            Control.STOPPED -> if (name !in READ_ONLY) throw ToolError("The user pressed STOP on the phone. Stop and wait for their instructions.")
            Control.PAUSED -> if (name !in READ_ONLY) {
                Agent.touch("waiting for you to hand back control")
                val ok = withTimeoutOrNull(60_000) {
                    while (Agent.control.value == Control.PAUSED) delay(200)
                    Agent.control.value == Control.ACTIVE
                }
                if (ok != true) throw ToolError("The user has taken control of the phone. Wait, then try again or ask the user.")
            }
            Control.ACTIVE -> Unit
        }
    }

    private fun svc(): VayuAccessibilityService = VayuAccessibilityService.instance
        ?: throw ToolError("VAYU's accessibility service is off. Ask the user to turn it on: Settings > Accessibility > Installed apps > VAYU.")

    private fun snap(): Snapshot {
        val s = svc()
        val c = s.capture()
        ocrTargets = emptyMap()
        // No window (mid-transition): report it, but keep ids and the diff base untouched.
        if (c.root == null) return Snapshot(c.info, emptyList())
        // VAYU's own notification echoes its status ("waiting for X"): never let the AI see/match it.
        val els = s.parse(c).filterNot { it.label.startsWith("VAYU · ") || it.label == "VAYU" }
        return tracker.update(c.info, els)
    }

    /** Time the current action was fired; settle waits for the UI to react after it. */
    @Volatile private var actedAt = 0L

    private fun markAction() { actedAt = SystemClock.uptimeMillis() }

    private suspend fun settledSnap(quiet: Long = 300, max: Long = 3000): Pair<Snapshot, Long> {
        val before = tracker.last
        var ms = svc().settle(quiet, max, since = actedAt)
        var s = snap()
        // A screen that suddenly has far fewer elements is usually mid-transition
        // (activity recreated, page loading): give it one more quiet window.
        if (before != null && before.elements.size >= 4 && s.elements.size * 2 < before.elements.size) {
            ms += svc().settle(500, 2500, minMs = 150, since = 0)
            s = snap()
        }
        // Nothing changed yet: a slow app may still be starting. Give it one chance to react.
        if (before != null && ScreenTracker.diff(before, s) == "no visible change") {
            val mark = SystemClock.uptimeMillis()
            ms += svc().settle(quiet, 2500, minMs = 50, since = mark, firstEventMs = 1500)
            if (svc().lastEventAt >= mark) s = snap()
        }
        // A window change (new activity / app) often starts a few hundred ms after the tap,
        // after a first small reaction such as the keyboard closing. Catch it instead of
        // returning the in-between screen.
        if (before != null && before.info.pkg == s.info.pkg) {
            val mark = SystemClock.uptimeMillis()
            val t = svc().waitWindowSince(mark, 350)
            if (t > 0) {
                ms += (SystemClock.uptimeMillis() - mark) + svc().settle(quiet, 3000, minMs = 50, since = t)
                s = snap()
            }
        }
        // No window at all yet (app still drawing): poll briefly instead of reporting an empty screen.
        val t0 = SystemClock.uptimeMillis()
        while (s.elements.isEmpty() && SystemClock.uptimeMillis() - t0 < 4000) {
            delay(250)
            s = snap()
        }
        return s to ms + (SystemClock.uptimeMillis() - t0)
    }

    private fun diffSince(before: Snapshot?, after: Snapshot) = ScreenTracker.diff(before, after)

    // ---------------------------------------------------------------- dispatch

    private suspend fun dispatch(name: String, a: JSONObject, top: Boolean): Out = when (name) {
        "get_screen" -> getScreen(a)
        "screenshot" -> screenshot() // old name, still accepted inside run_steps
        "find" -> find(a)
        "tap" -> tap(a)
        "tap_text" -> tapText(a)
        "type_text" -> typeText(a)
        "swipe" -> swipe(a)
        "press_key" -> pressKey(a)
        "open_app" -> openApp(a)
        "open_link" -> openLink(a)
        "list_apps" -> listApps(a)
        "scroll_until" -> scrollUntil(a)
        "wait_for" -> waitFor(a)
        "run_steps" -> if (top) runSteps(a) else throw ToolError("run_steps cannot be nested")
        "ask_user" -> askUser(a)
        "file" -> file(a)
        else -> throw ToolError("Unknown tool $name")
    }

    // ---------------------------------------------------------------- see

    private suspend fun file(a: JSONObject): Out {
        val r = when (val act = a.optString("action")) {
            "send" -> { Agent.touch("receiving a file"); Files.send(app, a) }
            "get" -> Files.get(app, a)
            "list" -> Files.list(app, a)
            else -> throw ToolError("action must be send, get or list (got \"$act\")")
        }
        return Out(r.text, image = r.image)
    }

    private suspend fun getScreen(a: JSONObject): Out {
        if (a.optBoolean("image")) return screenshot()
        Agent.touch("reading the screen")
        svc().overlay.looking()
        val s = snap()
        val sb = StringBuilder(s.format(a.optBoolean("coords")))
        if (a.optBoolean("ocr")) sb.append('\n').append(ocrSection(s))
        return Out(sb.toString())
    }

    private suspend fun ocrSection(s: Snapshot): String {
        val bmp = svc().screenshotBitmap() ?: return "ocr: unavailable (needs Android 11+)"
        val lines = Ocr.read(bmp)
        val known = s.elements.map { it.label.lowercase() }
        var next = (s.elements.maxOfOrNull { it.id } ?: 0) + 1
        val map = LinkedHashMap<Int, Ocr.Line>()
        for (l in lines) {
            val t = l.text.lowercase()
            if (known.any { it.contains(t) }) continue // already in the tree
            map[next++] = l
        }
        ocrTargets = map
        if (map.isEmpty()) return "ocr: nothing beyond the elements above"
        return "ocr (text in images, tap by id):\n" + map.entries.joinToString("\n") { (id, l) -> "[$id] ocr \"${l.text.take(80)}\"" }
    }

    private suspend fun screenshot(): Out {
        Agent.touch("taking a screenshot")
        val bmp = svc().screenshotBitmap() ?: throw ToolError("Screenshot unavailable (needs Android 11+).")
        val img = Img.jpegBase64(bmp)
        return Out("screenshot ${img.second} (screen ${bmp.width}x${bmp.height}; multiply coords by ${"%.2f".format(bmp.width / img.second.substringBefore('x').toFloat())} for tap x,y)", image = img)
    }

    private fun find(a: JSONObject): Out {
        val q = a.optString("query").lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (q.isEmpty()) throw ToolError("query is empty")
        val role = a.optString("role").takeIf { it.isNotBlank() }
        val s = snap()
        val scored = s.elements
            .filter { role == null || it.role == role }
            .map { e ->
                val hay = listOfNotNull(e.label, e.value, e.resId, e.hint).joinToString(" ").lowercase()
                e to q.count { hay.contains(it) }
            }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<Element, Int>> { it.second }.thenByDescending { it.first.actionable })
            .take(8)
        if (scored.isEmpty()) {
            return Out("no match for \"${a.optString("query")}\" on ${s.info.app}. Try scroll_until, get_screen ocr=true, or another word.", true)
        }
        return Out(scored.joinToString("\n") { it.first.line() })
    }

    // ---------------------------------------------------------------- act

    private data class Target(val x: Int, val y: Int, val box: Box, val label: String, val node: AccessibilityNodeInfo?)

    private fun target(id: Int): Target {
        ocrTargets[id]?.let { return Target(it.box.cx, it.box.cy, it.box, it.text, null) }
        val last = tracker.last ?: snap()
        val e = last[id] ?: throw ToolError("No element [$id] on the current screen. Call get_screen.")
        val ref = e.node.ref as? AccessibilityNodeInfo
        if (ref != null && ref.refresh() && ref.isVisibleToUser) {
            val r = Rect().also { ref.getBoundsInScreen(it) }
            val b = Box(r.left, r.top, r.right, r.bottom).clip(svc().screenBox())
            if (!b.isEmpty) return Target(b.cx, b.cy, b, e.label, ref)
        }
        // Node went stale (screen moved): look it up again by its stable key.
        val fresh = snap()
        val again = fresh.elements.firstOrNull { it.key == e.key }
            ?: throw ToolError("Element [$id] \"${e.label}\" is no longer on screen.\n" + ScreenTracker.diff(last, fresh))
        return Target(again.box.cx, again.box.cy, again.box, again.label, again.node.ref as? AccessibilityNodeInfo)
    }

    private suspend fun tapTarget(t: Target, holdMs: Long, verb: String): Out {
        val before = tracker.last
        val s = svc()
        Agent.touch("$verb \"${t.label.take(30)}\"")
        s.overlay.pointAt(t.x, t.y, t.box, t.label)
        markAction()
        val ok = s.overlay.passThrough(t.x to t.y) {
            s.overlay.tapFx(t.x, t.y, holdMs)
            s.tapAt(t.x, t.y, holdMs)
        }
        val act = if (holdMs > 0) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        if (!ok) {
            if (t.node?.performAction(act) != true) throw ToolError("Tap was rejected by the system at ${t.x},${t.y}.")
        }
        val (after, ms) = settledSnap()
        return Out("✓ $verb \"${t.label.take(40)}\" · ${ms}ms\n" + diffSince(before, after))
    }

    private suspend fun tap(a: JSONObject): Out {
        val hold = a.optLong("hold_ms", 0)
        val verb = if (hold > 0) "long-pressed" else "tapped"
        if (a.has("id")) return tapTarget(target(a.getInt("id")), hold, verb)
        if (a.has("x") && a.has("y")) {
            val x = a.getInt("x"); val y = a.getInt("y")
            return tapTarget(Target(x, y, Box(x - 30, y - 30, x + 30, y + 30), "$x,$y", null), hold, verb)
        }
        throw ToolError("tap needs id, or x and y")
    }

    private suspend fun tapText(a: JSONObject): Out {
        val q = a.optString("text").trim()
        if (q.isEmpty()) throw ToolError("text is empty")
        val exact = a.optBoolean("exact")
        val idx = a.optInt("index", 0)
        val s = snap()
        fun match(label: String): Boolean = if (exact) {
            label.equals(q, true) || label.split(" · ").any { it.equals(q, true) }
        } else label.contains(q, true)
        fun whole(l: String) = l.equals(q, true) || l.split(" · ").any { it.equals(q, true) }
        // Exact label first ("Wallpapers" must not pick "Live Wallpapers"), then tappable ones.
        val hits = s.elements.filter { match(it.label) || (it.value?.let(::match) ?: false) }
            .sortedWith(compareByDescending<Element> { whole(it.label) }.thenByDescending { it.actionable })
        if (hits.isNotEmpty()) {
            val e = hits.getOrNull(idx) ?: throw ToolError("Only ${hits.size} matches for \"$q\".")
            return tapTarget(target(e.id), 0, "tapped")
        }
        // Not in the accessibility tree: try text inside images.
        svc().screenshotBitmap()?.let { bmp ->
            val ocrHits = Ocr.read(bmp).filter { if (exact) it.text.equals(q, true) else it.text.contains(q, true) }
            ocrHits.getOrNull(idx)?.let { l -> return tapTarget(Target(l.box.cx, l.box.cy, l.box, l.text, null), 0, "tapped (ocr)") }
        }
        throw ToolError("No \"$q\" on screen (${s.info.app}). Try scroll_until or find.")
    }

    private suspend fun typeText(a: JSONObject): Out {
        val text = a.optString("text")
        val s = svc()
        val before = tracker.last
        var node: AccessibilityNodeInfo? = null
        var box: Box? = null
        var label = "field"
        if (a.has("id")) {
            val t = target(a.getInt("id"))
            node = t.node?.let { editableIn(it) }
            box = t.box; label = t.label
            if (node == null) {
                // Tap it first: many fields only become editable once focused.
                s.overlay.pointAt(t.x, t.y, t.box, t.label)
                s.overlay.passThrough(t.x to t.y) { s.overlay.tapFx(t.x, t.y, 0); s.tapAt(t.x, t.y) }
                s.settle(250, 1500)
                node = s.focusedInput()
            }
        } else {
            node = s.focusedInput() ?: (tracker.last ?: snap()).elements.filter { it.role == "input" }
                .singleOrNull()?.node?.ref as? AccessibilityNodeInfo
        }
        if (node == null) throw ToolError("No text field found. Give the field's id, or tap it first.")
        if (box == null) {
            val r = Rect().also { node.getBoundsInScreen(it) }
            box = Box(r.left, r.top, r.right, r.bottom)
        }
        Agent.touch("typing \"${text.take(24)}\"")
        s.overlay.pointAt(box.cx, box.cy, box, label)
        s.overlay.typeFx(text, box)
        markAction()
        val full = if (a.optBoolean("append")) (node.text?.toString() ?: "") + text else text
        if (!s.setText(node, full)) throw ToolError("This field refused text input.")
        var note = ""
        if (a.optBoolean("submit")) {
            s.settle(150, 800)
            if (!s.imeEnter(node)) note = " (no Enter action on this field: tap the send/search button)"
        }
        val (after, ms) = settledSnap()
        return Out("✓ typed into \"${label.take(30)}\"$note · ${ms}ms\n" + diffSince(before, after))
    }

    private fun editableIn(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (n.isEditable) return n
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            editableIn(c)?.let { return it }
        }
        return null
    }

    private suspend fun swipe(a: JSONObject): Out {
        val s = svc()
        val before = tracker.last
        val dur = a.optLong("duration_ms", 380).coerceIn(80, 3000)
        val (x1, y1, x2, y2) = if (a.has("x1")) {
            listOf(a.getInt("x1"), a.getInt("y1"), a.getInt("x2"), a.getInt("y2"))
        } else {
            val dir = a.optString("direction", "down")
            val region = if (a.has("id")) target(a.getInt("id")).box else s.screenBox().let {
                Box(it.l, it.t + it.h / 8, it.r, it.b - it.h / 8)
            }
            swipeLine(region, dir, a.optDouble("amount", 0.6).toFloat().coerceIn(0.1f, 1f))
        }
        Agent.touch("scrolling ${a.optString("direction", "")}".trim())
        s.overlay.pointAt(x1, y1)
        markAction()
        val ok = s.overlay.passThrough(x1 to y1, x2 to y2, (x1 + x2) / 2 to (y1 + y2) / 2) {
            s.overlay.swipeFx(x1, y1, x2, y2, dur)
            s.swipeLine(x1, y1, x2, y2, dur)
        }
        if (!ok) throw ToolError("Swipe was rejected by the system.")
        val (after, ms) = settledSnap()
        val d = diffSince(before, after)
        return Out("✓ swiped · ${ms}ms\n" + if (d == "no visible change") "no visible change (end of list?)" else d)
    }

    /** Finger path for "show me more content in [dir]". */
    private fun swipeLine(r: Box, dir: String, amount: Float): List<Int> {
        val dx = (r.w * amount / 2).toInt()
        val dy = (r.h * amount / 2).toInt()
        return when (dir) {
            "down" -> listOf(r.cx, r.cy + dy, r.cx, r.cy - dy)
            "up" -> listOf(r.cx, r.cy - dy, r.cx, r.cy + dy)
            "right" -> listOf(r.cx + dx, r.cy, r.cx - dx, r.cy)
            "left" -> listOf(r.cx - dx, r.cy, r.cx + dx, r.cy)
            else -> throw ToolError("direction must be up, down, left or right")
        }
    }

    private suspend fun pressKey(a: JSONObject): Out {
        val s = svc()
        val before = tracker.last
        val key = a.optString("key")
        Agent.touch("pressing $key")
        markAction()
        val ok = when (key) {
            "back" -> s.global(GLOBAL_ACTION_BACK)
            "home" -> s.global(GLOBAL_ACTION_HOME)
            "recents" -> s.global(GLOBAL_ACTION_RECENTS)
            "notifications" -> s.global(GLOBAL_ACTION_NOTIFICATIONS)
            "quick_settings" -> s.global(GLOBAL_ACTION_QUICK_SETTINGS)
            "lock" -> s.global(GLOBAL_ACTION_LOCK_SCREEN)
            "enter" -> s.imeEnter(null)
            else -> throw ToolError("Unknown key \"$key\"")
        }
        if (!ok) throw ToolError("Key \"$key\" was not accepted here.")
        val (after, ms) = settledSnap(300, 4000)
        return Out("✓ pressed $key · ${ms}ms\n" + diffSince(before, after))
    }

    private suspend fun openApp(a: JSONObject): Out {
        val name = a.optString("name")
        val found = Apps.resolve(app, name) ?: run {
            val sug = Apps.suggestions(app, name)
            throw ToolError("No app matches \"$name\"." + if (sug.isNotEmpty()) " Close: " + sug.joinToString { "${it.label} = ${it.pkg}" } else " Use list_apps.")
        }
        Agent.touch("opening ${found.label}")
        val intent = app.packageManager.getLaunchIntentForPackage(found.pkg)
            ?: throw ToolError("${found.label} has no launcher screen.")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        markAction()
        app.startActivity(intent)
        val (after, ms) = settleOnPackage(found.pkg)
        return Out("✓ opened ${found.label} · ${ms}ms\n" + after.format())
    }

    private suspend fun openLink(a: JSONObject): Out {
        val url = a.optString("url").trim()
        if (url.isEmpty()) throw ToolError("url is empty")
        Agent.touch("opening ${url.take(30)}")
        val intent = if (url.startsWith("intent:")) Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
        else Intent(Intent.ACTION_VIEW, Uri.parse(url))
        a.optString("package").takeIf { it.isNotBlank() }?.let { intent.setPackage(it) }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        markAction()
        try { app.startActivity(intent) } catch (e: Exception) { throw ToolError("Nothing can open $url (${e.javaClass.simpleName}).") }
        val (after, ms) = settledSnap(400, 6000)
        return Out("✓ opened link · ${ms}ms\n" + after.format())
    }

    private suspend fun settleOnPackage(pkg: String): Pair<Snapshot, Long> {
        val t0 = SystemClock.uptimeMillis()
        var s: Snapshot
        do {
            svc().settle(400, 6000, since = actedAt, firstEventMs = 3000)
            s = snap()
        } while (s.info.pkg != pkg && SystemClock.uptimeMillis() - t0 < 8000)
        return s to (SystemClock.uptimeMillis() - t0)
    }

    private fun listApps(a: JSONObject): Out {
        val q = a.optString("query").lowercase()
        val apps = Apps.list(app).filter { q.isEmpty() || it.label.lowercase().contains(q) || it.pkg.contains(q) }
        if (apps.isEmpty()) return Out("no apps match \"$q\"", true)
        return Out(apps.joinToString("\n") { "${it.label} = ${it.pkg}" })
    }

    private suspend fun scrollUntil(a: JSONObject): Out {
        val q = a.optString("text").trim()
        val dir = a.optString("direction", "down")
        val before = tracker.last
        repeat(11) { i ->
            val s = snap()
            s.elements.firstOrNull { it.label.contains(q, true) }?.let {
                return Out("✓ found after $i swipe(s): ${it.line()}" + if (i > 0) "\n" + diffSince(before, s).let { d -> if (d.length > 1500) "" else d } else "")
            }
            if (i == 10) return@repeat
            val sw = JSONObject().put("direction", dir)
            if (a.has("id")) sw.put("id", a.getInt("id"))
            val r = swipe(sw)
            if (r.text.contains("no visible change")) {
                throw ToolError("Reached the end without finding \"$q\" (${s.info.app}).")
            }
        }
        throw ToolError("\"$q\" not found after 10 swipes.")
    }

    private suspend fun waitFor(a: JSONObject): Out {
        val q = a.optString("text").trim()
        val gone = a.optBoolean("gone")
        val timeout = a.optLong("timeout_ms", 10_000).coerceIn(500, 120_000)
        val before = tracker.last
        Agent.touch(if (gone) "waiting for \"$q\" to go" else "waiting for \"$q\"")
        val t0 = SystemClock.uptimeMillis()
        while (true) {
            val s = snap()
            // Inputs are skipped: the text the AI just typed must not satisfy its own wait.
            val present = s.elements.any { it.role != "input" && (it.label.contains(q, true) || (it.value?.contains(q, true) ?: false)) }
            if (present != gone) {
                return Out("✓ \"$q\" ${if (gone) "gone" else "visible"} after ${SystemClock.uptimeMillis() - t0}ms\n" + diffSince(before, s))
            }
            if (SystemClock.uptimeMillis() - t0 > timeout) {
                throw ToolError("Timed out after ${timeout}ms waiting for \"$q\"${if (gone) " to disappear" else ""}.\n" + diffSince(before, s))
            }
            svc().settle(250, 1000)
        }
    }

    private suspend fun runSteps(a: JSONObject): Out {
        val steps = a.optJSONArray("steps") ?: throw ToolError("steps must be an array")
        val n = steps.length()
        if (n == 0) throw ToolError("steps is empty")
        val before = tracker.last
        val report = StringBuilder()
        try {
            for (i in 0 until n) {
                val st = steps.optJSONObject(i) ?: throw ToolError("step ${i + 1} is not an object")
                val tool = st.optString("tool")
                val args = st.optJSONObject("args") ?: JSONObject()
                Agent.step.value = (i + 1) to n
                gate(tool)
                val r = dispatch(tool, args, top = false)
                if (r.isError) {
                    return Out("✗ step ${i + 1}/$n $tool failed: ${r.text}\n" + report + "now:\n" + (tracker.last?.format() ?: ""), true)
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
                        return Out("✗ step ${i + 1}/$n $tool ok but expected \"$expect\" is not on screen.\n" + report + "now:\n" + (tracker.last?.format() ?: ""), true)
                    }
                }
                report.append("✓ ${i + 1}. ").append(r.text.lineSequence().first().removePrefix("✓ ")).append('\n')
            }
        } finally {
            Agent.step.value = 0 to 0
        }
        val after = tracker.last ?: snap()
        return Out("✓ $n/$n steps\n$report" + diffSince(before, after))
    }

    private suspend fun askUser(a: JSONObject): Out {
        val msg = a.optString("message").ifBlank { "Please help with this step." }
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
