package com.vayu.agent.tools

import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.vayu.agent.core.Agent
import com.vayu.agent.screen.Box
import com.vayu.agent.tools.ToolRouter.Out
import com.vayu.agent.tools.ToolRouter.app
import com.vayu.agent.tools.ToolRouter.diffSince
import com.vayu.agent.tools.ToolRouter.editableIn
import com.vayu.agent.tools.ToolRouter.intArg
import com.vayu.agent.tools.ToolRouter.markAction
import com.vayu.agent.tools.ToolRouter.settledSnap
import com.vayu.agent.tools.ToolRouter.snap
import com.vayu.agent.tools.ToolRouter.svc
import com.vayu.agent.tools.ToolRouter.target
import com.vayu.agent.tools.ToolRouter.targetOf
import com.vayu.agent.tools.ToolRouter.tracker
import com.vayu.agent.ui.HelperActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Keyboard work: type, clear, backspace, select, copy/cut/paste, clipboard. */
internal object Type {

    /** What a person would call the field: its label on the last screen read, else its hint. */
    private fun fieldLabel(node: AccessibilityNodeInfo, box: Box): String {
        tracker.last?.elements?.firstOrNull { it.role == "input" && it.box == box && it.label.isNotEmpty() }?.let { return it.label }
        return listOfNotNull(node.hintText, node.contentDescription, node.viewIdResourceName?.substringAfterLast('/'))
            .map { it.toString().trim() }.firstOrNull { it.isNotEmpty() } ?: "field"
    }

    suspend fun typeText(a: JSONObject): Out {
        val text = a.optString("text")
        val s = svc()
        val before = tracker.last
        var node: AccessibilityNodeInfo? = null
        var box: Box? = null
        var label = "field"
        if (a.has("id") || a.has("field")) {
            val t = if (a.has("id")) target(intArg(a, "id")) else targetOf(JSONObject().put("text", a.getString("field")))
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
            label = fieldLabel(node, box)
        }
        Agent.touch("typing \"${text.take(24)}\"")
        s.overlay.pointAt(box.cx, box.cy, box, label)
        s.overlay.typeFx(text, box)
        markAction()
        val full = if (a.optBoolean("append")) currentText(node) + text else text
        if (!s.setText(node, full)) throw ToolError("This field refused text input.")
        var note = ""
        if (a.optBoolean("submit")) {
            s.settle(150, 800)
            if (!s.imeEnter(node)) note = " (no Enter action on this field: tap the send/search button)"
        }
        val (after, ms) = settledSnap()
        var diff = diffSince(before, after)
        // A slow app can report its field's new text after the screen read: ask the field itself.
        if (diff == "no visible change") {
            val now = try { node.refresh(); currentText(node) } catch (_: Exception) { "" }
            if (now.isNotEmpty()) diff = "field now =\"${if (node.isPassword) "•••" else now.take(80)}\""
        }
        return Out("✓ typed into \"${label.take(30)}\"$note · ${ms}ms\n" + diff)
    }

    /** Text in a field, without the hint some apps report as text when empty. */
    private fun currentText(n: AccessibilityNodeInfo): String {
        n.refresh()
        if (n.isShowingHintText) return ""
        val t = n.text?.toString() ?: return ""
        return if (t == n.hintText?.toString()) "" else t
    }

    suspend fun edit(a: JSONObject): Out {
        val act = a.optString("action")
        when (act) {
            "set_clipboard" -> {
                val t = a.optString("text")
                setClip(t)
                return Out("✓ clipboard = \"${t.take(60)}\"${if (t.length > 60) "…" else ""} (${t.length} chars)")
            }
            "get_clipboard" -> {
                val t = readClipboard()
                return Out(if (t.isNullOrEmpty()) "clipboard is empty" else "clipboard (${t.length} chars):\n$t")
            }
            "hide_keyboard" -> {
                if (!(tracker.last ?: snap()).info.keyboard && !svc().capture().info.keyboard) return Out("✓ keyboard already hidden")
                val before = tracker.last
                markAction()
                svc().global(GLOBAL_ACTION_BACK)
                val (after, ms) = settledSnap()
                return Out("✓ keyboard hidden · ${ms}ms\n" + diffSince(before, after))
            }
        }
        val s = svc()
        val before = tracker.last
        // The field (or, for copy, any text element).
        val t = if (a.has("id") || a.has("text")) targetOf(JSONObject().apply {
            if (a.has("id")) put("id", a.get("id")) else put("text", a.getString("text"))
        }) else null
        val node = t?.node?.let { editableIn(it) } ?: if (t == null) s.focusedInput() else null
        if (act == "copy" && node == null) {
            val txt = t?.el?.label ?: throw ToolError("copy needs the id of a field or text")
            setClip(txt)
            return Out("✓ copied \"${txt.take(60)}\"${if (txt.length > 60) "…" else ""}")
        }
        val f = node ?: throw ToolError("No text field: give its id (or tap it first).")
        val cur = currentText(f)
        val label = t?.label ?: "field"
        markAction()
        val done: String = when (act) {
            "clear" -> { s.setText(f, ""); "cleared \"${label.take(30)}\"" }
            "backspace", "delete" -> {
                val count = a.optInt("count", 1).coerceIn(1, 10_000)
                val end = f.textSelectionEnd.takeIf { it in 0..cur.length } ?: cur.length
                val start = (end - count).coerceAtLeast(0)
                s.setText(f, cur.removeRange(start, end))
                s.select(f, start, start)
                "deleted ${end - start} char(s)"
            }
            "select_all" -> { s.select(f, 0, cur.length); "selected all (${cur.length} chars)" }
            "select" -> {
                val q = a.optString("query").ifEmpty { throw ToolError("select needs query (the text to select)") }
                val i = cur.indexOf(q, ignoreCase = true)
                if (i < 0) throw ToolError("\"$q\" is not in the field.")
                s.select(f, i, i + q.length); "selected \"${q.take(30)}\""
            }
            "copy" -> { setClip(selectedOrAll(f, cur)); "copied ${selectedOrAll(f, cur).length} chars" }
            "cut" -> {
                val sel = selectedOrAll(f, cur)
                setClip(sel)
                val st = f.textSelectionStart; val en = f.textSelectionEnd
                if (st in 0 until en && en <= cur.length) { s.setText(f, cur.removeRange(st, en)); s.select(f, st, st) } else s.setText(f, "")
                "cut ${sel.length} chars"
            }
            "paste" -> {
                if (!f.isFocused) f.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                if (!f.performAction(AccessibilityNodeInfo.ACTION_PASTE)) throw ToolError("This field refused paste.")
                "pasted"
            }
            "cursor_end" -> { s.select(f, cur.length, cur.length); "cursor at end" }
            "cursor_start" -> { s.select(f, 0, 0); "cursor at start" }
            else -> throw ToolError("action must be clear, backspace, select_all, select, copy, cut, paste, cursor_end, cursor_start, set_clipboard, get_clipboard or hide_keyboard")
        }
        val (after, ms) = settledSnap(250, 2000)
        return Out("✓ $done · ${ms}ms\n" + diffSince(before, after))
    }

    private fun selectedOrAll(f: AccessibilityNodeInfo, cur: String): String {
        val st = f.textSelectionStart
        val en = f.textSelectionEnd
        return if (st in 0 until en && en <= cur.length) cur.substring(st, en) else cur
    }

    fun setClip(text: String) {
        val cm = app.getSystemService(ClipboardManager::class.java) ?: throw ToolError("No clipboard service.")
        cm.setPrimaryClip(ClipData.newPlainText("vayu", text))
    }

    /** Android 10+ lets only the focused app read the clipboard: open an invisible window for a moment. */
    suspend fun readClipboard(): String? {
        val d = CompletableDeferred<String?>()
        HelperActivity.clip = d
        val i = Intent(app, HelperActivity::class.java).setAction(HelperActivity.CLIP)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        app.startActivity(i)
        val t = withTimeoutOrNull(4000) { d.await() }
        HelperActivity.clip = null
        svc().settle(200, 1200)
        return t
    }
}
