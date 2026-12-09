package com.vayu.agent.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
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
 *
 * The cursor is a gradient arrow with a soft glow and a comet trail while it moves. Its sprites
 * are rendered once into bitmaps (blur is only available on software canvases), so a frame is a
 * few bitmap draws. Nothing animates while the AI is idle: the view sleeps until the next fade.
 */
class PointerView(ctx: Context) : View(ctx) {

    companion object {
        val CYAN = Color.parseColor("#46E1FF")
        val VIOLET = Color.parseColor("#8C7CFF")
        val ROSE = Color.parseColor("#FF6FB5")
        val AMBER = Color.parseColor("#FFC35C")
        val MINT = Color.parseColor("#4CF0B0")
        val ACCENT = VIOLET
        val DANGER = Color.parseColor("#FF5C69")
        val IRIS = intArrayOf(CYAN, VIOLET, ROSE, AMBER, CYAN)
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
    private var targetFrom = 0L
    private var targetUntil = 0L

    private sealed class Fx(val start: Long, val dur: Long) {
        class Ripple(val x: Float, val y: Float, s: Long) : Fx(s, 650)
        class Hold(val x: Float, val y: Float, s: Long, d: Long) : Fx(s, d + 450) { val hold = d }
        class Trail(val x1: Float, val y1: Float, val x2: Float, val y2: Float, s: Long, val draw: Long) : Fx(s, draw + 650)
        class Badge(val text: String, val x: Float, val y: Float, s: Long) : Fx(s, 2200)
    }
    private val fx = ArrayList<Fx>()
    private var anim: ValueAnimator? = null

    /** Recent cursor positions while gliding: the comet tail. */
    private val tailX = FloatArray(16)
    private val tailY = FloatArray(16)
    private val tailT = LongArray(16)
    private var tailN = 0

    // ------------------------------------------------------------------ sprites

    /** Arrow pointer, tip at (0,0), ~28dp tall. */
    private val arrow = Path().apply {
        val s = d * 1.1f
        moveTo(0f, 0f)
        lineTo(0f, 22.5f * s)
        lineTo(5.6f * s, 17.4f * s)
        lineTo(9.6f * s, 26f * s)
        lineTo(13.4f * s, 24.3f * s)
        lineTo(9.5f * s, 15.9f * s)
        lineTo(17f * s, 15.9f * s)
        close()
    }
    private val pad = 28 * d
    private val bounds = RectF().also { arrow.computeBounds(it, true) }
    private val sprite: Bitmap = renderSprite()
    private val glow: Bitmap = renderGlow()

    private fun newBitmap() = Bitmap.createBitmap(
        (bounds.width() + pad * 2).toInt() + 1, (bounds.height() + pad * 2).toInt() + 1, Bitmap.Config.ARGB_8888,
    )

    private fun renderSprite(): Bitmap {
        val b = newBitmap()
        val c = Canvas(b)
        c.translate(pad, pad)
        // Soft drop shadow, so the arrow reads on white pages and busy photos.
        c.save(); c.translate(1.2f * d, 2.2f * d)
        c.drawPath(arrow, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(120, 0, 0, 20); maskFilter = BlurMaskFilter(3 * d, BlurMaskFilter.Blur.NORMAL) })
        c.restore()
        c.drawPath(arrow, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, bounds.right, bounds.bottom, intArrayOf(CYAN, VIOLET, ROSE), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        })
        // Glassy highlight on the upper part.
        c.save(); c.clipPath(arrow)
        c.drawRect(0f, 0f, bounds.right, bounds.bottom * 0.42f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, bounds.bottom * 0.42f, Color.argb(110, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP)
        })
        c.restore()
        c.drawPath(arrow, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1.7f * d; strokeJoin = Paint.Join.ROUND; color = Color.WHITE
        })
        return b
    }

    private fun renderGlow(): Bitmap {
        val b = newBitmap()
        val c = Canvas(b)
        c.translate(pad, pad)
        // A wide violet halo (drawn twice: one blurred pass is too faint) and a tighter cyan core.
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { maskFilter = BlurMaskFilter(15 * d, BlurMaskFilter.Blur.NORMAL) }
        p.color = VIOLET; c.drawPath(arrow, p); c.drawPath(arrow, p)
        p.color = Color.argb(220, Color.red(CYAN), Color.green(CYAN), Color.blue(CYAN))
        p.maskFilter = BlurMaskFilter(6 * d, BlurMaskFilter.Blur.NORMAL)
        c.save(); c.translate(-2 * d, -2 * d); c.drawPath(arrow, p); c.restore()
        return b
    }

    // ------------------------------------------------------------------ paints

    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * d; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 12.5f * d; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val chipFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val chipRim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * d }
    private val trailGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 14 * d; strokeCap = Paint.Cap.ROUND }
    private val trailCore = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4 * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val sweepMatrix = Matrix()

    /** Four-point sparkle, unit size, centered. */
    private val star = Path().apply {
        moveTo(0f, -1f); quadTo(0.12f, -0.12f, 1f, 0f); quadTo(0.12f, 0.12f, 0f, 1f)
        quadTo(-0.12f, 0.12f, -1f, 0f); quadTo(-0.12f, -0.12f, 0f, -1f); close()
    }

    // ------------------------------------------------------------------ API

    fun glide(x: Float, y: Float, durationMs: Long, onEnd: () -> Unit) {
        anim?.cancel()
        lastActive = now()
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
                lastActive = now()
                pushTail(cursorX, cursorY)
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
        targetFrom = now()
        targetUntil = targetFrom + holdMs
        invalidate()
    }

    fun ripple(x: Float, y: Float) = add(Fx.Ripple(x, y, now()))
    fun hold(x: Float, y: Float, ms: Long) = add(Fx.Hold(x, y, now(), ms))
    fun trail(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long) = add(Fx.Trail(x1, y1, x2, y2, now(), ms))
    fun badge(t: String, x: Float, y: Float) = add(Fx.Badge(t.take(40), x, y, now()))
    fun pulse() { lastActive = now(); invalidate() }

    private fun add(f: Fx) { fx += f; lastActive = now(); invalidate() }
    private fun now() = SystemClock.uptimeMillis()

    private fun pushTail(x: Float, y: Float) {
        System.arraycopy(tailX, 0, tailX, 1, tailX.size - 1)
        System.arraycopy(tailY, 0, tailY, 1, tailY.size - 1)
        System.arraycopy(tailT, 0, tailT, 1, tailT.size - 1)
        tailX[0] = x; tailY[0] = y; tailT[0] = now()
        tailN = min(tailN + 1, tailX.size)
    }

    // ------------------------------------------------------------------ drawing

    override fun onDraw(canvas: Canvas) {
        if (suppressed) return
        getLocationOnScreen(origin)
        canvas.save()
        canvas.translate(-origin[0].toFloat(), -origin[1].toFloat())
        val t = now()
        var animating = anim?.isRunning == true || waiting

        target?.let { r ->
            if (t < targetUntil) { animating = true; drawTarget(canvas, r, t) } else target = null
        }

        val it = fx.iterator()
        while (it.hasNext()) {
            val f = it.next()
            val p = (t - f.start).toFloat() / f.dur
            if (p >= 1f) { it.remove(); continue }
            animating = true
            when (f) {
                is Fx.Ripple -> drawRipple(canvas, f, p)
                is Fx.Hold -> drawHold(canvas, f, t)
                is Fx.Trail -> drawTrail(canvas, f, t)
                is Fx.Badge -> {
                    val a = if (p > 0.8f) (1 - p) / 0.2f else 1f
                    drawChip(canvas, f.text, f.x, f.y, above = true, alpha = a, caret = true)
                }
            }
        }

        if (cursorX >= 0) {
            val idle = t - lastActive
            val alpha = when {
                waiting -> (0.55f + 0.45f * ((sin(t / 170.0) + 1) / 2)).toFloat()
                idle < 4000 -> 1f
                idle < 4800 -> 1f - 0.3f * (idle - 4000) / 800f
                idle < 60000 -> 0.7f
                else -> 0f
            }
            if (idle in 3600..4800) animating = true
            if (alpha > 0f) {
                drawTail(canvas, t)
                if (tailN > 0 && t - tailT[0] < 260) animating = true
                // The glow breathes for a moment after each action, then holds still.
                val busy = idle < 1500
                if (busy) animating = true
                val breath = if (busy || waiting) 0.75f + 0.25f * sin(t / 140.0).toFloat() else 0.6f
                bmpPaint.alpha = (alpha * breath * 255).toInt()
                canvas.drawBitmap(glow, cursorX - pad, cursorY - pad, bmpPaint)
                bmpPaint.alpha = (alpha * 255).toInt()
                canvas.drawBitmap(sprite, cursorX - pad, cursorY - pad, bmpPaint)
                // Small "VAYU" tag so recordings make clear who is acting.
                drawChip(canvas, "VAYU", cursorX + 17 * d, cursorY + 27 * d, above = false, small = true, alpha = alpha)
            }
        }
        canvas.restore()
        if (animating) postInvalidateOnAnimation()
        else if (cursorX >= 0) {
            // Idle: no frame loop. Wake up once for each fade step (dim at 4 s, hide at 60 s).
            val idle = t - lastActive
            val next = when { idle < 3600 -> 3600 - idle; idle < 60000 -> 60000 - idle; else -> -1L }
            if (next > 0) postInvalidateDelayed(next)
        }
    }

    private fun drawTail(c: Canvas, t: Long) {
        fill.shader = null
        for (i in tailN - 1 downTo 0) {
            val age = t - tailT[i]
            if (age > 260) continue
            val k = 1f - age / 260f
            fill.color = blend(ROSE, CYAN, k)
            fill.alpha = (k * k * 150).toInt()
            c.drawCircle(tailX[i] + 3 * d, tailY[i] + 6 * d, (2f + 5.5f * k) * d, fill)
        }
        fill.alpha = 255
    }

    private fun drawTarget(c: Canvas, r: RectF, t: Long) {
        val inP = ((t - targetFrom) / 180f).coerceIn(0f, 1f)
        val outP = ((targetUntil - t) / 250f).coerceIn(0f, 1f)
        val a = min(inP, outP)
        val grow = (1f - inP) * 6 * d
        val rr = RectF(r.left - grow, r.top - grow, r.right + grow, r.bottom + grow)
        val rad = min(14 * d, min(rr.width(), rr.height()) / 2)
        fill.shader = null
        fill.color = VIOLET; fill.alpha = (a * 40).toInt()
        c.drawRoundRect(rr, rad, rad, fill)
        ring.strokeWidth = 2.2f * d
        ring.shader = sweep(rr.centerX(), rr.centerY(), (t % 2400) / 2400f * 360f)
        ring.alpha = (a * 255).toInt()
        c.drawRoundRect(rr, rad, rad, ring)
        ring.shader = null
        targetLabel?.takeIf { it.isNotBlank() }?.let { drawChip(c, it, rr.left, rr.top - 6 * d, above = true, alpha = a) }
    }

    private fun drawRipple(c: Canvas, f: Fx.Ripple, p: Float) {
        val e = 1f - (1f - p) * (1f - p) // ease out
        val r = 9 * d + 34 * d * e
        fill.shader = null
        fill.color = VIOLET; fill.alpha = ((1 - p) * 70).toInt()
        c.drawCircle(f.x, f.y, r, fill)
        ring.strokeWidth = 2.6f * d * (1 - p * 0.6f)
        ring.shader = sweep(f.x, f.y, p * 220f)
        ring.alpha = ((1 - p) * 255).toInt()
        c.drawCircle(f.x, f.y, r, ring)
        ring.shader = null
        // Sparkles fly out and fade.
        for (i in 0 until 6) {
            val ang = (i * 60 + 18) * Math.PI / 180
            val dist = 14 * d + 40 * d * e
            val sx = f.x + (cos(ang) * dist).toFloat()
            val sy = f.y + (sin(ang) * dist).toFloat()
            val s = (4.5f - 3f * p) * d
            fill.color = if (i % 2 == 0) CYAN else ROSE
            fill.alpha = ((1 - p) * 230).toInt()
            c.save(); c.translate(sx, sy); c.scale(s, s); c.drawPath(star, fill); c.restore()
        }
        fill.alpha = 255
    }

    private fun drawHold(c: Canvas, f: Fx.Hold, t: Long) {
        val hp = min(1f, (t - f.start).toFloat() / f.hold)
        val r = 27 * d
        fill.shader = null
        fill.color = VIOLET; fill.alpha = (40 + 50 * hp).toInt()
        c.drawCircle(f.x, f.y, r * (0.6f + 0.4f * hp), fill)
        ring.strokeWidth = 3.2f * d
        ring.shader = sweep(f.x, f.y, -90f)
        ring.alpha = 255
        c.drawArc(RectF(f.x - r, f.y - r, f.x + r, f.y + r), -90f, 360f * hp, false, ring)
        if (hp >= 1f) {
            val q = ((t - f.start - f.hold).toFloat() / 450f).coerceIn(0f, 1f)
            ring.alpha = ((1 - q) * 255).toInt()
            c.drawCircle(f.x, f.y, r + 16 * d * q, ring)
        }
        ring.shader = null
    }

    private fun drawTrail(c: Canvas, f: Fx.Trail, t: Long) {
        val dp = min(1f, (t - f.start).toFloat() / f.draw)
        val fade = if (t - f.start > f.draw) 1f - (t - f.start - f.draw) / 650f else 1f
        val ex = f.x1 + (f.x2 - f.x1) * dp
        val ey = f.y1 + (f.y2 - f.y1) * dp
        val grad = LinearGradient(f.x1, f.y1, f.x2, f.y2, intArrayOf(CYAN, VIOLET, ROSE), null, Shader.TileMode.CLAMP)
        trailGlow.shader = grad; trailGlow.alpha = (fade * 70).toInt().coerceIn(0, 255)
        c.drawLine(f.x1, f.y1, ex, ey, trailGlow)
        trailCore.shader = grad; trailCore.alpha = (fade * 235).toInt().coerceIn(0, 255)
        c.drawLine(f.x1, f.y1, ex, ey, trailCore)
        val ang = atan2((f.y2 - f.y1).toDouble(), (f.x2 - f.x1).toDouble())
        val ah = 15 * d
        val head = Path().apply {
            moveTo((ex - ah * cos(ang - 0.5)).toFloat(), (ey - ah * sin(ang - 0.5)).toFloat())
            lineTo(ex, ey)
            lineTo((ex - ah * cos(ang + 0.5)).toFloat(), (ey - ah * sin(ang + 0.5)).toFloat())
        }
        c.drawPath(head, trailCore)
        trailGlow.shader = null; trailCore.shader = null
    }

    private fun sweep(cx: Float, cy: Float, rotate: Float): SweepGradient =
        SweepGradient(cx, cy, IRIS, null).also { sweepMatrix.setRotate(rotate, cx, cy); it.setLocalMatrix(sweepMatrix) }

    /** A small dark glass chip with an iridescent rim. */
    private fun drawChip(c: Canvas, s: String, x: Float, y: Float, above: Boolean, small: Boolean = false, alpha: Float = 1f, caret: Boolean = false) {
        val size = text.textSize
        if (small) text.textSize = 10f * d
        val padH = (if (small) 6 else 9) * d
        val h = text.textSize + (if (small) 8 else 11) * d
        val tw = text.measureText(s)
        val w = tw + padH * 2 + (if (caret) 5 * d else 0f)
        val top = if (above) y - h else y
        val left = x.coerceIn(4 * d, (width - w - 4 * d).coerceAtLeast(4 * d))
        val rect = RectF(left, top, left + w, top + h)
        chipFill.shader = LinearGradient(0f, top, 0f, top + h, Color.argb(225, 34, 40, 78), Color.argb(235, 12, 14, 34), Shader.TileMode.CLAMP)
        chipFill.alpha = (alpha * 255).toInt()
        c.drawRoundRect(rect, h / 2, h / 2, chipFill)
        chipRim.shader = LinearGradient(left, top, left + w, top + h, intArrayOf(CYAN, VIOLET, ROSE), null, Shader.TileMode.CLAMP)
        chipRim.alpha = (alpha * 230).toInt()
        c.drawRoundRect(rect, h / 2, h / 2, chipRim)
        text.alpha = (alpha * 255).toInt()
        c.drawText(s, left + padH, top + h / 2 + text.textSize / 2.9f, text)
        if (caret) {
            // A text cursor after what is being typed.
            val cx = left + padH + tw + 3 * d
            fill.shader = null; fill.color = CYAN; fill.alpha = (alpha * 255).toInt()
            c.drawRoundRect(RectF(cx, top + h * 0.24f, cx + 1.8f * d, top + h * 0.76f), d, d, fill)
            fill.alpha = 255
        }
        text.alpha = 255
        text.textSize = size
    }

    private fun blend(a: Int, b: Int, k: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * k).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * k).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).toInt(),
    )
}
