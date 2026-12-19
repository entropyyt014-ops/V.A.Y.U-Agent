package com.vayu.agent.overlay

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.vayu.agent.core.Agent
import com.vayu.agent.core.Control
import com.vayu.agent.core.Prefs
import com.vayu.agent.screen.Box
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Two accessibility-overlay windows (no "draw over apps" permission needed):
 *  - [AuroraLayer]: full screen, FLAG_NOT_TOUCHABLE, never blocks the AI's gestures;
 *  - [ControlPill]: small and touchable, so STOP / Take over work. It is made untouchable
 *    while a gesture is in flight, so it can never swallow the AI's own taps.
 *
 * The full-screen layer exists only while the AI is acting: [IDLE_HIDE_MS] after the last action
 * it is set GONE, which removes its surface, so the phone composes no extra full-screen layer
 * (on a slow phone that layer alone can push every frame of every app to GPU composition).
 */
class Overlay(private val svc: AccessibilityService) {
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val scope = MainScope()
    private val main = Handler(Looper.getMainLooper())
    private val layer = AuroraLayer(svc)
    private val pill = ControlPill(svc)
    private var attached = false
    private var lastAction = 0L

    private val layerLp = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private val pillLp = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        y = Prefs.pillY
    }

    private val hideLayer = Runnable { maybeHideLayer() }
    private val blinker = object : Runnable {
        override fun run() {
            if (layer.visibility != View.VISIBLE) return
            layer.blink()
            main.postDelayed(this, layer.nextBlinkMs())
        }
    }
    private val recheckPill = Runnable { renderPill() }

    fun attach() {
        if (attached) return
        layer.visibility = View.GONE
        pill.visibility = View.GONE
        wm.addView(layer, layerLp)
        wm.addView(pill, pillLp)
        attached = true
        pill.stop.setOnClickListener { Agent.stop() }
        // Hold STOP = kill switch (no hardware buttons needed).
        pill.stop.setOnLongClickListener { Agent.kill(svc); true }
        pill.takeOver.setOnClickListener {
            if (Agent.control.value == Control.PAUSED || Agent.control.value == Control.STOPPED) Agent.resume() else Agent.takeOver()
        }
        pill.done.setOnClickListener { Agent.finishHandoff(true) }
        pill.cant.setOnClickListener { Agent.finishHandoff(false) }
        // Drag the pill (by its status text) anywhere up/down the screen if it covers something.
        var downY = 0f; var startY = 0
        pill.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { downY = ev.rawY; startY = pillLp.y; true }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val max = svc.resources.displayMetrics.heightPixels - pill.height
                    pillLp.y = (startY + (ev.rawY - downY).toInt()).coerceIn(0, max.coerceAtLeast(0))
                    try { wm.updateViewLayout(pill, pillLp) } catch (_: Exception) { }
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> { Prefs.pillY = pillLp.y; true }
                else -> false
            }
        }

        scope.launch {
            combine(Agent.control, Agent.status, Agent.step, Agent.handoffMessage) { _, _, _, _ -> Unit }
                .collect { renderPill() }
        }
    }

    // ---------------------------------------------------------------- pill

    @Volatile private var capturing = false
    private var rendered: List<Any?>? = null

    private fun renderPill() {
        if (capturing || !attached) return
        val c = Agent.control.value
        val quietFor = System.currentTimeMillis() - Agent.lastActivity.value
        val show = c != Control.KILLED && (quietFor < PILL_LINGER_MS || c == Control.PAUSED || c == Control.STOPPED || c == Control.HANDOFF)
        if (show && c == Control.ACTIVE) {
            main.removeCallbacks(recheckPill)
            main.postDelayed(recheckPill, PILL_LINGER_MS - quietFor + 50)
        }
        val st = Agent.step.value
        val ask = Agent.handoffMessage.value
        val text = when (c) {
            Control.PAUSED -> "You have control"
            Control.STOPPED -> "Stopped"
            Control.HANDOFF -> "Waiting for you"
            else -> (if (st.second > 0) "Step ${st.first} of ${st.second} · " else "") + human(Agent.status.value)
        }
        // Touch the views only when something changed (each change re-lays out the window).
        val key = listOf(show, c, text, ask)
        if (key == rendered) return
        rendered = key
        pill.visibility = if (show) View.VISIBLE else View.GONE
        if (c == Control.KILLED || !Prefs.pointerEnabled) hideLayerNow()
        if (c == Control.HANDOFF && layer.visibility == View.VISIBLE) layer.say("Waiting for you")
        if (show) pill.render(c, text, ask)
    }

    // ---------------------------------------------------------------- layer lifetime

    private fun showLayer() {
        lastAction = SystemClock.uptimeMillis()
        main.removeCallbacks(hideLayer)
        main.postDelayed(hideLayer, IDLE_HIDE_MS)
        if (layer.visibility != View.VISIBLE) {
            layer.visibility = View.VISIBLE
            main.removeCallbacks(blinker)
            main.postDelayed(blinker, layer.nextBlinkMs())
        }
    }

    private fun maybeHideLayer() {
        val idle = SystemClock.uptimeMillis() - lastAction
        // Keep the bot while the AI waits on the user, so it is clear who asked.
        if (idle < IDLE_HIDE_MS - 50 || Agent.control.value == Control.HANDOFF) {
            main.postDelayed(hideLayer, IDLE_HIDE_MS)
            return
        }
        layer.leave { if (SystemClock.uptimeMillis() - lastAction >= IDLE_HIDE_MS - 50) hideLayerNow() }
    }

    private fun hideLayerNow() {
        main.removeCallbacks(blinker)
        main.removeCallbacks(hideLayer)
        layer.visibility = View.GONE
    }

    fun detach() {
        scope.cancel()
        main.removeCallbacksAndMessages(null)
        if (!attached) return
        try { wm.removeView(layer) } catch (_: Exception) { }
        try { wm.removeView(pill) } catch (_: Exception) { }
        attached = false
    }

    // ---------- animation API used by tools (all suspend until the visual is done) ----------

    private val glideMs get() = if (Prefs.showMode) 420L else 150L
    private val dwellMs get() = if (Prefs.showMode) 160L else 0L
    private val on get() = attached && Prefs.pointerEnabled && Agent.control.value != Control.KILLED

    /** Glide the bot's finger to (x,y) and outline the target; returns when it has arrived. */
    suspend fun pointAt(x: Int, y: Int, box: Box? = null, label: String? = null) {
        if (!on) return
        withContext(Dispatchers.Main) {
            showLayer()
            val (lx, ly) = toLayer(x.toFloat(), y.toFloat())
            box?.let {
                val (l, t) = toLayer(it.l.toFloat(), it.t.toFloat())
                layer.outline(RectF(l, t, l + it.w, t + it.h), if (Prefs.showMode) 900 else 500)
            }
            layer.say(human(Agent.status.value).ifBlank { label })
            suspendCancellableCoroutine { cont ->
                layer.glide(lx, ly, glideMs) { if (cont.isActive) cont.resume(Unit) }
            }
        }
        if (dwellMs > 0) delay(dwellMs)
    }

    suspend fun tapFx(x: Int, y: Int, holdMs: Long) = fx {
        val (lx, ly) = toLayer(x.toFloat(), y.toFloat())
        if (holdMs > 0) layer.hold(lx, ly, holdMs) else layer.tap(lx, ly)
    }

    suspend fun swipeFx(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long) = fx {
        val (a, b) = toLayer(x1.toFloat(), y1.toFloat())
        val (c, d) = toLayer(x2.toFloat(), y2.toFloat())
        layer.swipe(a, b, c, d, ms)
    }

    suspend fun typeFx(text: String, box: Box) = fx {
        layer.say("Typing “${text.take(24)}${if (text.length > 24) "…" else ""}”")
    }

    suspend fun looking() = fx {
        layer.say("Reading the screen")
        layer.look()
    }

    private suspend fun fx(block: () -> Unit) {
        if (!on) return
        withContext(Dispatchers.Main) { showLayer(); block() }
    }

    private val origin = IntArray(2)

    /** Screen pixels (gestures) to layer pixels (the layer may start below a cutout). */
    private fun toLayer(x: Float, y: Float): Pair<Float, Float> {
        layer.getLocationOnScreen(origin)
        return (x - origin[0]) to (y - origin[1])
    }

    /**
     * Run [block] (a gesture touching [points]) so the pill can never swallow it: if a point
     * lies on the pill, the pill is made untouchable for the gesture. Otherwise nothing changes
     * (re-laying out the window every time would make the pill flicker).
     */
    suspend fun <T> passThrough(vararg points: Pair<Int, Int>, block: suspend () -> T): T {
        val hit = withContext(Dispatchers.Main) { points.any { (x, y) -> onPill(x, y) } }
        if (!hit) return block()
        setPillTouchable(false)
        // The input system applies the new window flags asynchronously; a gesture sent at once
        // can still be swallowed by the pill.
        delay(80)
        try { return block() } finally { setPillTouchable(true) }
    }

    private fun onPill(x: Int, y: Int): Boolean {
        if (!attached || pill.visibility != View.VISIBLE || pill.width == 0) return false
        val loc = IntArray(2).also { pill.getLocationOnScreen(it) }
        val m = (12 * svc.resources.displayMetrics.density).toInt()
        return x >= loc[0] - m && x <= loc[0] + pill.width + m && y >= loc[1] - m && y <= loc[1] + pill.height + m
    }

    private suspend fun setPillTouchable(on: Boolean) = withContext(Dispatchers.Main) {
        if (!attached) return@withContext
        pillLp.flags = if (on) pillLp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        else pillLp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        try { wm.updateViewLayout(pill, pillLp) } catch (_: Exception) { }
    }

    /**
     * Blank both overlays for a screenshot. Draw-level hiding (not window visibility, which
     * the compositor applied late or not at all in tests) and then wait for real frames.
     */
    suspend fun hideForCapture() {
        capturing = true
        withContext(Dispatchers.Main) {
            layer.capture(hidden = true)
            pill.alpha = 0f
        }
        repeat(3) { awaitFrame() }
        delay(40)
    }

    /**
     * Live mode, about once a second: hide only Aurora, and only while it is on screen (it is GONE when
     * idle), so a quiet live stream never blinks. The pill stays: the frame shows the user's controls.
     */
    suspend fun hideBotForFrame(): Boolean {
        val shown = withContext(Dispatchers.Main) { attached && !capturing && layer.visibility == View.VISIBLE }
        if (!shown) return false
        capturing = true
        withContext(Dispatchers.Main) { layer.capture(hidden = true) }
        repeat(2) { awaitFrame() }
        return true
    }

    fun showBotAfterFrame() {
        svc.mainExecutor.execute {
            layer.capture(hidden = false)
            capturing = false
        }
    }

    fun showAfterCapture() {
        svc.mainExecutor.execute {
            layer.capture(hidden = false)
            pill.alpha = 1f
            capturing = false
        }
    }

    private suspend fun awaitFrame() = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            android.view.Choreographer.getInstance().postFrameCallback { if (cont.isActive) cont.resume(Unit) }
        }
    }

    companion object {
        /** Hide the bot (and the whole layer) this long after the last action. */
        private const val IDLE_HIDE_MS = 4500L
        private const val PILL_LINGER_MS = 8000L

        private val VERBS = mapOf(
            "tapped" to "Tapping", "pressed" to "Pressing", "long-pressed" to "Holding", "double-tapped" to "Double-tapping",
            "held" to "Holding", "clicked" to "Tapping", "toggled" to "Toggling", "selected" to "Selecting", "checked" to "Checking",
        )

        /** The tools' status ("tapped \"Send\"") as the bot says it: "Tapping “Send”". */
        fun human(status: String): String {
            if (status.isBlank() || status == "done" || status == "Idle") return ""
            val first = status.substringBefore(' ')
            val rest = status.substringAfter(' ', "")
            val verb = VERBS[first.lowercase()] ?: first.replaceFirstChar { it.uppercase() }
            return (if (rest.isEmpty()) verb else "$verb $rest").replace(Regex("\"([^\"]*)\""), "“$1”").take(48)
        }
    }
}
