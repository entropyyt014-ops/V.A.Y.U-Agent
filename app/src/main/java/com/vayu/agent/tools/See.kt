package com.vayu.agent.tools

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import com.vayu.agent.core.Agent
import com.vayu.agent.screen.Box
import com.vayu.agent.screen.Element
import com.vayu.agent.screen.Snapshot
import com.vayu.agent.tools.ToolRouter.CONTAINERS
import com.vayu.agent.tools.ToolRouter.Out
import com.vayu.agent.tools.ToolRouter.intArg
import com.vayu.agent.tools.ToolRouter.snap
import com.vayu.agent.tools.ToolRouter.svc
import com.vayu.agent.tools.ToolRouter.target
import com.vayu.agent.tools.ToolRouter.tracker
import org.json.JSONObject

/** Seeing: the screen as text (with OCR when the tree is thin), marked screenshots, search. */
internal object See {

    suspend fun getScreen(a: JSONObject): Out {
        if (a.optBoolean("image")) return screenshot(a)
        Agent.touch("reading the screen")
        svc().overlay.looking()
        if (a.optBoolean("scroll_all")) return readAll(a)
        val s = snap()
        val sb = StringBuilder(s.format(a.optBoolean("coords"), a.optBoolean("full")))
        val ocr = a.opt("ocr")
        val auto = ocr !is Boolean
        val want = if (auto) thin(s) else ocr == true
        if (want) sb.append('\n').append(ocrSection(s, auto))
        return Out(sb.toString())
    }

    /** The tree says little about what is visible (game, video, canvas, Flutter, image post): read the pixels. */
    fun thin(s: Snapshot): Boolean {
        if (s.info.pkg == "unknown" || !s.info.awake) return false
        val labeled = s.elements.count { it.label.isNotEmpty() && it.role !in CONTAINERS }
        if (labeled == 0) return true
        val screen = svc().screenBox().area.coerceAtLeast(1)
        val bigBlank = s.elements.any {
            (it.role == "image" || it.role == "web" || (it.actionable && it.label.isEmpty())) && it.box.area * 100 / screen > 35
        }
        return labeled < 3 || (bigBlank && labeled < 8)
    }

    suspend fun ocrSection(s: Snapshot, auto: Boolean = false): String {
        val bmp = svc().screenshotBitmap(reuseMs = 1500) ?: return "ocr: unavailable (needs Android 11+)"
        val lines = try { Ocr.read(bmp) } catch (e: ToolError) { return "ocr: ${e.message}" }
        val known = s.elements.map { it.label.lowercase() }
        var next = (s.elements.maxOfOrNull { it.id } ?: 0) + 1
        val map = LinkedHashMap<Int, Ocr.Line>()
        for (l in lines) {
            val t = l.text.lowercase()
            if (known.any { it.contains(t) }) continue // already in the tree
            map[next++] = l
        }
        ToolRouter.ocrTargets = map
        if (map.isEmpty()) return if (auto) "" else "ocr: nothing beyond the elements above"
        val head = if (auto) "ocr (screen had little text; read from pixels, tap by id):" else "ocr (text in images, tap by id):"
        return head + "\n" + map.entries.joinToString("\n") { (id, l) -> "[$id] ocr \"${Element.cut(l.text, 100)}\"" }
    }

    /** Scrolls through the main list and returns every line once: read a whole chat, feed or page. */
    private suspend fun readAll(a: JSONObject): Out {
        val max = a.optInt("max_screens", 10).coerceIn(2, 30)
        val full = a.optBoolean("full")
        val first = snap()
        val seen = HashSet<String>()
        val lines = ArrayList<String>()
        var screens = 0
        var end = false
        var cur = first
        while (true) {
            screens++
            for (e in cur.elements) {
                if (e.role in CONTAINERS || (e.label.isEmpty() && e.value == null)) continue
                val g = e.line(full = full).substringAfter("] ")
                if (seen.add(g)) lines += g
            }
            if (screens >= max) break
            val sw = JSONObject().put("direction", a.optString("direction", "down")).put("amount", 0.75)
            if (a.has("id")) sw.put("id", intArg(a, "id"))
            val r = Touch.swipeOnce(sw)
            if (r.text.contains("no visible change")) { end = true; break }
            cur = tracker.last ?: snap()
        }
        return Out(
            first.header() + "\nread $screens screen(s)" + (if (end) " to the end" else " (more below: call again)") +
                ", ${lines.size} lines, ids omitted (the screen moved; call get_screen to act):\n" + lines.joinToString("\n"),
        )
    }

    suspend fun screenshot(a: JSONObject): Out {
        Agent.touch("taking a screenshot")
        val width = a.optInt("width", 720).coerceIn(240, 1440)
        val s = snap() // fresh ids, so the numbers on the image match the text
        if (a.has("id")) {
            val t = target(intArg(a, "id"))
            val bmp = svc().screenshotBitmap() ?: throw ToolError("Screenshot unavailable (needs Android 11+).")
            val pad = 16
            val b = Box((t.box.l - pad).coerceAtLeast(0), (t.box.t - pad).coerceAtLeast(0),
                (t.box.r + pad).coerceAtMost(bmp.width), (t.box.b + pad).coerceAtMost(bmp.height))
            if (b.isEmpty) throw ToolError("Element has no visible area.")
            val crop = Bitmap.createBitmap(bmp, b.l, b.t, b.w, b.h)
            val img = Img.jpegBase64(crop, maxW = maxOf(width, 1080), quality = 80)
            return Out("crop of \"${t.label.take(40)}\" (${b.w}x${b.h} px at ${b.l},${b.t})", image = img)
        }
        val bmp = svc().screenshotBitmap() ?: throw ToolError("Screenshot unavailable (needs Android 11+).")
        val marked = if (a.optBoolean("marks", true)) s.elements.filter { it.actionable && it.role !in CONTAINERS } else emptyList()
        if (marked.isNotEmpty()) Marks.draw(bmp, marked)
        val img = Img.jpegBase64(bmp, width)
        val scale = bmp.width.toFloat() / img.second.substringBefore('x').toFloat()
        val sb = StringBuilder("screenshot ${img.second} of ${bmp.width}x${bmp.height}")
        if (marked.isNotEmpty()) sb.append("; boxes are numbered with element ids: tap id=N")
        sb.append("; x,y for tap = image px × ${"%.2f".format(scale)}")
        for (e in marked) sb.append('\n').append(e.line().let { Element.cut(it, 70) })
        return Out(sb.toString(), image = img)
    }

    fun find(a: JSONObject): Out {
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
}

/** Set-of-Mark: numbered boxes drawn on a screenshot so the model can point at things by id. */
internal object Marks {
    private val colors = intArrayOf(
        0xFFFF3B30.toInt(), 0xFF34C759.toInt(), 0xFF0A84FF.toInt(), 0xFFFF9F0A.toInt(),
        0xFFBF5AF2.toInt(), 0xFFFF375F.toInt(), 0xFF64D2FF.toInt(), 0xFF30D158.toInt(),
    )

    fun draw(bmp: Bitmap, els: List<Element>) {
        val c = Canvas(bmp)
        val u = bmp.width / 360f
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.6f * u }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt(); textSize = 10.5f * u; typeface = Typeface.DEFAULT_BOLD
        }
        for (e in els) {
            val col = colors[e.id % colors.size]
            stroke.color = col
            c.drawRect(e.box.l.toFloat(), e.box.t.toFloat(), e.box.r.toFloat(), e.box.b.toFloat(), stroke)
            val label = e.id.toString()
            val tw = text.measureText(label) + 5 * u
            val th = 13 * u
            val bx = e.box.l.toFloat().coerceAtMost(bmp.width - tw)
            val by = e.box.t.toFloat().coerceAtMost(bmp.height - th)
            fill.color = col
            c.drawRoundRect(bx, by, bx + tw, by + th, 3 * u, 3 * u, fill)
            c.drawText(label, bx + 2.5f * u, by + th - 3.2f * u, text)
        }
    }
}
