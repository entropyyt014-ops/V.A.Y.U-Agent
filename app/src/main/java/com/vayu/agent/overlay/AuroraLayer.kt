package com.vayu.agent.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.vayu.agent.R
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/** Colors for everything VAYU draws over other apps (same as the app's theme). */
internal object Pal {
    const val INK = 0xFF1A1A1A.toInt()
    const val PAPER = 0xFFFFFFFF.toInt()
    const val SUN = 0xFFFFD84D.toInt()
    const val SUN_SOFT = 0x55FFD84D
    const val RED = 0xFFE5484D.toInt()
    const val MUTED = 0xFF6E6A62.toInt()
}

/**
 * Full-screen, untouchable layer with Aurora, the bot that is VAYU's hand, and the marks it leaves
 * (target outline, tap ripple, hold ring, swipe streak).
 *
 * Built for slow phones. Every motion is a change of a view's translation, rotation, scale or
 * alpha: the GPU moves pictures it already has, nothing is redrawn or laid out per frame. The
 * bot's art is a vector the system rasterizes once. The only view that redraws while animating is
 * the small hold ring during a long press. Between actions nothing runs, and after a few idle
 * seconds [Overlay] hides the whole layer so the phone has no extra full-screen layer to compose.
 */
internal class AuroraLayer(ctx: Context) : FrameLayout(ctx) {
    private val d = resources.displayMetrics.density
    private fun dp(v: Float) = v * d

    /** Layer size; before its first layout (it starts hidden) the screen's size stands in. */
    private val w get() = if (width > 0) width.toFloat() else resources.displayMetrics.widthPixels.toFloat()
    private val h get() = if (height > 0) height.toFloat() else resources.displayMetrics.heightPixels.toFloat()

    /** Bot size; the pointing finger's tip (the hotspot) sits at 113/120 of it on both axes. */
    private val size = dp(78f)
    private val hot = size * 113f / 120f

    // ---------------------------------------------------------------- views

    private val target = View(ctx).apply {
        background = GradientDrawable().apply {
            cornerRadius = dp(12f); setColor(Pal.SUN_SOFT); setStroke(dp(2.5f).toInt(), Pal.INK)
        }
        alpha = 0f
    }

    private val ripple = View(ctx).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL; setColor(Pal.SUN_SOFT); setStroke(dp(3f).toInt(), Pal.INK)
        }
        alpha = 0f
    }

    private val ring = HoldRing(ctx).apply { alpha = 0f }

    private val streak = View(ctx).apply {
        background = GradientDrawable().apply { cornerRadius = dp(5f); setColor(Pal.SUN); setStroke(dp(2f).toInt(), Pal.INK) }
        pivotX = 0f
        alpha = 0f
    }

    private val body = ImageView(ctx).apply { setImageResource(R.drawable.aurora_point) }
    private val eyes = ImageView(ctx).apply {
        setImageResource(R.drawable.aurora_eyes)
        // Blink and glance around the eyes' own center (52.5 of 120 down the art).
        pivotX = size / 2f
        pivotY = size * 52.5f / 120f
    }
    private val sprite = FrameLayout(ctx).apply {
        addView(body, LayoutParams(size.toInt(), size.toInt()))
        addView(eyes, LayoutParams(size.toInt(), size.toInt()))
        pivotX = hot
        pivotY = hot
        alpha = 0f
    }

    private val caption = TextView(ctx).apply {
        setTextColor(Pal.INK)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = (resources.displayMetrics.widthPixels * 0.55f).toInt()
        setPadding(dp(10f).toInt(), dp(5f).toInt(), dp(10f).toInt(), dp(6f).toInt())
        background = GradientDrawable().apply { cornerRadius = dp(10f); setColor(Pal.PAPER); setStroke(dp(2f).toInt(), Pal.INK) }
        rotation = -3f
        alpha = 0f
    }

    init {
        clipChildren = false
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        addView(target, LayoutParams(1, 1))
        addView(ripple, LayoutParams(dp(64f).toInt(), dp(64f).toInt()))
        addView(ring, LayoutParams(dp(64f).toInt(), dp(64f).toInt()))
        addView(streak, LayoutParams(1, dp(10f).toInt()))
        addView(sprite, LayoutParams(size.toInt(), size.toInt()))
        addView(caption, LayoutParams(wrap, wrap, Gravity.TOP or Gravity.START))
    }

    // ---------------------------------------------------------------- state

    /** Hotspot position in this layer's coordinates; NaN until the bot first appears. */
    private var hx = Float.NaN
    private var hy = Float.NaN
    private var mirrored = false
    /** -1 while the bot faces left (mirrored), so scale animations keep the mirror. */
    private val facing get() = if (mirrored) -1f else 1f
    private val ease = DecelerateInterpolator()

    /**
     * animate() with this view's leftovers cleared: a ViewPropertyAnimator keeps the last start
     * delay and interpolator it was given, which would leak into the next, unrelated animation.
     */
    private fun View.anim() = animate().setStartDelay(0).setInterpolator(ease)
    private var glideAnim: ValueAnimator? = null
    private var captionShownAt = 0L
    val placed get() = !hx.isNaN()

    // ---------------------------------------------------------------- the bot

    /** Moves the bot so its fingertip lands on (x, y) (layer coordinates); [onEnd] runs on arrival. */
    fun glide(x: Float, y: Float, ms: Long, onEnd: () -> Unit) {
        glideAnim?.cancel()
        if (!placed) {
            // First appearance: run in from the nearest side edge at the target's height.
            val fromRight = x > w / 2f
            hx = if (fromRight) w + size * 0.2f else -size * 0.2f
            hy = y + dp(40f)
            setMirrored(x < size)
            place(hx, hy)
            sprite.anim().alpha(1f).setDuration(120).start()
        } else if (sprite.alpha < 1f) {
            sprite.anim().alpha(1f).setDuration(120).start()
        }
        setMirrored(x < size)
        if (ms <= 0) {
            hx = x; hy = y; place(x, y); sprite.rotation = 0f; onEnd(); return
        }
        val sx = hx; val sy = hy
        val dx = x - sx; val dy = y - sy
        val dist = hypot(dx, dy)
        // A little hop on the way and a lean into the direction of travel: reads as running.
        val hop = (dist * 0.12f).coerceIn(dp(4f), dp(26f))
        val lean = (dx / dp(18f)).coerceIn(-11f, 11f)
        eyes.anim().translationX(if (abs(dx) < dp(8f)) 0f else if (dx > 0) dp(2.2f) else -dp(2.2f))
            .translationY(if (dy > dp(40f)) dp(1.6f) else if (dy < -dp(40f)) -dp(1.2f) else 0f)
            .setDuration(110).start()
        glideAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            interpolator = PathInterpolator(0.33f, 0f, 0.15f, 1f)
            addUpdateListener {
                val f = it.animatedValue as Float
                val arc = sin(PI * f).toFloat()
                hx = sx + dx * f
                hy = sy + dy * f
                place(hx, hy - hop * arc)
                sprite.rotation = lean * arc
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true; onEnd() }
                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled) return
                    hx = x; hy = y
                    place(x, y)
                    sprite.rotation = 0f
                    // Land with a small squash.
                    sprite.scaleY = 0.92f; sprite.scaleX = 1.05f * facing
                    sprite.anim().scaleX(facing).scaleY(1f).setInterpolator(OvershootInterpolator(3f)).setDuration(180).start()
                    onEnd()
                }
            })
            start()
        }
    }

    private fun setMirrored(m: Boolean) {
        if (m == mirrored) return
        mirrored = m
        sprite.scaleX = if (m) -1f else 1f
        sprite.pivotX = if (m) size - hot else hot
    }

    /** Puts the fingertip at (x, y): only translations change. */
    private fun place(x: Float, y: Float) {
        val hotX = if (mirrored) size - hot else hot
        sprite.translationX = x - hotX
        sprite.translationY = y - hot
        placeCaption()
    }

    private fun placeCaption() {
        val cw = caption.measuredWidth
        val ch = caption.measuredHeight
        val left = sprite.translationX
        val top = sprite.translationY
        // Beside the bot's head, on the side with room.
        val right = left + size + dp(2f)
        val toRight = right + cw < w - dp(6f)
        caption.translationX = if (toRight) right else (left - cw - dp(2f)).coerceAtLeast(dp(6f))
        caption.translationY = (top + size * 0.18f - ch / 2f).coerceAtLeast(dp(4f))
    }

    /** Shows [text] in the bubble beside the bot (e.g. "Tapping “Send”"). Empty hides it. */
    fun say(text: String?) {
        if (text.isNullOrBlank()) { quiet(); return }
        if (caption.text != text) {
            caption.text = text
            // Measure now so the bubble can be placed this frame (it lays out once, not per frame).
            caption.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        }
        captionShownAt = SystemClock.uptimeMillis()
        placeCaption()
        if (caption.alpha < 1f) caption.anim().alpha(1f).setDuration(120).start()
    }

    fun quiet() {
        caption.anim().alpha(0f).setDuration(160).start()
    }

    /** Eyes glance left, right, back: the bot is reading the screen. */
    fun look() {
        if (!placed) {
            glide(w * 0.8f, h * 0.62f, 0) { }
            sprite.alpha = 0f
            sprite.anim().alpha(1f).setDuration(160).start()
        }
        val g = dp(2.6f)
        eyes.anim().translationX(-g).setDuration(140).withEndAction {
            eyes.anim().translationX(g).setDuration(220).withEndAction {
                eyes.anim().translationX(0f).setDuration(140).start()
            }.start()
        }.start()
    }

    fun blink() {
        if (sprite.alpha < 0.5f) return
        eyes.anim().scaleY(0.12f).setDuration(70).withEndAction {
            eyes.anim().scaleY(1f).setDuration(110).start()
        }.start()
    }

    /** A random wait before the next blink while the bot is on screen. */
    fun nextBlinkMs() = 2600L + Random.nextLong(2600)

    /** The bot fades and forgets its position (it runs back in next time). */
    fun leave(onEnd: () -> Unit) {
        glideAnim?.cancel()
        caption.anim().alpha(0f).setDuration(150).start()
        target.anim().alpha(0f).setDuration(150).start()
        sprite.anim().alpha(0f).setDuration(220).withEndAction {
            hx = Float.NaN; hy = Float.NaN
            onEnd()
        }.start()
    }

    // ---------------------------------------------------------------- marks

    fun outline(box: RectF, holdMs: Long) {
        val pad = dp(4f)
        val w = (box.width() + pad * 2).toInt().coerceAtLeast(1)
        val h = (box.height() + pad * 2).toInt().coerceAtLeast(1)
        val lp = target.layoutParams
        if (lp.width != w || lp.height != h) { lp.width = w; lp.height = h; target.layoutParams = lp }
        target.translationX = box.left - pad
        target.translationY = box.top - pad
        (target.background as GradientDrawable).cornerRadius = minOf(dp(12f), minOf(w, h) / 2f)
        target.scaleX = 1.06f; target.scaleY = 1.06f
        target.animate().cancel()
        target.anim().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160).withEndAction {
            target.anim().alpha(0f).setStartDelay(holdMs).setDuration(220).start()
        }.start()
    }

    fun tap(x: Float, y: Float) {
        val r = ripple.layoutParams.width / 2f
        ripple.translationX = x - r
        ripple.translationY = y - r
        ripple.scaleX = 0.35f; ripple.scaleY = 0.35f; ripple.alpha = 1f
        ripple.animate().cancel()
        ripple.anim().scaleX(1.35f).scaleY(1.35f).alpha(0f).setDuration(460).start()
        // The finger presses in.
        sprite.anim().scaleX(0.9f * facing).scaleY(0.9f).setDuration(70).withEndAction {
            sprite.anim().scaleX(facing).scaleY(1f).setInterpolator(OvershootInterpolator(3f)).setDuration(160).start()
        }.start()
    }

    fun hold(x: Float, y: Float, ms: Long) {
        val r = ring.layoutParams.width / 2f
        ring.translationX = x - r
        ring.translationY = y - r
        ring.alpha = 1f
        ring.run(ms) { ring.anim().alpha(0f).setDuration(220).start() }
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long) {
        val len = hypot(x2 - x1, y2 - y1).toInt().coerceAtLeast(1)
        val lp = streak.layoutParams
        if (lp.width != len) { lp.width = len; streak.layoutParams = lp }
        val half = streak.layoutParams.height / 2f
        streak.pivotY = half
        streak.translationX = x1
        streak.translationY = y1 - half
        streak.rotation = Math.toDegrees(atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())).toFloat()
        streak.scaleX = 0f
        streak.alpha = 1f
        streak.animate().cancel()
        streak.anim().scaleX(1f).setInterpolator(LinearInterpolator()).setDuration(ms.coerceIn(80, 1500)).withEndAction {
            streak.anim().alpha(0f).setDuration(300).start()
        }.start()
    }

    /** Hides everything at once for a screenshot (alpha is applied on the next frame, no redraw). */
    fun capture(hidden: Boolean) { alpha = if (hidden) 0f else 1f }

    /** Progress ring for a long press: the one small view that redraws while it runs. */
    private class HoldRing(ctx: Context) : View(ctx) {
        private val d = resources.displayMetrics.density
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 4f * d; strokeCap = Paint.Cap.ROUND; color = Pal.INK
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Pal.SUN_SOFT }
        private val r = RectF()
        private var sweep = 0f
        private var anim: ValueAnimator? = null

        fun run(ms: Long, onEnd: () -> Unit) {
            anim?.cancel()
            anim = ValueAnimator.ofFloat(0f, 360f).apply {
                duration = ms.coerceAtLeast(100)
                interpolator = LinearInterpolator()
                addUpdateListener { sweep = it.animatedValue as Float; invalidate() }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) = onEnd()
                })
                start()
            }
        }

        override fun onDraw(c: Canvas) {
            val i = p.strokeWidth
            r.set(i, i, width - i, height - i)
            c.drawOval(r, fill)
            c.drawArc(r, -90f, sweep, false, p)
        }
    }
}
