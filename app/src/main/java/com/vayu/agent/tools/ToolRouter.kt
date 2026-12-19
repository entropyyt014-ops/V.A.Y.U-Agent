package com.vayu.agent.tools

import android.accessibilityservice.AccessibilityService
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.vayu.agent.a11y.VayuAccessibilityService
import com.vayu.agent.core.Agent
import com.vayu.agent.core.Control
import com.vayu.agent.core.Tasks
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
 *
 * This file is the hub (gating, screen snapshots, targets, taps). The buttons live in
 * See / Touch / Type / Nav / AppTools / DeviceTools / Comm / Flow / Files.
 */
object ToolRouter {
    internal lateinit var app: Context
        private set
    private val mutex = Mutex()
    internal val work = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var current: Deferred<Out>? = null
    internal val tracker = ScreenTracker()
    /** OCR lines from the last read, tappable by id. */
    internal var ocrTargets: Map<Int, Ocr.Line> = emptyMap()

    /** Must match relay/shared/tools.json (checked by a unit test). */
    val NAMES = listOf(
        "get_screen", "screenshot", "find",
        "tap", "long_press", "swipe", "drag", "pinch", "scroll_until", "set_value",
        "type_text", "edit",
        "press_key", "wait_for", "open_app", "open_link",
        "apps", "device", "notifications", "call", "message", "file",
        "run_steps", "routine", "ask_user",
    )

    class Out(val text: String, val isError: Boolean = false, val image: Pair<String, String>? = null)

    fun init(ctx: Context) {
        app = ctx.applicationContext
        Agent.stopHook = { current?.cancel() }
        Flow.load(app)
    }

    suspend fun call(name: String, args: JSONObject): JSONObject {
        val t0 = SystemClock.uptimeMillis()
        val wall0 = System.currentTimeMillis()
        // Screen events flow from every app only while the AI works (see VayuAccessibilityService.busy).
        val svc = VayuAccessibilityService.instance
        svc?.busy(true)
        val step = Tasks.callStarted()
        val out = try {
            mutex.withLock {
                val job = work.async { guarded(name, args, top = true) }
                current = job
                try { job.await() } catch (_: CancellationException) { interrupted() } finally { current = null }
            }
        } catch (e: Throwable) {
            // Cancelled while queued (the relay dropped): still end the step, or the task never ends.
            Tasks.callEnded(step, ok = false, label = stepLabel(null, name, args), replyChars = 0, app = null)
            throw e
        } finally {
            svc?.busy(false)
        }
        val ms = SystemClock.uptimeMillis() - t0
        Agent.record(name, !out.isError, ms, out.text.lineSequence().firstOrNull()?.take(80) ?: "")
        // The step's name in the task timeline: what the tool said it was doing, else a plain name.
        val said = Agent.status.value.takeIf { Agent.lastActivity.value >= wall0 && it != "done" && !it.startsWith("⚠") }
        Tasks.callEnded(step, !out.isError, stepLabel(said, name, args), out.text.length, tracker.last?.info?.app)
        if (Agent.control.value == Control.ACTIVE) Agent.touch(if (out.isError) "⚠ ${out.text.take(40)}" else "done")
        com.vayu.agent.live.LiveStream.kick() // live mode: the AI gets the screen right after this action
        return toJson(out)
    }

    /** "tapped \"Send\"" -> "Tapped “Send”"; tools that say nothing get a name from their arguments. */
    internal fun stepLabel(said: String?, name: String, a: JSONObject): String {
        val s = said ?: when (name) {
            "get_screen" -> "Read the screen"
            "screenshot" -> "Took a screenshot"
            "find" -> "Looked for \"${a.optString("text").take(30)}\""
            "device" -> "Device: ${a.optString("action").ifBlank { "status" }} ${a.optString("name")}".trim()
            "apps" -> "Apps: ${a.optString("action").ifBlank { "list" }}"
            "notifications" -> "Notifications: ${a.optString("action").ifBlank { "read" }}"
            "call" -> "Phone call"
            "message" -> "Message ${a.optString("to").take(24)}".trim()
            "file" -> "File: ${a.optString("action")}"
            "run_steps" -> "Ran ${a.optJSONArray("steps")?.length() ?: 0} steps"
            "routine" -> "Routine ${a.optString("name")}".trim()
            "ask_user" -> "Asked you"
            else -> name.replace('_', ' ')
        }
        val t = s.replace(Regex("\"([^\"]*)\""), "“$1”").trim()
        return t.replaceFirstChar { it.uppercase() }.take(60)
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
        gate(name, a)
        dispatch(name, a, top)
    } catch (e: ToolError) {
        Out(e.message ?: "error", true)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Out("Internal error in $name: ${e.javaClass.simpleName}: ${e.message}", true)
    }

    /** One step inside run_steps / a routine: errors become a failed [Out] instead of aborting. */
    internal suspend fun step(name: String, a: JSONObject): Out = try {
        gate(name, a)
        dispatch(name, a, top = false)
    } catch (e: ToolError) {
        Out(e.message ?: "error", true)
    }

    /** Reading never changes the phone, so it is allowed while the user holds control. */
    private fun readOnly(name: String, a: JSONObject): Boolean {
        val act = a.optString("action")
        return when (name) {
            "get_screen", "screenshot", "find", "list_apps" -> !a.optBoolean("scroll_all")
            "apps" -> act in setOf("", "list", "current", "recent", "info")
            "device" -> act == "" || act == "status"
            "notifications" -> act == "" || act == "list"
            "file" -> act == "list" || act == "get"
            "routine" -> act == "list" || act == "show"
            else -> false
        }
    }

    internal suspend fun gate(name: String, a: JSONObject) {
        when (Agent.control.value) {
            Control.KILLED -> throw ToolError("VAYU kill switch is on. The user must re-arm it in the VAYU app.")
            Control.HANDOFF -> throw ToolError("Waiting for the user to finish (ask_user).")
            Control.STOPPED -> if (!readOnly(name, a)) throw ToolError("The user pressed STOP on the phone. Stop and wait for their instructions.")
            Control.PAUSED -> if (!readOnly(name, a)) {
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

    internal suspend fun dispatch(name: String, a: JSONObject, top: Boolean): Out = when (name) {
        "get_screen" -> See.getScreen(a)
        "screenshot" -> See.screenshot(a)
        "find" -> See.find(a)
        "tap" -> Touch.tap(a)
        "tap_text" -> Touch.tap(a) // old name: same arguments (text, exact, index)
        "long_press" -> Touch.longPress(a)
        "swipe" -> Touch.swipe(a)
        "drag" -> Touch.drag(a)
        "pinch" -> Touch.pinch(a)
        "scroll_until" -> Touch.scrollUntil(a)
        "set_value" -> Touch.setValue(a)
        "type_text" -> Type.typeText(a)
        "edit" -> Type.edit(a)
        "press_key" -> Nav.pressKey(a)
        "wait_for" -> Nav.waitFor(a)
        "open_app" -> Nav.openApp(a)
        "open_link" -> Nav.openLink(a)
        "apps" -> AppTools.run(a)
        "list_apps" -> AppTools.run(JSONObject(a.toString()).put("action", "list"))
        "device" -> DeviceTools.run(a)
        "notifications" -> Comm.notifications(a)
        "call" -> Comm.call(a)
        "message" -> Comm.message(a)
        "file" -> file(a)
        "run_steps" -> if (top) Flow.runSteps(a) else throw ToolError("run_steps cannot be nested")
        "routine" -> Flow.routine(a, top)
        "ask_user" -> Flow.askUser(a)
        else -> throw ToolError("Unknown tool $name. Tools: ${NAMES.joinToString()}")
    }

    private suspend fun file(a: JSONObject): Out {
        val r = when (val act = a.optString("action")) {
            "send" -> { Agent.touch("receiving a file"); Files.send(app, a) }
            "get" -> Files.get(app, a)
            "list" -> Files.list(app, a)
            "open", "share" -> return Files.openOrShare(app, a, act)
            "delete" -> Files.delete(app, a)
            else -> throw ToolError("action must be send, get, list, open, share or delete (got \"$act\")")
        }
        return Out(r.text, image = r.image)
    }

    // ---------------------------------------------------------------- screen

    internal fun svc(): VayuAccessibilityService = VayuAccessibilityService.instance
        ?: throw ToolError("VAYU's accessibility service is off. Ask the user to turn it on: Settings > Accessibility > Installed apps > VAYU.")

    internal fun snap(): Snapshot {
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
    @Volatile internal var actedAt = 0L
        private set

    /** Every AI touch, key or setting change goes through here; it may also move a volume. */
    internal fun markAction() { actedAt = SystemClock.uptimeMillis(); Agent.quietAudio() }

    internal suspend fun settledSnap(quiet: Long = 300, max: Long = 3000): Pair<Snapshot, Long> {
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
        // A spinner just appeared (search results, a page loading): give it up to 3 s to finish.
        if (s.elements.any { it.role == "progress" && it.label == "loading" } &&
            before?.elements?.none { it.role == "progress" && it.label == "loading" } != false
        ) {
            val t1 = SystemClock.uptimeMillis()
            while (SystemClock.uptimeMillis() - t1 < 3000 && s.elements.any { it.role == "progress" && it.label == "loading" }) {
                svc().settle(250, 800, minMs = 0, since = 0)
                s = snap()
            }
            ms += SystemClock.uptimeMillis() - t1
        }
        // No window at all yet (app still drawing): poll briefly instead of reporting an empty screen.
        val t0 = SystemClock.uptimeMillis()
        while (s.elements.isEmpty() && SystemClock.uptimeMillis() - t0 < 4000) {
            delay(250)
            s = snap()
        }
        return s to ms + (SystemClock.uptimeMillis() - t0)
    }

    internal fun diffSince(before: Snapshot?, after: Snapshot) = ScreenTracker.diff(before, after)

    /**
     * Waits until [pkg] is in front (a cheap check, no tree read; slow phones can take seconds to
     * cold-start an app), lets its content settle, then reads the screen once.
     */
    internal suspend fun settleOnPackage(pkg: String, maxMs: Long = 15000): Pair<Snapshot, Long> {
        val t0 = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - t0 < maxMs && svc().topPackage() != pkg) delay(120)
        svc().settle(400, 4000, minMs = 50, since = actedAt, firstEventMs = 300)
        return snap() to (SystemClock.uptimeMillis() - t0)
    }

    /**
     * Starts [intent] and waits until the app that handles it is in front (slow phones take seconds
     * to cold-start an app), then reads the screen. Trampolines (telecom → dialer) and choosers
     * count as soon as some other app holds the front.
     */
    internal suspend fun startAndSettle(intent: Intent, what: String, maxMs: Long = 15000): Pair<Snapshot, Long> {
        val target = try { intent.resolveActivity(app.packageManager)?.packageName } catch (_: Exception) { null }
            ?.takeIf { it != "android" }
        val from = svc().topPackage()
        start(intent, what)
        val t0 = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - t0 < maxMs) {
            val top = svc().topPackage()
            val elapsed = SystemClock.uptimeMillis() - t0
            // Same app as before (a settings page inside Settings): wait for its new window, but not
            // forever: an intent can also just bring the app forward without anything new.
            if (top != null && top == target && (top != from || svc().lastWindowAt >= actedAt || elapsed > 4000)) break
            if (top != null && top != from && top != VayuAccessibilityService.SYSTEM_UI && elapsed > (if (target == null) 300 else 2500)) break
            delay(120)
        }
        svc().settle(400, 4000, minMs = 50, since = actedAt, firstEventMs = 600)
        return snap() to (SystemClock.uptimeMillis() - t0)
    }

    /** Collapses the notification shade / quick settings if they are open. True if they were. */
    internal suspend fun closeShade(): Boolean {
        if (svc().topPackage() != VayuAccessibilityService.SYSTEM_UI || svc().isKeyguardShowing()) return false
        markAction()
        if (Build.VERSION.SDK_INT >= 31) svc().global(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        else @Suppress("DEPRECATION") app.sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS))
        val t0 = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - t0 < 1500 && svc().topPackage() == VayuAccessibilityService.SYSTEM_UI) delay(80)
        if (svc().topPackage() == VayuAccessibilityService.SYSTEM_UI) {
            svc().global(AccessibilityService.GLOBAL_ACTION_BACK)
            delay(400)
        }
        return true
    }

    /** Starts an activity (VAYU's accessibility service may start them from the background). */
    internal suspend fun start(intent: Intent, what: String) {
        // An app opened under the pulled-down shade would stay hidden behind it.
        closeShade()
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        markAction()
        try {
            app.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            throw ToolError("No app on this phone can $what.")
        } catch (e: SecurityException) {
            throw ToolError("Android refused to $what: ${e.message?.take(80)}")
        }
    }

    // ---------------------------------------------------------------- targets

    internal data class Target(
        val x: Int, val y: Int, val box: Box, val label: String,
        val node: AccessibilityNodeInfo?, val el: Element? = null,
    )

    internal fun point(x: Int, y: Int) = Target(x, y, Box(x - 30, y - 30, x + 30, y + 30), "$x,$y", null)

    internal fun target(id: Int): Target {
        ocrTargets[id]?.let { return Target(it.box.cx, it.box.cy, it.box, it.text, null) }
        val last = tracker.last ?: snap()
        val e = last[id] ?: throw ToolError("No element [$id] on the current screen. Call get_screen.")
        val ref = e.node.ref as? AccessibilityNodeInfo
        if (ref != null && ref.refresh() && ref.isVisibleToUser) {
            val r = Rect().also { ref.getBoundsInScreen(it) }
            val b = Box(r.left, r.top, r.right, r.bottom).clip(svc().screenBox())
            if (!b.isEmpty) return Target(b.cx, b.cy, b, e.label, ref, e)
        }
        // Node went stale (screen moved): look it up again by its stable key.
        val fresh = snap()
        val again = fresh.elements.firstOrNull { it.key == e.key }
            ?: throw ToolError("Element [$id] \"${e.label.take(60)}\" is no longer on screen.\n" + ScreenTracker.diff(last, fresh))
        return Target(again.box.cx, again.box.cy, again.box, again.label, again.node.ref as? AccessibilityNodeInfo, again)
    }

    /**
     * Finds visible text: exact label first ("Wallpapers" must not pick "Live Wallpapers"),
     * then tappable ones; falls back to OCR (text drawn in pixels) when [ocr].
     */
    internal suspend fun findText(q: String, exact: Boolean = false, index: Int = 0, ocr: Boolean = true): Target? {
        val s = snap()
        fun whole(l: String) = l.equals(q, true) || l.split(" · ").any { it.equals(q, true) }
        fun match(l: String) = if (exact) whole(l) else l.contains(q, true)
        val hits = s.elements.filter { it.role !in CONTAINERS && (match(it.label) || (it.value?.let(::match) ?: false)) }
            .sortedWith(compareByDescending<Element> { whole(it.label) }.thenByDescending { it.actionable })
        if (hits.isNotEmpty()) {
            val e = hits.getOrNull(index) ?: throw ToolError("Only ${hits.size} matches for \"$q\".")
            return target(e.id)
        }
        if (!ocr) return null
        val bmp = svc().screenshotBitmap(reuseMs = 2000) ?: return null
        val lines = try { Ocr.read(bmp) } catch (_: ToolError) { return null }
        val l = lines.filter { if (exact) it.text.equals(q, true) else it.text.contains(q, true) }.getOrNull(index) ?: return null
        return Target(l.box.cx, l.box.cy, l.box, l.text, null)
    }

    /**
     * Waits until one of [labels] is on screen (one cheap text query per poll, no tree walk), then
     * lets the screen settle. Slow phones show a page's frame first and fill its list seconds later.
     */
    internal suspend fun waitForAny(labels: List<String>, maxMs: Long = 8000): Boolean {
        val t0 = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - t0 < maxMs) {
            val root = svc().topRoot()
            val hit = root != null && labels.any { l ->
                try { root.findAccessibilityNodeInfosByText(l).isNotEmpty() } catch (_: Exception) { false }
            }
            if (hit) { svc().settle(250, 1500, minMs = 0, firstEventMs = 0); return true }
            delay(150)
        }
        return false
    }

    /** The first visible element whose label is exactly one of [labels] (dialog buttons and such). */
    internal fun findAny(labels: List<String>, actionableOnly: Boolean = true): Target? {
        val s = snap()
        for (l in labels) {
            val e = s.elements.firstOrNull { e ->
                (!actionableOnly || e.actionable) && e.role !in CONTAINERS &&
                    (e.label.equals(l, true) || e.label.split(" · ").firstOrNull()?.equals(l, true) == true)
            } ?: continue
            return target(e.id)
        }
        return null
    }

    internal val CONTAINERS = setOf("list", "scroll", "web", "pager", "hscroll")

    /** id | text (+exact, index) | x,y. */
    internal suspend fun targetOf(a: JSONObject, idKey: String = "id", textKey: String = "text", xKey: String = "x", yKey: String = "y"): Target {
        if (a.has(idKey)) return target(intArg(a, idKey))
        val text = a.optString(textKey).trim()
        if (text.isNotEmpty()) {
            val exact = a.optBoolean("exact")
            val index = a.optInt("index", 0)
            findText(text, exact, index)?.let { return it }
            // Slow phones draw a page first and fill in its fields a moment later: give the text 3 s to show up.
            if (waitForAny(listOf(text), 3000)) findText(text, exact, index)?.let { return it }
            throw ToolError("No \"$text\" on screen (${tracker.last?.info?.app}). Try scroll_until, find, or get_screen.")
        }
        if (a.has(xKey) && a.has(yKey)) return point(a.getInt(xKey), a.getInt(yKey))
        throw ToolError("Give $idKey, $textKey, or $xKey and $yKey.")
    }

    /** Accepts 12, "12" or "[12]". */
    internal fun intArg(a: JSONObject, key: String): Int =
        a.opt(key)?.toString()?.trim()?.trim('[', ']')?.removePrefix("n")?.toIntOrNull()
            ?: throw ToolError("$key must be a number")

    internal suspend fun tapTarget(t: Target, holdMs: Long, double: Boolean = false, verb: String = "tapped"): Out {
        val before = tracker.last
        val s = svc()
        Agent.touch("$verb \"${t.label.take(30)}\"")
        s.overlay.pointAt(t.x, t.y, t.box, t.label)
        markAction()
        val ok = s.overlay.passThrough(t.x to t.y) {
            s.overlay.tapFx(t.x, t.y, holdMs)
            if (double) s.doubleTapAt(t.x, t.y) else s.tapAt(t.x, t.y, holdMs)
        }
        if (!ok) {
            val act = if (holdMs > 0) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
            if (t.node?.performAction(act) != true) throw ToolError("Tap was rejected by the system at ${t.x},${t.y}.")
        }
        val (after, ms) = settledSnap()
        return Out("✓ $verb \"${t.label.take(40)}\" · ${ms}ms\n" + diffSince(before, after))
    }

    internal fun editableIn(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (n.isEditable) return n
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            editableIn(c)?.let { return it }
        }
        return null
    }

    internal fun onOff(b: Boolean) = if (b) "on" else "off"

    internal fun parseOnOff(v: String): Boolean? = when (v.trim().lowercase()) {
        "on", "true", "1", "yes", "enable", "enabled", "checked", "check" -> true
        "off", "false", "0", "no", "disable", "disabled", "unchecked", "uncheck" -> false
        else -> null
    }
}
