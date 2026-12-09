package com.vayu.agent.a11y

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.vayu.agent.screen.Box
import com.vayu.agent.screen.UiNode

/** Copies the live accessibility tree into [UiNode]s (bounded, so a huge screen can't stall us). */
object NodeReader {
    private const val MAX_DEPTH = 45
    private const val MAX_NODES = 2000

    fun read(root: AccessibilityNodeInfo): UiNode {
        val budget = intArrayOf(MAX_NODES)
        return copy(root, 0, budget)
    }

    private fun copy(n: AccessibilityNodeInfo, depth: Int, budget: IntArray): UiNode {
        budget[0]--
        val r = Rect().also { n.getBoundsInScreen(it) }
        val kids = ArrayList<UiNode>(n.childCount)
        if (depth < MAX_DEPTH) {
            for (i in 0 until n.childCount) {
                if (budget[0] <= 0) break
                val c = try { n.getChild(i) } catch (_: Exception) { null } ?: continue
                kids += copy(c, depth + 1, budget)
            }
        }
        val actions = n.actionList
        val range = n.rangeInfo
        val roleDesc = try { n.extras?.getCharSequence("AccessibilityNodeInfo.roleDescription")?.toString() } catch (_: Exception) { null }
        val state = if (android.os.Build.VERSION.SDK_INT >= 30) n.stateDescription?.toString() else null
        return UiNode(
            cls = n.className?.toString() ?: "",
            text = n.text?.toString(),
            desc = n.contentDescription?.toString(),
            hint = n.hintText?.toString(),
            resId = n.viewIdResourceName,
            bounds = Box(r.left, r.top, r.right, r.bottom),
            clickable = n.isClickable,
            longClickable = n.isLongClickable,
            editable = n.isEditable,
            scrollable = n.isScrollable,
            canScrollFwd = actions.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD },
            canScrollBack = actions.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD },
            checkable = n.isCheckable,
            checked = n.isChecked,
            enabled = n.isEnabled,
            focused = n.isFocused,
            selected = n.isSelected,
            password = n.isPassword,
            visible = n.isVisibleToUser,
            stateDesc = state,
            roleDesc = roleDesc,
            rangeMin = range?.min,
            rangeMax = range?.max,
            rangeCur = range?.current,
            rangePercent = range?.type == AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT,
            canSetProgress = actions.any { it.id == android.R.id.accessibilityActionSetProgress },
            showingHint = n.isShowingHintText,
            children = kids,
            ref = n,
        )
    }
}
