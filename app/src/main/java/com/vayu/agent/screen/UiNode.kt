package com.vayu.agent.screen

/** Plain-Kotlin copy of an accessibility node, so parsing and diffing are unit-testable. */
data class Box(val l: Int, val t: Int, val r: Int, val b: Int) {
    val w get() = r - l
    val h get() = b - t
    val cx get() = (l + r) / 2
    val cy get() = (t + b) / 2
    val area get() = w.toLong() * h.toLong()
    val isEmpty get() = w <= 0 || h <= 0
    fun intersects(o: Box) = l < o.r && o.l < r && t < o.b && o.t < b
    fun clip(o: Box) = Box(maxOf(l, o.l), maxOf(t, o.t), minOf(r, o.r), minOf(b, o.b))
}

class UiNode(
    val cls: String = "",
    val text: String? = null,
    val desc: String? = null,
    val hint: String? = null,
    val resId: String? = null,
    val bounds: Box = Box(0, 0, 0, 0),
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val canScrollFwd: Boolean = false,
    val canScrollBack: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val enabled: Boolean = true,
    val focused: Boolean = false,
    val selected: Boolean = false,
    val password: Boolean = false,
    val visible: Boolean = true,
    /** Android 11+ state text ("On", "Off", "Expanded"…), e.g. on quick-settings tiles. */
    val stateDesc: String? = null,
    /** Web/Compose role hint ("link", "heading", "button"…). */
    val roleDesc: String? = null,
    /** Slider / progress bar range, when the node has one. */
    val rangeMin: Float? = null,
    val rangeMax: Float? = null,
    val rangeCur: Float? = null,
    val rangePercent: Boolean = false,
    val canSetProgress: Boolean = false,
    /** The text shown is the hint (empty field). */
    val showingHint: Boolean = false,
    val children: List<UiNode> = emptyList(),
    /** Platform handle (AccessibilityNodeInfo) for performing actions; null in tests. */
    val ref: Any? = null,
)

/** One line of compact screen text. */
data class Element(
    val role: String,
    /** Full label (capped at parse time only to keep memory sane); shortened when printed. */
    val label: String,
    val value: String? = null,
    val hint: String? = null,
    val box: Box,
    val flags: List<String> = emptyList(),
    val resId: String? = null,
    val node: UiNode,
    /** Node whose text value should be read/written (field) or toggled. */
    val actionable: Boolean,
    /** Inside a web page (WebView / browser content). */
    val web: Boolean = false,
) {
    var id: Int = 0
    var key: String = ""

    fun line(coords: Boolean = false, full: Boolean = false): String = buildString {
        append('[').append(id).append("] ").append(role)
        val max = if (full) Int.MAX_VALUE else if (role == "text" || role == "heading") 200 else 100
        if (label.isNotEmpty()) append(" \"").append(cut(label, max)).append('"')
        if (value != null) append(" =").append(cutValue(value, if (full) Int.MAX_VALUE else 100))
        if (hint != null && hint != label) append(" (hint: ").append(hint).append(')')
        for (f in flags) append(' ').append(f)
        if (coords || label.isEmpty()) append(" @").append(box.cx).append(',').append(box.cy)
    }

    /** Line without id: used for "removed" entries in diffs. */
    fun ghost(): String = line().substringAfter("] ")

    companion object {
        fun cut(s: String, max: Int) = if (s.length <= max) s else s.take(max - 1).trimEnd() + "…"

        /** Values of inputs are quoted: keep the closing quote when shortening. */
        fun cutValue(v: String, max: Int): String =
            if (v.length <= max + 2) v
            else if (v.startsWith('"') && v.endsWith('"')) "\"" + cut(v.substring(1, v.length - 1), max) + "\""
            else cut(v, max)
    }
}
