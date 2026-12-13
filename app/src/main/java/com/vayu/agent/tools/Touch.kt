package com.vayu.agent.tools

import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.vayu.agent.core.Agent
import com.vayu.agent.screen.Box
import com.vayu.agent.screen.Element
import com.vayu.agent.tools.ToolRouter.Out
import com.vayu.agent.tools.ToolRouter.Target
import com.vayu.agent.tools.ToolRouter.diffSince
import com.vayu.agent.tools.ToolRouter.findText
import com.vayu.agent.tools.ToolRouter.intArg
import com.vayu.agent.tools.ToolRouter.markAction
import com.vayu.agent.tools.ToolRouter.onOff
import com.vayu.agent.tools.ToolRouter.parseOnOff
import com.vayu.agent.tools.ToolRouter.point
import com.vayu.agent.tools.ToolRouter.settledSnap
import com.vayu.agent.tools.ToolRouter.snap
import com.vayu.agent.tools.ToolRouter.svc
import com.vayu.agent.tools.ToolRouter.tapTarget
import com.vayu.agent.tools.ToolRouter.target
import com.vayu.agent.tools.ToolRouter.targetOf
import com.vayu.agent.tools.ToolRouter.tracker
import org.json.JSONObject
import kotlin.math.roundToInt

/** Fingers: tap, hold, swipe, drag, pinch, and "set this control to that value". */
internal object Touch {

    suspend fun tap(a: JSONObject): Out {
        val t = targetOf(a)
        val hold = a.optLong("hold_ms", 0).coerceIn(0, 10_000)
        val double = a.optBoolean("double")
        val verb = when {
            double -> "double-tapped"
            hold > 0 -> "long-pressed"
            else -> "tapped"
        }
        return tapTarget(t, hold, double, verb)
    }

    suspend fun longPress(a: JSONObject): Out =
        tapTarget(targetOf(a), a.optLong("ms", 800).coerceIn(300, 10_000), false, "long-pressed")

    // ---------------------------------------------------------------- swipe

    suspend fun swipe(a: JSONObject): Out {
        if (!a.optBoolean("to_end")) return swipeOnce(a)
        val before = tracker.last
        val dir = a.optString("direction", "down")
        val one = JSONObject(a.toString()).put("fast", true).put("amount", 0.9).apply { remove("to_end") }
        var n = 0
        var moved = false
        while (n < 25) {
            val r = swipeOnce(one)
            n++
            if (r.text.contains("no visible change")) break
            moved = true
        }
        val after = tracker.last ?: snap()
        val where = when (dir) { "down" -> "bottom"; "up" -> "top"; "left" -> "left end"; else -> "right end" }
        return Out((if (moved) "✓ reached the $where after ${n - 1} swipe(s)" else "✓ already at the $where") + "\n" + diffSince(before, after))
    }

    suspend fun swipeOnce(a: JSONObject): Out {
        val s = svc()
        val before = tracker.last
        val fast = a.optBoolean("fast")
        val dur = a.optLong("duration_ms", if (fast) 140 else 380).coerceIn(50, 3000)
        val (x1, y1, x2, y2) = if (a.has("x1")) {
            listOf(a.getInt("x1"), a.getInt("y1"), a.getInt("x2"), a.getInt("y2"))
        } else {
            val dir = a.optString("direction", "down")
            val region = if (a.has("id")) target(intArg(a, "id")).box else s.screenBox().let {
                Box(it.l, it.t + it.h / 8, it.r, it.b - it.h / 8)
            }
            line(region, dir, a.optDouble("amount", if (fast) 0.8 else 0.6).toFloat().coerceIn(0.1f, 1f))
        }
        Agent.touch("swiping ${a.optString("direction", "")}".trim())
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
    private fun line(r: Box, dir: String, amount: Float): List<Int> {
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

    suspend fun scrollUntil(a: JSONObject): Out {
        val q = a.optString("text").trim()
        if (q.isEmpty()) throw ToolError("text is empty")
        val dir = a.optString("direction", "down")
        val max = a.optInt("max", 10).coerceIn(1, 30)
        val before = tracker.last
        for (i in 0..max) {
            val s = snap()
            s.elements.firstOrNull { it.label.contains(q, true) || (it.value?.contains(q, true) ?: false) }?.let {
                return Out("✓ found after $i swipe(s): ${it.line()}" +
                    if (i > 0) "\n" + diffSince(before, s).let { d -> if (d.length > 1500) "" else d } else "")
            }
            if (i == max) break
            val sw = JSONObject().put("direction", dir)
            if (a.has("id")) sw.put("id", intArg(a, "id"))
            val r = swipeOnce(sw)
            if (r.text.contains("no visible change")) {
                throw ToolError("Reached the end without finding \"$q\" (${s.info.app}).")
            }
        }
        throw ToolError("\"$q\" not found after $max swipes.")
    }

    // ---------------------------------------------------------------- drag & pinch

    suspend fun drag(a: JSONObject): Out {
        val from = when {
            a.has("from_id") -> target(intArg(a, "from_id"))
            a.has("from_text") -> findText(a.getString("from_text"), a.optBoolean("exact"))
                ?: throw ToolError("No \"${a.getString("from_text")}\" on screen.")
            a.has("x1") -> point(a.getInt("x1"), a.getInt("y1"))
            else -> throw ToolError("drag needs from_id, from_text or x1,y1")
        }
        val to = when {
            a.has("to_id") -> target(intArg(a, "to_id"))
            a.has("to_text") -> findText(a.getString("to_text"), a.optBoolean("exact"))
                ?: throw ToolError("No \"${a.getString("to_text")}\" on screen.")
            a.has("x2") -> point(a.getInt("x2"), a.getInt("y2"))
            else -> throw ToolError("drag needs to_id, to_text or x2,y2")
        }
        val hold = a.optLong("hold_ms", 600).coerceIn(40, 5000)
        val move = a.optLong("move_ms", 700).coerceIn(80, 10_000)
        val s = svc()
        val before = tracker.last
        Agent.touch("dragging \"${from.label.take(20)}\"")
        s.overlay.pointAt(from.x, from.y, from.box, from.label)
        markAction()
        val ok = s.overlay.passThrough(from.x to from.y, to.x to to.y, (from.x + to.x) / 2 to (from.y + to.y) / 2) {
            s.overlay.swipeFx(from.x, from.y, to.x, to.y, hold + move)
            s.drag(from.x, from.y, to.x, to.y, hold, move)
        }
        if (!ok) throw ToolError("Drag was rejected by the system.")
        val (after, ms) = settledSnap(400, 4000)
        return Out("✓ dragged \"${from.label.take(30)}\" to \"${to.label.take(30)}\" · ${ms}ms\n" + diffSince(before, after))
    }

    suspend fun pinch(a: JSONObject): Out {
        val s = svc()
        val sb = s.screenBox()
        val c = when {
            a.has("id") -> target(intArg(a, "id"))
            a.has("x") && a.has("y") -> point(a.getInt("x"), a.getInt("y"))
            else -> point(sb.cx, sb.cy)
        }
        val zoomIn = when (a.optString("direction", "in")) {
            "in", "zoom_in", "open", "spread" -> true
            "out", "zoom_out", "close" -> false
            else -> throw ToolError("direction must be in (zoom in) or out (zoom out)")
        }
        val span = a.optInt("span", (sb.w * 0.6).toInt()).coerceIn(150, maxOf(sb.w, sb.h))
        val before = tracker.last
        Agent.touch(if (zoomIn) "zooming in" else "zooming out")
        s.overlay.pointAt(c.x, c.y)
        markAction()
        val ok = s.overlay.passThrough(c.x to c.y) { s.pinch(c.x, c.y, zoomIn, span, a.optLong("duration_ms", 450)) }
        if (!ok) throw ToolError("Pinch was rejected by the system.")
        val (after, ms) = settledSnap()
        return Out("✓ pinched ${if (zoomIn) "in (zoom in)" else "out (zoom out)"} · ${ms}ms\n" + diffSince(before, after))
    }

    // ---------------------------------------------------------------- set_value

    private val TOGGLES = setOf("switch", "checkbox", "toggle", "radio")

    suspend fun setValue(a: JSONObject): Out {
        val value = a.opt("value")?.toString()?.trim() ?: throw ToolError("value is required")
        val found = targetOf(a)
        val label = found.el ?: throw ToolError("\"${found.label.take(40)}\" is only readable in the picture (OCR), not a control VAYU can set: tap or swipe it instead.")
        // "Media volume" is often a text above its slider or beside its switch: set that control.
        val el = controlFor(label) ?: label
        val t = if (el === label) found else target(el.id)
        return when {
            el.role in TOGGLES || el.value == "on" || el.value == "off" -> setToggle(t, el, value)
            el.role == "slider" -> setSlider(t, el, value)
            el.role == "input" -> Type.typeText(JSONObject().put("id", el.id).put("text", value))
            else -> choose(t, el, value)
        }
    }

    private fun controlFor(el: Element): Element? {
        if (el.actionable || el.value != null) return null
        val s = tracker.last ?: return null
        val h = (el.box.b - el.box.t).coerceAtLeast(1)
        return s.elements.filter { c ->
            c.id != el.id && (c.role == "slider" || c.role in TOGGLES || c.role == "input" || c.role == "dropdown")
        }.filter { c ->
            val sameRow = c.box.t < el.box.b && c.box.b > el.box.t && c.box.l >= el.box.l
            val below = c.box.t >= el.box.t && c.box.t - el.box.b < maxOf(200, h * 3) && c.box.r > el.box.l && c.box.l < el.box.r + 300
            sameRow || below
        }.minByOrNull { c -> kotlin.math.abs(c.box.t - el.box.t) + kotlin.math.abs(c.box.l - el.box.l) / 4 }
    }

    private suspend fun setToggle(t: Target, el: Element, value: String): Out {
        val want = parseOnOff(value) ?: throw ToolError("value must be on or off for a ${el.role}")
        if ((el.value == "on") == want) return Out("✓ \"${el.label.take(50)}\" already ${onOff(want)} (no tap)")
        val before = tracker.last
        tapTarget(t, 0, false, "switched")
        var now = findToggle(el)
        if (now == null) {
            // The tap opened the row's own page (Android's split switch: the row opens settings, only its
            // switch toggles). Come back and flip the switch itself.
            svc().global(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            markAction()
            settledSnap()
            val again = findToggle(el)
            val node = (again?.node?.ref as? AccessibilityNodeInfo)?.let { checkableIn(it) ?: it }
            if (again != null && (again.value == "on") != want && node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
                markAction()
                settledSnap()
            }
            now = findToggle(el)
        }
        if (now != null && (now.value == "on") != want && tracker.last?.info?.pkg == before?.info?.pkg) {
            // The row did not react to a tap in its middle: click the control itself.
            val node = (now.node.ref as? AccessibilityNodeInfo)?.let { checkableIn(it) ?: it }
            if (node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
                markAction()
                settledSnap()
                now = findToggle(el)
            }
        }
        val after = tracker.last ?: snap()
        val state = now?.value
        return if (state == null) {
            Out("? tapped \"${el.label.take(50)}\" but the switch is no longer on screen, so ${onOff(want)} is not confirmed\n" + diffSince(before, after))
        } else if ((state == "on") == want) {
            Out("✓ \"${el.label.take(50)}\" ${onOff(want)}\n" + diffSince(before, after))
        } else {
            Out("✗ tapped \"${el.label.take(50)}\" but it is still $state (a dialog or permission may be in the way)\n" + diffSince(before, after), true)
        }
    }

    /** The same toggle after a tap: its label may have changed ("Off" → "On"), its place did not. */
    private fun findToggle(el: Element): Element? {
        val s = tracker.last ?: return null
        return s.elements.firstOrNull { it.key == el.key }
            ?: s.elements.firstOrNull { (it.value == "on" || it.value == "off") && it.box.intersects(el.box) && it.role == el.role }
    }

    private fun checkableIn(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (n.isCheckable) return n
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            checkableIn(c)?.let { return it }
        }
        return null
    }

    private suspend fun setSlider(t: Target, el: Element, value: String): Out {
        val pct = value.trim().removeSuffix("%").trim().toFloatOrNull()?.coerceIn(0f, 100f)
            ?: throw ToolError("slider value is a percentage 0-100, e.g. 70 or 70%")
        val before = tracker.last
        val n = el.node
        val node = t.node
        Agent.touch("setting \"${el.label.take(20)}\" to ${pct.roundToInt()}%")
        svc().overlay.pointAt(t.x, t.y, t.box, el.label)
        markAction()
        var ok = false
        val min = n.rangeMin
        val max = n.rangeMax
        if (node != null && min != null && max != null && max > min) {
            val v = min + (max - min) * pct / 100f
            ok = node.performAction(android.R.id.accessibilityActionSetProgress, Bundle().apply {
                putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, v)
            })
        }
        if (!ok) {
            // No accessibility progress action: touch the track at that position.
            val b = t.box
            val x = b.l + (b.w * pct / 100f).toInt().coerceIn(4, (b.w - 4).coerceAtLeast(4))
            val s = svc()
            s.overlay.passThrough(x to b.cy) { s.overlay.tapFx(x, b.cy, 0); s.tapAt(x, b.cy) }
        }
        val (after, ms) = settledSnap()
        val now = after.elements.firstOrNull { it.role == "slider" && it.box.intersects(el.box) }?.value
        return Out("✓ \"${el.label.take(40)}\" = ${now ?: "${pct.roundToInt()}%"} · ${ms}ms\n" + diffSince(before, after))
    }

    /** Dropdowns and "setting rows" (Screen timeout · 30 seconds): open it, then pick the option. */
    private suspend fun choose(t: Target, el: Element, value: String): Out {
        val shown = el.label.split(" · ").drop(1) + listOfNotNull(el.value)
        if (shown.any { it.equals(value, true) }) return Out("✓ \"${el.label.take(50)}\" already $value (no tap)")
        val before = tracker.last
        tapTarget(t, 0, false, "opened")
        // One UI radio lists (Screen timeout) carry no option text in the tree: read the pixels then.
        val opt = findText(value, exact = true, ocr = false) ?: findText(value, exact = false, ocr = false)
            ?: findText(value, exact = false, ocr = true)
            ?: throw ToolError("Opened \"${el.label.take(40)}\" but there is no option \"$value\".\n" + diffSince(before, tracker.last ?: snap()))
        tapTarget(opt, 0, false, "chose")
        val after = tracker.last ?: snap()
        return Out("✓ \"${el.label.substringBefore(" · ").take(40)}\" = $value\n" + diffSince(before, after))
    }
}
