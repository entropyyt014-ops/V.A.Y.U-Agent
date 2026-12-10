package com.vayu.agent.screen

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Turns a node tree into a short list of elements a model can act on.
 *
 * Rules (token diet):
 * - only nodes visible on screen;
 * - a clickable row absorbs its plain-text children into one line ("Wi-Fi · Connected");
 * - a row that wraps a switch/checkbox becomes that switch with the row's label and state;
 * - sliders and progress bars carry their position as a percentage;
 * - plain text that no actionable parent absorbed gets its own line; pieces of one line are
 *   joined, and lines of one web paragraph are joined;
 * - layout containers without text produce nothing.
 */
object ScreenParser {

    /** Stored label cap; printing shortens further unless full=true. */
    private const val MAX_STORE = 1500
    private const val MAX_ABSORB = 4
    private const val MAX_RUN = 240
    private const val MAX_PARA = 700

    fun parse(root: UiNode, screen: Box): List<Element> {
        val out = ArrayList<Element>()
        visit(root, screen, out, web = false)
        return nameSliders(mergeParagraphs(mergeRuns(dedupe(out))))
    }

    /**
     * Sliders often carry only their raw value ("133" on Samsung's brightness bar) or nothing:
     * name them after the text line right above them ("Brightness").
     */
    private fun nameSliders(list: List<Element>): List<Element> {
        if (list.none { it.role == "slider" }) return list
        return list.mapIndexed { i, e ->
            if (e.role != "slider" || (e.label.isNotBlank() && e.label.trimEnd('%').toFloatOrNull() == null)) return@mapIndexed e
            val above = (i - 1 downTo maxOf(0, i - 3)).asSequence().map { list[it] }.firstOrNull { p ->
                // Starts above the slider (a settings row can wrap its slider, so its bottom may be below).
                p.role != "slider" && p.label.isNotBlank() && p.box.t < e.box.t && e.box.t - p.box.t <= maxOf(e.box.h, 48) * 4
            } ?: return@mapIndexed e
            e.copy(label = above.label.substringBefore(" · ")).also { it.id = e.id; it.key = e.key }
        }
    }

    /**
     * Joins consecutive plain-text pieces on the same line into one element: animated headings
     * split per letter ("G","r","e","a","t") and sentences split into spans. Saves a line each.
     */
    private fun mergeRuns(list: List<Element>): List<Element> {
        val out = ArrayList<Element>(list.size)
        for (e in list) {
            val p = out.lastOrNull()
            if (p != null && p.role == "text" && e.role == "text" && p.flags.isEmpty() && e.flags.isEmpty() &&
                sameLine(p.box, e.box) && p.label.length + e.label.length <= MAX_RUN
            ) {
                // Letters of one word touch each other; separate words/spans have a gap.
                val glue = if (e.label.length == 1 && e.box.l - p.box.r <= e.box.h / 6) "" else " "
                out[out.size - 1] = p.copy(label = p.label + glue + e.label, box = union(p.box, e.box))
                continue
            }
            out += e
        }
        return out
    }

    /** Web pages report a paragraph as one node per line or span: read them as one paragraph. */
    private fun mergeParagraphs(list: List<Element>): List<Element> {
        val out = ArrayList<Element>(list.size)
        for (e in list) {
            val p = out.lastOrNull()
            if (p != null && p.web && e.web && p.role == "text" && e.role == "text" && p.flags.isEmpty() && e.flags.isEmpty() &&
                nextLine(p.box, e.box) && p.label.length + e.label.length <= MAX_PARA
            ) {
                out[out.size - 1] = p.copy(label = p.label + " " + e.label, box = union(p.box, e.box))
                continue
            }
            out += e
        }
        return out
    }

    private fun union(a: Box, b: Box) = Box(minOf(a.l, b.l), minOf(a.t, b.t), maxOf(a.r, b.r), maxOf(a.b, b.b))

    private fun sameLine(a: Box, b: Box): Boolean {
        val overlap = minOf(a.b, b.b) - maxOf(a.t, b.t)
        val gap = b.l - a.r
        return overlap * 2 >= minOf(a.h, b.h) && gap >= -4 && gap <= maxOf(a.h, b.h)
    }

    private fun nextLine(a: Box, b: Box): Boolean {
        val gap = b.t - a.b
        return abs(b.l - a.l) <= 32 && gap >= -4 && gap <= (b.h * 0.8f).toInt().coerceAtLeast(8)
    }

    private fun visit(n: UiNode, screen: Box, out: MutableList<Element>, web: Boolean) {
        if (!n.visible) return
        if (n.bounds.isEmpty || !n.bounds.intersects(screen)) {
            // Some containers report empty bounds but have visible children.
            if (n.children.isEmpty()) return
        }
        val inWeb = web || simple(n.cls).contains("WebView")
        val box = n.bounds.clip(screen)
        val screenArea = screen.area.coerceAtLeast(1)
        val huge = box.area * 100 / screenArea > 60

        when {
            n.editable -> {
                out += field(n, box, inWeb)
                return
            }
            isRange(n) -> {
                out += range(n, box, inWeb)
                return
            }
            isSpinner(n) && !box.isEmpty -> {
                out += Element(
                    role = "progress", label = clean(n.desc) ?: clean(n.text) ?: "loading", box = box,
                    resId = shortRes(n.resId), node = n, actionable = false, web = inWeb,
                )
                return
            }
            n.scrollable && !n.clickable -> {
                out += Element(
                    role = scrollRole(n.cls),
                    label = clean(n.desc) ?: shortRes(n.resId) ?: "",
                    box = box,
                    flags = scrollFlags(n),
                    resId = shortRes(n.resId),
                    node = n,
                    actionable = true,
                    web = inWeb,
                )
                n.children.forEach { visit(it, screen, out, inWeb) }
                return
            }
            (n.clickable || n.longClickable || n.checkable) && !huge -> {
                emitActionable(n, box, screen, out, inWeb)
                return
            }
            else -> {
                val own = clean(n.text) ?: clean(n.desc)
                if (own != null && !box.isEmpty) {
                    out += Element(
                        role = textRole(n),
                        label = own.take(MAX_STORE),
                        value = stateValue(n),
                        box = box,
                        flags = stateFlags(n),
                        resId = shortRes(n.resId),
                        node = n,
                        actionable = false,
                        web = inWeb,
                    )
                }
                n.children.forEach { visit(it, screen, out, inWeb) }
            }
        }
    }

    private fun isRange(n: UiNode): Boolean {
        val min = n.rangeMin ?: return false
        val max = n.rangeMax ?: return false
        return n.rangeCur != null && max > min
    }

    /** Indeterminate spinner (no range): the page is loading. */
    private fun isSpinner(n: UiNode) = simple(n.cls).contains("ProgressBar") && n.rangeCur == null

    private fun range(n: UiNode, box: Box, web: Boolean): Element {
        val min = n.rangeMin!!
        val max = n.rangeMax!!
        val cur = n.rangeCur!!
        val pct = if (n.rangePercent && max <= 100f) cur else (cur - min) * 100f / (max - min)
        val s = simple(n.cls)
        val slider = n.canSetProgress || s.contains("Seek") || s.contains("Slider") || n.scrollable
        val label = clean(n.desc) ?: clean(n.text)?.takeIf { it.trimEnd('%').toFloatOrNull() == null } ?: shortRes(n.resId) ?: ""
        return Element(
            role = if (slider) "slider" else "progress",
            label = label.take(MAX_STORE),
            value = "${pct.roundToInt().coerceIn(0, 100)}%",
            box = box,
            flags = stateFlags(n),
            resId = shortRes(n.resId),
            node = n,
            actionable = slider,
            web = web,
        )
    }

    private fun emitActionable(n: UiNode, box: Box, screen: Box, out: MutableList<Element>, web: Boolean) {
        // A clickable row that contains a switch/checkbox: report as that control.
        val toggleChild = if (n.checkable) null else firstDescendant(n) { it.checkable && it.visible }
        // Quick Settings tiles report their state as text ("On") and their name as the description.
        val own = if (n.checkable && isStateWord(n.text, n.stateDesc)) clean(n.desc)?.let(::spaceCommas)
        else clean(n.text) ?: clean(n.desc)
        val absorbed = ArrayList<String>()
        val nested = ArrayList<UiNode>()
        collect(n, absorbed, nested, root = true)

        val label = (own?.let { listOf(it) } ?: emptyList())
            .plus(absorbed.filter { a -> own == null || !own.contains(a, ignoreCase = true) })
            .distinct()
            .take(MAX_ABSORB)
            .joinToString(" · ")
            .take(MAX_STORE)

        val role: String
        val value: String?
        when {
            n.checkable -> { role = toggleRole(n); value = if (n.checked) "on" else "off" }
            toggleChild != null -> { role = toggleRole(toggleChild); value = if (toggleChild.checked) "on" else "off" }
            else -> { role = clickRole(n); value = stateValue(n) }
        }
        out += Element(
            role = role,
            label = label.ifEmpty { shortRes(n.resId) ?: "" },
            value = value,
            box = box,
            flags = stateFlags(n),
            resId = shortRes(n.resId),
            node = n,
            actionable = true,
            web = web,
        )
        // Separately actionable things inside (e.g. a "more" button inside a list row).
        nested.filter { it !== toggleChild }.forEach { visit(it, screen, out, web) }
    }

    /** Gathers plain text below [n]; stops at nested actionable nodes and returns them. */
    private fun collect(n: UiNode, texts: MutableList<String>, nested: MutableList<UiNode>, root: Boolean) {
        if (!n.visible) return
        if (!root) {
            if (n.editable || n.scrollable || n.clickable || n.longClickable || isRange(n)) { nested += n; return }
            if (n.checkable) return // folded into the parent as its state
            (clean(n.text) ?: clean(n.desc))?.let { texts += it }
        }
        n.children.forEach { collect(it, texts, nested, false) }
    }

    private fun field(n: UiNode, box: Box, web: Boolean): Element {
        val text = clean(n.text)
        val hint = clean(n.hint)
        // Many apps report the hint as text when empty.
        val empty = text == null || text == hint || n.showingHint
        val value = when {
            n.password && !empty -> "\"•••\""
            empty -> "\"\""
            else -> "\"" + text!!.take(MAX_STORE) + "\""
        }
        val label = clean(n.desc) ?: hint ?: (if (n.showingHint) text else null) ?: shortRes(n.resId) ?: ""
        return Element(
            role = "input",
            label = label.take(MAX_STORE),
            value = value,
            hint = null,
            box = box,
            flags = stateFlags(n),
            resId = shortRes(n.resId),
            node = n,
            actionable = true,
            web = web,
        )
    }

    private fun firstDescendant(n: UiNode, pred: (UiNode) -> Boolean): UiNode? {
        for (c in n.children) {
            if (pred(c)) return c
            if (c.clickable || c.editable) continue
            firstDescendant(c, pred)?.let { return it }
        }
        return null
    }

    private fun stateFlags(n: UiNode): List<String> {
        val f = ArrayList<String>(3)
        if (!n.enabled) f += "disabled"
        if (n.focused) f += "focused"
        if (n.selected) f += "selected"
        return f
    }

    /** Short Android 11 state text ("Expanded", "On") for things that are not plain switches. */
    private fun stateValue(n: UiNode): String? =
        clean(n.stateDesc)?.takeIf { it.length <= 24 && !it.equals(clean(n.text), true) }?.lowercase()

    private fun scrollFlags(n: UiNode): List<String> {
        val f = ArrayList<String>(2)
        if (n.canScrollBack) f += "more↑"
        if (n.canScrollFwd) f += "more↓"
        return f
    }

    private fun dedupe(list: List<Element>): List<Element> {
        val seen = HashSet<String>()
        return list.filter { e ->
            if (e.label.isEmpty() && !e.actionable && e.value == null) return@filter false
            seen.add("${e.role}|${e.label}|${e.box}")
        }
    }

    fun clean(s: CharSequence?): String? {
        if (s == null) return null
        val t = s.toString().replace(Regex("\\s+"), " ").trim()
        return t.ifEmpty { null }
    }

    private val STATE_WORDS = setOf("on", "off", "enabled", "disabled", "checked", "not checked", "unchecked", "active", "inactive")

    private fun isStateWord(text: CharSequence?, stateDesc: String?): Boolean {
        val t = clean(text)?.lowercase() ?: return false
        return t in STATE_WORDS || (stateDesc != null && t == stateDesc.trim().lowercase())
    }

    /** "Wi-Fi,AndroidWifi,Limited connection" → "Wi-Fi, AndroidWifi, Limited connection" (not "1,000"). */
    private fun spaceCommas(s: String) = s.replace(Regex("(?<=[^\\d\\s]),(?=[^\\d\\s])"), ", ")

    fun shortRes(id: String?): String? = id?.substringAfterLast('/')?.ifEmpty { null }

    private fun simple(cls: String) = cls.substringAfterLast('.')

    private fun isImage(cls: String) = simple(cls).contains("Image")

    /** Role from a web/Compose role description, when it says something useful. */
    private fun roleFromDesc(rd: String?): String? {
        val r = rd?.lowercase() ?: return null
        return when {
            "link" in r -> "link"
            "button" in r -> "button"
            "tab" in r -> "tab"
            "check box" in r || "checkbox" in r -> "checkbox"
            "switch" in r -> "switch"
            "drop" in r || "combo" in r || "pop up" in r || "popup" in r -> "dropdown"
            "heading" in r -> "heading"
            "image" in r -> "image"
            else -> null
        }
    }

    private fun textRole(n: UiNode): String = when {
        isImage(n.cls) -> "image"
        roleFromDesc(n.roleDesc) == "heading" -> "heading"
        roleFromDesc(n.roleDesc) == "image" -> "image"
        else -> "text"
    }

    private fun toggleRole(n: UiNode): String {
        val s = simple(n.cls)
        return when {
            s.contains("Switch") -> "switch"
            s.contains("Radio") -> "radio"
            s.contains("Toggle") -> "toggle"
            s.contains("CheckBox") || s.contains("Checkbox") -> "checkbox"
            else -> roleFromDesc(n.roleDesc)?.takeIf { it == "switch" || it == "checkbox" } ?: "checkbox"
        }
    }

    private fun clickRole(n: UiNode): String {
        roleFromDesc(n.roleDesc)?.let { if (it != "heading" && it != "image") return it }
        val s = simple(n.cls)
        return when {
            s.contains("ImageButton") || s.contains("ImageView") -> "icon"
            s.contains("Spinner") -> "dropdown"
            s.contains("Button") -> "button"
            s.contains("SeekBar") -> "slider"
            s.contains("Tab") -> "tab"
            s == "TextView" -> "link"
            else -> "item"
        }
    }

    private fun scrollRole(cls: String): String {
        val s = simple(cls)
        return when {
            s.contains("ViewPager") -> "pager"
            s.contains("HorizontalScroll") -> "hscroll"
            s.contains("Recycler") || s.contains("List") || s.contains("Grid") -> "list"
            s.contains("WebView") -> "web"
            else -> "scroll"
        }
    }
}
