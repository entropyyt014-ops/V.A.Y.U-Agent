package com.vayu.agent.screen

data class ScreenInfo(
    val pkg: String,
    val app: String,
    val title: String?,
    val keyboard: Boolean,
    val locked: Boolean = false,
    val awake: Boolean = true,
)

class Snapshot(val info: ScreenInfo, val elements: List<Element>) {
    private val byId = elements.associateBy { it.id }
    operator fun get(id: Int): Element? = byId[id]

    fun header(): String = buildString {
        append("app: ").append(info.app)
        if (info.app != info.pkg) append(" (").append(info.pkg).append(')')
        info.title?.takeIf { it.isNotBlank() && it != info.app }?.let { append(" · ").append(it) }
        if (info.keyboard) append(" · keyboard open")
        if (!info.awake) append(" · screen off")
        else if (info.locked) append(" · locked")
    }

    fun format(coords: Boolean = false, full: Boolean = false): String = buildString {
        append(header()).append('\n')
        if (elements.isEmpty()) append("(no readable elements: try get_screen ocr=true or screenshot)\n")
        elements.forEach { append(it.line(coords, full)).append('\n') }
    }.trimEnd()
}

/**
 * Assigns ids that stay stable across snapshots while the same element is on screen,
 * and computes diffs so actions only return what changed.
 */
class ScreenTracker {
    private var nextId = 1
    var last: Snapshot? = null
        private set

    fun update(info: ScreenInfo, elements: List<Element>): Snapshot {
        val prev = last
        if (prev == null || prev.info.pkg != info.pkg) nextId = 1
        val prevByKey = if (prev != null && prev.info.pkg == info.pkg) prev.elements.associateBy { it.key } else emptyMap()
        val counts = HashMap<String, Int>()
        val used = HashSet<Int>()
        for (e in elements) {
            val base = "${e.role}|${e.label}|${e.resId ?: ""}"
            val n = counts.merge(base, 1, Int::plus)!!
            e.key = "$base#$n"
        }
        // Reuse old ids first so they never collide with fresh ones.
        for (e in elements) {
            prevByKey[e.key]?.let { if (used.add(it.id)) e.id = it.id }
        }
        if (prev != null && prev.info.pkg == info.pkg) {
            nextId = maxOf(nextId, (prev.elements.maxOfOrNull { it.id } ?: 0) + 1)
        }
        for (e in elements) if (e.id == 0) { e.id = nextId++ }
        return Snapshot(info, elements).also { last = it }
    }

    fun reset() { last = null; nextId = 1 }

    companion object {
        /**
         * Text describing how [cur] differs from [prev]. Falls back to the full screen when the
         * app changed or most of the screen is new (a diff would be longer than the screen).
         */
        fun diff(prev: Snapshot?, cur: Snapshot, coords: Boolean = false): String {
            // Window titles lag behind content on many apps, so only the package forces a full screen;
            // a real page change inside one app shows up as low element overlap below.
            if (prev == null || prev.info.pkg != cur.info.pkg) {
                return "screen:\n" + cur.format(coords)
            }
            val before = prev.elements.associateBy { it.key }
            val after = cur.elements.associateBy { it.key }
            val shared = after.keys.count { it in before }
            val denom = maxOf(before.size, after.size, 1)
            if (shared * 100 / denom < 40) return "screen:\n" + cur.format(coords)

            val lines = ArrayList<String>()
            for (e in cur.elements) {
                val old = before[e.key]
                when {
                    old == null -> lines += "+ " + e.line(coords)
                    old.value != e.value || old.flags != e.flags -> lines += "~ " + e.line(coords)
                }
            }
            for (e in prev.elements) if (e.key !in after) lines += "- " + e.ghost()
            if (prev.info.keyboard != cur.info.keyboard) lines += if (cur.info.keyboard) "keyboard opened" else "keyboard closed"
            if (lines.isEmpty()) return "no visible change"
            if (lines.size > 30 && lines.size > cur.elements.size / 2) return "screen:\n" + cur.format(coords)
            return "changed:\n" + lines.joinToString("\n")
        }
    }
}
