package com.vayu.agent.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Full-screen, untouchable drawing layer: the AI's cursor and what it is about to do.
 * Coordinates are screen pixels (same space as gestures).
 */
class PointerView(ctx: Context) : View(ctx) {

    companion object {
        val ACCENT = Color.parseColor("#8B5CF6")
        val ACCENT_SOFT = Color.parseColor("#338B5CF6")
        val DANGER = Color.parseColor("#EF4444")
    }

    private val d = resources.displayMetrics.density
    private val origin = IntArray(2)

    var cursorX = -1f; private set
    var cursorY = -1f; private set
    private var lastActive = 0L
    var waiting = false
        set(v) { field = v; invalidate() }
    /** Draw nothing (screenshots). Window visibility alone did not hide it on Android 11. */
    var suppressed = false
        set(v) { field = v; invalidate() }

    private var target: RectF? = null
    private var targetLabel: String? = null
    private var targetUntil = 0L

    private sealed class Fx(val start: Long, val dur: Long) {
        class Ripple(val x: Float, val y: Float, s: Long) : Fx(s, 520)
        class Hold(val x: Float, val y: Float, s: Long, d: Long) : Fx(s, d + 400) { val hold = d }
        class Trail(val x1: Float, val y1: Float, val x2: Float, val y2: Float, s: Long, val draw: Long) : Fx(s, draw + 700)
        class Badge(val text: String, val x: Float, val y: Float, s: Long) : Fx(s, 2200)
    }
    private val fx = ArrayList<Fx>()
    private var anim: ValueAnimator? = null

    private val cursorFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ACCENT; style = Paint.Style.FILL
        setShadowLayer(4 * d, 0f, 2 * d, Color.argb(110, 0, 0, 0))
    }
    private val cursorStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 2.2f * d; strokeJoin = Paint.Join.ROUND
    }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * d; color = ACCENT }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val boxStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * d; color = ACCENT }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 12.5f * d; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT; style = Paint.Style.FILL }
    private val trail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 5 * d; strokeCap = Paint.Cap.ROUND; color = ACCENT
    }

    /** Classic arrow pointer, tip at (0,0), ~26dp tall. */
    private val arrow = Path().apply {
        val s = d * 1.05f
        moveTo(0f, 0f)
        lineTo(0f, 24 * s)
        lineTo(6.5f * s, 18.5f * s)
        lineTo(10.5f * s, 27.5f * s)
        lineTo(14.5f * s, 25.8f * s)
        lineTo(10.6f * s, 17f * s)
        lineTo(18.5f * s, 17f * s)
        close()
    }

    init { setLayerType(LAYER_TYPE_HARDWARE, null) }

    fun glide(x: Float, y: Float, durationMs: Long, onEnd: () -> Unit) {
        anim?.cancel()
        lastActive = SystemClock.uptimeMillis()
        if (cursorX < 0 || durationMs <= 0) {
            // First appearance: start just below-right of the target so the motion is visible.
            if (cursorX < 0) { cursorX = x + 120 * d; cursorY = y + 160 * d }
            if (durationMs <= 0) { cursorX = x; cursorY = y; invalidate(); onEnd(); return }
        }
        val sx = cursorX; val sy = cursorY
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                val t = it.animatedValue as Float
                cursorX = sx + (x - sx) * t
                cursorY = sy + (y - sy) * t
                lastActive = SystemClock.uptimeMillis()
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true; onEnd() }
                override fun onAnimationEnd(animation: android.animation.Animator) { if (!cancelled) onEnd() }
            })
            start()
        }
    }

    fun highlight(box: RectF?, label: String?, holdMs: Long = 1400) {
        target = box; targetLabel = label?.take(32)
        targetUntil = SystemClock.uptimeMillis() + holdMs
        invalidate()
    }

    fun ripple(x: Float, y: Float) = add(Fx.Ripple(x, y, now()))
    fun hold(x: Float, y: Float, ms: Long) = add(Fx.Hold(x, y, now(), ms))
    fun trail(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long) = add(Fx.Trail(x1, y1, x2, y2, now(), ms))
    fun badge(t: String, x: Float, y: Float) = add(Fx.Badge(t.take(40), x, y, now()))
    fun pulse() { lastActive = now(); invalidate() }

    private fun add(f: Fx) { fx += f; lastActive = now(); invalidate() }
    private fun now() = SystemClock.uptimeMillis()

    override fun onDraw(canvas: Canvas) {
        if (suppressed) return
        getLocationOnScreen(origin)
        canvas.save()
        canvas.translate(-origin[0].toFloat(), -origin[1].toFloat())
        val t = now()
        var animating = anim?.isRunning == true || waiting

        // Target box + label.
        target?.let { r ->
            if (t < targetUntil) {
                animating = true
                fill.color = ACCENT_SOFT
                canvas.drawRoundRect(r, 10 * d, 10 * d, fill)
                canvas.drawRoundRect(r, 10 * d, 10 * d, boxStroke)
                targetLabel?.takeIf { it.isNotBlank() }?.let { drawChip(canvas, it, r.left, r.top - 6 * d, above = true) }
            } else { target = null }
        }

        val it = fx.iterator()
        while (it.hasNext()) {
            val f = it.next()
            val p = (t - f.start).toFloat() / f.dur
            if (p >= 1f) { it.remove(); continue }
            animating = true
            when (f) {
                is Fx.Ripple -> {
                    ring.color = ACCENT
                    ring.alpha = ((1 - p) * 255).toInt()
                    canvas.drawCircle(f.x, f.y, 10 * d + 30 * d * p, ring)
                    fill.color = ACCENT; fill.alpha = ((1 - p) * 90).toInt()
                    canvas.drawCircle(f.x, f.y, 10 * d + 30 * d * p, fill)
                }
                is Fx.Hold -> {
                    val hp = min(1f, (t - f.start).toFloat() / f.hold)
                    ring.color = ACCENT; ring.alpha = 255
                    val r = 26 * d
                    canvas.drawArc(RectF(f.x - r, f.y - r, f.x + r, f.y + r), -90f, 360f * hp, false, ring)
                    if (hp >= 1f) {
                        val q = ((t - f.start - f.hold).toFloat() / 400f).coerceIn(0f, 1f)
                        ring.alpha = ((1 - q) * 255).toInt()
                        canvas.drawCircle(f.x, f.y, r + 14 * d * q, ring)
                    }
                }
                is Fx.Trail -> {
                    val dp = min(1f, (t - f.start).toFloat() / f.draw)
                    val fade = if (t - f.start > f.draw) 1f - (t - f.start - f.draw) / 700f else 1f
                    val ex = f.x1 + (f.x2 - f.x1) * dp
                    val ey = f.y1 + (f.y2 - f.y1) * dp
                    trail.alpha = (fade * 200).toInt().coerceIn(0, 255)
                    canvas.drawLine(f.x1, f.y1, ex, ey, trail)
                    val ang = atan2((f.y2 - f.y1).toDouble(), (f.x2 - f.x1).toDouble())
                    val ah = 16 * d
                    val path = Path().apply {
                        moveTo(ex, ey)
                        lineTo((ex - ah * cos(ang - 0.5)).toFloat(), (ey - ah * sin(ang - 0.5)).toFloat())
                        moveTo(ex, ey)
                        lineTo((ex - ah * cos(ang + 0.5)).toFloat(), (ey - ah * sin(ang + 0.5)).toFloat())
                    }
                    canvas.drawPath(path, trail)
                }
                is Fx.Badge -> {
                    val a = if (p > 0.8f) (1 - p) / 0.2f else 1f
                    chip.alpha = (a * 255).toInt(); text.alpha = chip.alpha
                    drawChip(canvas, "⌨ " + f.text, f.x, f.y, above = true)
                    chip.alpha = 255; text.alpha = 255
                }
            }
        }

        // Cursor.
        if (cursorX >= 0) {
            val idle = t - lastActive
            val alpha = when {
                waiting -> (0.55f + 0.45f * ((sin(t / 160.0) + 1) / 2)).toFloat()
                idle < 4000 -> 1f
                idle < 60000 -> 0.55f
                else -> 0f
            }
            if (idle in 3600..4400) animating = true
            if (alpha > 0f) {
                canvas.save()
                canvas.translate(cursorX, cursorY)
                cursorFill.alpha = (alpha * 255).toInt(); cursorStroke.alpha = cursorFill.alpha
                canvas.drawPath(arrow, cursorFill)
                canvas.drawPath(arrow, cursorStroke)
                // Small "VAYU" tag so recordings make clear who is acting.
                chip.alpha = cursorFill.alpha; text.alpha = cursorFill.alpha
                drawChip(canvas, "VAYU", 16 * d, 26 * d, above = false, small = true)
                chip.alpha = 255; text.alpha = 255
                canvas.restore()
            }
        }
        canvas.restore()
        if (animating) postInvalidateOnAnimation()
        else if (cursorX >= 0 && t - lastActive < 61000) postInvalidateDelayed(500)
    }

    private fun drawChip(c: Canvas, s: String, x: Float, y: Float, above: Boolean, small: Boolean = false) {
        val size = text.textSize
        if (small) text.textSize = 10f * d
        val padH = (if (small) 6 else 8) * d
        val h = text.textSize + (if (small) 7 else 10) * d
        val w = text.measureText(s) + padH * 2
        val top = if (above) y - h else y
        val left = x.coerceIn(4 * d, width - w - 4 * d)
        c.drawRoundRect(RectF(left, top, left + w, top + h), h / 2, h / 2, chip)
        c.drawText(s, left + padH, top + h / 2 + text.textSize / 2.9f, text)
        text.textSize = size
    }
}
