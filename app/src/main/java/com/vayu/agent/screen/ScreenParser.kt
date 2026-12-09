package com.vayu.agent.screen

/**
 * Turns a node tree into a short list of elements a model can act on.
 *
 * Rules (token diet):
 * - only nodes visible on screen;
 * - a clickable row absorbs its plain-text children into one line ("Wi-Fi · Connected");
 * - a row that wraps a switch/checkbox becomes that switch with the row's label and state;
 * - plain text that no actionable parent absorbed gets its own line;
 * - layout containers without text produce nothing.
 */
object ScreenParser {

    private const val MAX_LABEL = 80
    private const val MAX_ABSORB = 4

    fun parse(root: UiNode, screen: Box): List<Element> {
        val out = ArrayList<Element>()
        visit(root, screen, out)
        return mergeRuns(dedupe(out))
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
                sameLine(p.box, e.box) && p.label.length + e.label.length <= MAX_LABEL
            ) {
                // Letters of one word touch each other; separate words/spans have a gap.
                val glue = if (e.label.length == 1 && e.box.l - p.box.r <= e.box.h / 6) "" else " "
                out[out.size - 1] = p.copy(
                    label = p.label + glue + e.label,
                    box = Box(minOf(p.box.l, e.box.l), minOf(p.box.t, e.box.t), maxOf(p.box.r, e.box.r), maxOf(p.box.b, e.box.b)),
                )
                continue
            }
            out += e
        }
        return out
    }

    private fun sameLine(a: Box, b: Box): Boolean {
        val overlap = minOf(a.b, b.b) - maxOf(a.t, b.t)
        val gap = b.l - a.r
        return overlap * 2 >= minOf(a.h, b.h) && gap >= -4 && gap <= maxOf(a.h, b.h)
    }

    private fun visit(n: UiNode, screen: Box, out: MutableList<Element>) {
        if (!n.visible) return
        if (n.bounds.isEmpty || !n.bounds.intersects(screen)) {
            // Some containers report empty bounds but have visible children.
            if (n.children.isEmpty()) return
        }
        val box = n.bounds.clip(screen)
        val screenArea = screen.area.coerceAtLeast(1)
        val huge = box.area * 100 / screenArea > 60

        when {
            n.editable -> {
                out += field(n, box)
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
                )
                n.children.forEach { visit(it, screen, out) }
                return
            }
            (n.clickable || n.longClickable || n.checkable) && !huge -> {
                emitActionable(n, box, screen, out)
                return
            }
            else -> {
                val own = clean(n.text) ?: clean(n.desc)
                if (own != null && !box.isEmpty) {
                    out += Element(
                        role = if (isImage(n.cls)) "image" else "text",
                        label = own.take(MAX_LABEL),
                        box = box,
                        flags = stateFlags(n),
                        resId = shortRes(n.resId),
                        node = n,
                        actionable = false,
                    )
                }
                n.children.forEach { visit(it, screen, out) }
            }
        }
    }

    private fun emitActionable(n: UiNode, box: Box, screen: Box, out: MutableList<Element>) {
        // A clickable row that contains a switch/checkbox: report as that control.
        val toggleChild = if (n.checkable) null else firstDescendant(n) { it.checkable && it.visible }
        val own = clean(n.text) ?: clean(n.desc)
        val absorbed = ArrayList<String>()
        val nested = ArrayList<UiNode>()
        collect(n, absorbed, nested, root = true)

        val label = (own?.let { listOf(it) } ?: emptyList())
            .plus(absorbed.filter { it != own })
            .distinct()
            .take(MAX_ABSORB)
            .joinToString(" · ")
            .take(MAX_LABEL)

        val role: String
        val value: String?
        when {
            n.checkable -> { role = toggleRole(n.cls); value = if (n.checked) "on" else "off" }
            toggleChild != null -> { role = toggleRole(toggleChild.cls); value = if (toggleChild.checked) "on" else "off" }
            else -> { role = clickRole(n); value = null }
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
        )
        // Separately actionable things inside (e.g. a "more" button inside a list row).
        nested.filter { it !== toggleChild }.forEach { visit(it, screen, out) }
    }

    /** Gathers plain text below [n]; stops at nested actionable nodes and returns them. */
    private fun collect(n: UiNode, texts: MutableList<String>, nested: MutableList<UiNode>, root: Boolean) {
        if (!n.visible) return
        if (!root) {
            if (n.editable || n.scrollable || n.clickable || n.longClickable) { nested += n; return }
            if (n.checkable) return // folded into the parent as its state
            (clean(n.text) ?: clean(n.desc))?.let { texts += it }
        }
        n.children.forEach { collect(it, texts, nested, false) }
    }

    private fun field(n: UiNode, box: Box): Element {
        val text = clean(n.text)
        val hint = clean(n.hint)
        // Many apps report the hint as text when empty.
        val value = when {
            n.password && text != null && text != hint -> "\"•••\""
            text == null || text == hint -> "\"\""
            else -> "\"" + text.take(MAX_LABEL) + "\""
        }
        val label = clean(n.desc) ?: hint ?: shortRes(n.resId) ?: ""
        return Element(
            role = "input",
            label = label.take(MAX_LABEL),
            value = value,
            hint = null,
            box = box,
            flags = stateFlags(n),
            resId = shortRes(n.resId),
            node = n,
            actionable = true,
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

    private fun scrollFlags(n: UiNode): List<String> {
        val f = ArrayList<String>(2)
        if (n.canScrollBack) f += "more↑"
        if (n.canScrollFwd) f += "more↓"
        return f
    }

    private fun dedupe(list: List<Element>): List<Element> {
        val seen = HashSet<String>()
        return list.filter { e ->
            if (e.label.isEmpty() && !e.actionable) return@filter false
            seen.add("${e.role}|${e.label}|${e.box}")
        }
    }

    fun clean(s: CharSequence?): String? {
        if (s == null) return null
        val t = s.toString().replace(Regex("\\s+"), " ").trim()
        return t.ifEmpty { null }
    }

    fun shortRes(id: String?): String? = id?.substringAfterLast('/')?.ifEmpty { null }

    private fun simple(cls: String) = cls.substringAfterLast('.')

    private fun isImage(cls: String) = simple(cls).contains("Image")

    private fun toggleRole(cls: String): String = when {
        simple(cls).contains("Switch") -> "switch"
        simple(cls).contains("Radio") -> "radio"
        simple(cls).contains("Toggle") -> "toggle"
        else -> "checkbox"
    }

    private fun clickRole(n: UiNode): String {
        val s = simple(n.cls)
        return when {
            s.contains("ImageButton") || s.contains("ImageView") -> "icon"
            s.contains("Button") -> "button"
            s.contains("SeekBar") -> "slider"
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
