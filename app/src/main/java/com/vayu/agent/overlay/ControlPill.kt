package com.vayu.agent.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.vayu.agent.core.Control

/** Touchable status pill: what the AI is doing + Take over / Resume / STOP, and the ask_user prompt. */
class ControlPill(ctx: Context) : LinearLayout(ctx) {
    private val d = resources.displayMetrics.density

    private val dot = View(ctx)
    private val status = TextView(ctx)
    val takeOver = button("✋ Take over", Color.parseColor("#33FFFFFF"))
    val stop = button("■ STOP", Color.parseColor("#EF4444"))

    private val askRow = LinearLayout(ctx)
    private val askText = TextView(ctx)
    val done = button("✓ Done", Color.parseColor("#22C55E"))
    val cant = button("✕ Can't", Color.parseColor("#33FFFFFF"))

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = 18 * d
            setColor(Color.parseColor("#EE16131F"))
            setStroke((1.2f * d).toInt(), Color.parseColor("#668B5CF6"))
        }
        setPadding((10 * d).toInt(), (3 * d).toInt(), (4 * d).toInt(), (3 * d).toInt())
        elevation = 8 * d

        val row = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        dot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(PointerView.ACCENT) }
        row.addView(dot, LayoutParams((9 * d).toInt(), (9 * d).toInt()).apply { marginEnd = (8 * d).toInt() })
        status.apply {
            setTextColor(Color.WHITE); textSize = 12f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            maxWidth = (resources.displayMetrics.widthPixels * 0.48f).toInt()
        }
        row.addView(status, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = (8 * d).toInt() })
        row.addView(takeOver, btnParams())
        row.addView(stop, btnParams())
        addView(row)

        askRow.apply { orientation = VERTICAL; visibility = GONE; setPadding(0, (8 * d).toInt(), 0, (2 * d).toInt()) }
        askText.apply {
            setTextColor(Color.WHITE); textSize = 14f; typeface = Typeface.DEFAULT_BOLD
            maxWidth = (resources.displayMetrics.widthPixels * 0.82f).toInt()
        }
        askRow.addView(askText)
        val askBtns = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.END; setPadding(0, (8 * d).toInt(), 0, 0) }
        askBtns.addView(cant, btnParams()); askBtns.addView(done, btnParams())
        askRow.addView(askBtns)
        addView(askRow)
    }

    fun render(control: Control, text: String, ask: String?) {
        status.text = text
        val c = when (control) {
            Control.ACTIVE -> PointerView.ACCENT
            Control.PAUSED, Control.HANDOFF -> Color.parseColor("#F59E0B")
            Control.STOPPED, Control.KILLED -> Color.parseColor("#EF4444")
        }
        (dot.background as GradientDrawable).setColor(c)
        takeOver.text = if (control == Control.PAUSED || control == Control.STOPPED) "▶ Resume" else "✋ Take over"
        stop.visibility = if (control == Control.STOPPED) GONE else VISIBLE
        takeOver.visibility = if (control == Control.HANDOFF) GONE else VISIBLE
        askRow.visibility = if (ask != null) VISIBLE else GONE
        askText.text = ask?.let { "VAYU needs you: $it" } ?: ""
    }

    private fun button(label: String, bg: Int) = TextView(context).apply {
        text = label; setTextColor(Color.WHITE); textSize = 12f; typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding((11 * d).toInt(), (4 * d).toInt(), (11 * d).toInt(), (4 * d).toInt())
        background = GradientDrawable().apply { cornerRadius = 18 * d; setColor(bg) }
        isClickable = true
    }

    private fun btnParams() = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = (6 * d).toInt() }
}
