package com.vayu.agent.overlay

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.vayu.agent.R
import com.vayu.agent.core.Control

/**
 * Touchable status pill: what the AI is doing + Take over / Resume / STOP, and the ask_user prompt.
 * Flat paper and ink like the app: plain shapes, no gradients, nothing that animates.
 */
class ControlPill(ctx: Context) : LinearLayout(ctx) {
    private val d = resources.displayMetrics.density
    private fun dp(v: Float) = (v * d).toInt()

    private val face = ImageView(ctx).apply { setImageResource(R.drawable.aurora_logo) }
    private val dot = View(ctx)
    private val status = TextView(ctx)
    val takeOver = button("Take over", Kind.OUTLINE)
    val stop = button("STOP", Kind.INK)

    private val askRow = LinearLayout(ctx)
    private val askText = TextView(ctx)
    val done = button("Done", Kind.SUN)
    val cant = button("I can't", Kind.OUTLINE)

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply { cornerRadius = dp(22f).toFloat(); setColor(Pal.PAPER); setStroke(dp(2f), Pal.INK) }
        setPadding(dp(8f), dp(5f), dp(5f), dp(5f))
        elevation = 6 * d

        val row = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(face, LayoutParams(dp(26f), dp(24f)).apply { marginEnd = dp(4f) })
        dot.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Pal.SUN); setStroke(dp(1.5f), Pal.INK) }
        row.addView(dot, LayoutParams(dp(9f), dp(9f)).apply { marginEnd = dp(7f) })
        status.apply {
            setTextColor(Pal.INK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxWidth = (resources.displayMetrics.widthPixels * 0.42f).toInt()
        }
        row.addView(status, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8f) })
        row.addView(takeOver, btnParams())
        row.addView(stop, btnParams())
        addView(row)

        askRow.apply { orientation = VERTICAL; visibility = GONE; setPadding(dp(4f), dp(10f), 0, dp(2f)) }
        askText.apply {
            setTextColor(Pal.INK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxWidth = (resources.displayMetrics.widthPixels * 0.82f).toInt()
        }
        askRow.addView(askText)
        val askBtns = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.END; setPadding(0, dp(10f), 0, 0) }
        askBtns.addView(cant, btnParams()); askBtns.addView(done, btnParams())
        askRow.addView(askBtns)
        addView(askRow)
    }

    private var last: List<Any?>? = null

    fun render(control: Control, text: String, ask: String?) {
        val key = listOf(control, text, ask, com.vayu.agent.live.LiveStream.on.value)
        if (key == last) return
        last = key
        // Live mode: the user must always see that the screen is being streamed.
        status.text = if (com.vayu.agent.live.LiveStream.on.value && control == Control.ACTIVE) "● Live · $text" else text
        (dot.background as GradientDrawable).setColor(
            when (control) {
                Control.ACTIVE -> Pal.SUN
                Control.PAUSED, Control.HANDOFF -> Pal.PAPER
                Control.STOPPED, Control.KILLED -> Pal.RED
            },
        )
        takeOver.text = if (control == Control.PAUSED || control == Control.STOPPED) "Resume" else "Take over"
        stop.visibility = if (control == Control.STOPPED) GONE else VISIBLE
        takeOver.visibility = if (control == Control.HANDOFF) GONE else VISIBLE
        askRow.visibility = if (ask != null) VISIBLE else GONE
        askText.text = ask?.let { "VAYU needs you: $it" } ?: ""
    }

    private enum class Kind { OUTLINE, INK, SUN }

    private fun button(label: String, kind: Kind) = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(13f), dp(6f), dp(13f), dp(6f))
        setTextColor(if (kind == Kind.INK) Pal.PAPER else Pal.INK)
        background = GradientDrawable().apply {
            cornerRadius = dp(16f).toFloat()
            setColor(when (kind) { Kind.OUTLINE -> Pal.PAPER; Kind.INK -> Pal.INK; Kind.SUN -> Pal.SUN })
            setStroke(dp(1.8f), Pal.INK)
        }
        isClickable = true
    }

    private fun btnParams() = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6f) }
}
