package com.vayu.agent.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.vayu.agent.core.Control

/**
 * Touchable status pill: what the AI is doing + Take over / Resume / STOP, and the ask_user prompt.
 * Dark glass (it floats over any app, so it cannot see or bend what is under it on Android 11):
 * translucent body, top sheen, bright specular rim and an iridescent inner edge.
 */
class ControlPill(ctx: Context) : LinearLayout(ctx) {
    private val d = resources.displayMetrics.density

    private val dot = GlowDot(ctx)
    private val status = TextView(ctx)
    val takeOver = button("Take over", Chip.GLASS)
    val stop = button("STOP", Chip.RED)

    private val askRow = LinearLayout(ctx)
    private val askText = TextView(ctx)
    val done = button("Done", Chip.MINT)
    val cant = button("I can't", Chip.GLASS)

    init {
        orientation = VERTICAL
        background = GlassBg(d, 20 * d)
        setPadding((12 * d).toInt(), (5 * d).toInt(), (5 * d).toInt(), (5 * d).toInt())
        elevation = 10 * d

        val row = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(dot, LayoutParams((16 * d).toInt(), (16 * d).toInt()).apply { marginEnd = (6 * d).toInt() })
        status.apply {
            setTextColor(Color.WHITE); textSize = 12.5f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxWidth = (resources.displayMetrics.widthPixels * 0.46f).toInt()
        }
        row.addView(status, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = (8 * d).toInt() })
        row.addView(takeOver, btnParams())
        row.addView(stop, btnParams())
        addView(row)

        askRow.apply { orientation = VERTICAL; visibility = GONE; setPadding((4 * d).toInt(), (10 * d).toInt(), 0, (2 * d).toInt()) }
        askText.apply {
            setTextColor(Color.WHITE); textSize = 15f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxWidth = (resources.displayMetrics.widthPixels * 0.82f).toInt()
        }
        askRow.addView(askText)
        val askBtns = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.END; setPadding(0, (10 * d).toInt(), 0, 0) }
        askBtns.addView(cant, btnParams()); askBtns.addView(done, btnParams())
        askRow.addView(askBtns)
        addView(askRow)
    }

    private var lastText: String? = null

    fun render(control: Control, text: String, ask: String?) {
        if (text != lastText) { lastText = text; status.text = text; dot.flash() }
        dot.color = when (control) {
            Control.ACTIVE -> PointerView.CYAN
            Control.PAUSED, Control.HANDOFF -> PointerView.AMBER
            Control.STOPPED, Control.KILLED -> PointerView.DANGER
        }
        takeOver.text = if (control == Control.PAUSED || control == Control.STOPPED) "Resume" else "Take over"
        stop.visibility = if (control == Control.STOPPED) GONE else VISIBLE
        takeOver.visibility = if (control == Control.HANDOFF) GONE else VISIBLE
        askRow.visibility = if (ask != null) VISIBLE else GONE
        askText.text = ask?.let { "VAYU needs you: $it" } ?: ""
    }

    private enum class Chip { GLASS, RED, MINT }

    private fun button(label: String, kind: Chip) = TextView(context).apply {
        text = label; setTextColor(Color.WHITE); textSize = 12.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding((13 * d).toInt(), (6 * d).toInt(), (13 * d).toInt(), (6 * d).toInt())
        background = ChipBg(d, kind)
        isClickable = true
    }

    private fun btnParams() = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = (6 * d).toInt() }

    /** The pill's dark glass body. */
    private class GlassBg(private val d: Float, private val radius: Float) : Drawable() {
        private val body = Paint(Paint.ANTI_ALIAS_FLAG)
        private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.3f * d }
        private val iris = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * d; alpha = 110 }
        private val r = RectF()

        override fun onBoundsChange(b: Rect) {
            r.set(b)
            body.shader = LinearGradient(0f, r.top, 0f, r.bottom, Color.argb(222, 30, 36, 76), Color.argb(236, 9, 11, 30), Shader.TileMode.CLAMP)
            sheen.shader = LinearGradient(0f, r.top, 0f, r.top + r.height() * 0.55f, Color.argb(56, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP)
            rim.shader = LinearGradient(r.left, r.top, r.right, r.bottom,
                intArrayOf(Color.argb(210, 255, 255, 255), Color.argb(30, 255, 255, 255), Color.argb(120, 255, 255, 255)), null, Shader.TileMode.CLAMP)
            iris.shader = SweepGradient(r.centerX(), r.centerY(), PointerView.IRIS, null)
        }

        override fun draw(c: Canvas) {
            val rad = minOf(radius, r.height() / 2)
            c.drawRoundRect(r, rad, rad, body)
            c.drawRoundRect(r, rad, rad, sheen)
            val h = rim.strokeWidth / 2
            c.drawRoundRect(RectF(r.left + h, r.top + h, r.right - h, r.bottom - h), rad, rad, rim)
            val i = 2.2f * d
            c.drawRoundRect(RectF(r.left + i, r.top + i, r.right - i, r.bottom - i), rad - i, rad - i, iris)
        }

        override fun getOutline(outline: Outline) { outline.setRoundRect(bounds, minOf(radius, bounds.height() / 2f)) }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** Capsule button: glass, red or mint, with a sheen and a light rim. */
    private class ChipBg(private val d: Float, private val kind: Chip) : Drawable() {
        private val body = Paint(Paint.ANTI_ALIAS_FLAG)
        private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * d }
        private val r = RectF()

        override fun onBoundsChange(b: Rect) {
            r.set(b)
            val (top, bottom) = when (kind) {
                Chip.GLASS -> Color.argb(70, 255, 255, 255) to Color.argb(28, 255, 255, 255)
                Chip.RED -> Color.parseColor("#FF6B77") to Color.parseColor("#D92D3A")
                Chip.MINT -> Color.parseColor("#5CF5BE") to Color.parseColor("#1FAE7C")
            }
            body.shader = LinearGradient(0f, r.top, 0f, r.bottom, top, bottom, Shader.TileMode.CLAMP)
            sheen.shader = LinearGradient(0f, r.top, 0f, r.centerY(), Color.argb(70, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP)
            rim.color = Color.argb(if (kind == Chip.GLASS) 110 else 90, 255, 255, 255)
        }

        override fun draw(c: Canvas) {
            val rad = r.height() / 2
            c.drawRoundRect(r, rad, rad, body)
            c.drawRoundRect(r, rad, rad, sheen)
            val h = rim.strokeWidth / 2
            c.drawRoundRect(RectF(r.left + h, r.top + h, r.right - h, r.bottom - h), rad, rad, rim)
        }

        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** Status light with a soft halo; flares briefly when the AI's status changes. */
    private class GlowDot(ctx: Context) : View(ctx) {
        var color = PointerView.CYAN
            set(v) { if (field != v) { field = v; invalidate() } }
        private var flare = 0f
        private var anim: ValueAnimator? = null
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)

        fun flash() {
            anim?.cancel()
            anim = ValueAnimator.ofFloat(1f, 0f).apply {
                duration = 700
                addUpdateListener { flare = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        override fun onDraw(c: Canvas) {
            val cx = width / 2f; val cy = height / 2f
            val halo = width / 2f
            val a = (90 + 120 * flare).toInt()
            p.shader = RadialGradient(cx, cy, halo, Color.argb(a, Color.red(color), Color.green(color), Color.blue(color)), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, halo, p)
            p.shader = null
            p.color = color
            c.drawCircle(cx, cy, width * (0.2f + 0.05f * flare), p)
            p.color = Color.argb(200, 255, 255, 255)
            c.drawCircle(cx - width * 0.06f, cy - width * 0.06f, width * 0.07f, p)
        }
    }
}
