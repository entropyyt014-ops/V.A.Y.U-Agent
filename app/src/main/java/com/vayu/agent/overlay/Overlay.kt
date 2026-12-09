package com.vayu.agent.overlay

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Two accessibility-overlay windows (no "draw over apps" permission needed):
 *  - [PointerView]: full screen, FLAG_NOT_TOUCHABLE, never blocks the AI's gestures;
 *  - [ControlPill]: small and touchable, so STOP / Take over work. It is made untouchable
 *    while a gesture is in flight, so it can never swallow the AI's own taps.
 */
class Overlay(private val svc: AccessibilityService) {
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val scope = MainScope()
    private val pointer = PointerView(svc)
    private val pill = ControlPill(svc)
    private val d = svc.resources.displayMetrics.density
    private var attached = false

    private val pointerLp = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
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
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        y = Prefs.pillY
    }

    fun attach() {
        if (attached) return
        wm.addView(pointer, pointerLp)
        wm.addView(pill, pillLp)
        attached = true
        pill.visibility = View.GONE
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
            combine(Agent.control, Agent.status, Agent.step, Agent.handoffMessage) { c, s, st, ask -> Quad(c, s, st, ask) }
                .collect { q -> renderPill(q) }
        }
        // Hide the pill a few seconds after the AI goes quiet.
        scope.launch {
            while (isActive) {
                delay(1000)
                renderPill(Quad(Agent.control.value, Agent.status.value, Agent.step.value, Agent.handoffMessage.value))
            }
        }
    }

    private data class Quad(val c: Control, val s: String, val step: Pair<Int, Int>, val ask: String?)

    @Volatile private var capturing = false

    private var rendered: Pair<Quad, Boolean>? = null

    private fun renderPill(q: Quad) {
        if (capturing) return
        val recent = System.currentTimeMillis() - Agent.lastActivity.value < 8000
        val show = q.c != Control.KILLED && (recent || q.c == Control.PAUSED || q.c == Control.STOPPED || q.c == Control.HANDOFF)
        // Called every second: touch the views only when something changed (each change re-lays out the window).
        if (rendered == q to show && pointer.visibility == (if (q.c == Control.KILLED || !Prefs.pointerEnabled) View.GONE else View.VISIBLE)) return
        rendered = q to show
        pill.visibility = if (show) View.VISIBLE else View.GONE
        pointer.visibility = if (q.c == Control.KILLED || !Prefs.pointerEnabled) View.GONE else View.VISIBLE
        if (!show) return
        val stepText = if (q.step.second > 0) " · step ${q.step.first}/${q.step.second}" else ""
        val text = when (q.c) {
            Control.PAUSED -> "You have control"
            Control.STOPPED -> "Stopped"
            Control.HANDOFF -> "Waiting for you"
            else -> "VAYU$stepText · ${q.s}"
        }
        pill.render(q.c, text, q.ask)
        pointer.waiting = q.c == Control.HANDOFF
    }

    fun detach() {
        scope.cancel()
        if (!attached) return
        try { wm.removeView(pointer) } catch (_: Exception) { }
        try { wm.removeView(pill) } catch (_: Exception) { }
        attached = false
    }

    // ---------- animation API used by tools (all suspend until the visual is done) ----------

    private val glideMs get() = if (Prefs.showMode) 380L else 130L
    private val dwellMs get() = if (Prefs.showMode) 200L else 0L

    /** Glide the cursor to (x,y) and outline the target; returns when the cursor has arrived. */
    suspend fun pointAt(x: Int, y: Int, box: Box? = null, label: String? = null) {
        if (!Prefs.pointerEnabled) return
        withContext(Dispatchers.Main) {
            box?.let { pointer.highlight(RectF(it.l.toFloat(), it.t.toFloat(), it.r.toFloat(), it.b.toFloat()), label) }
            suspendCancellableCoroutine { cont ->
                pointer.glide(x.toFloat(), y.toFloat(), glideMs) { if (cont.isActive) cont.resume(Unit) }
            }
        }
        if (dwellMs > 0) delay(dwellMs)
    }

    suspend fun tapFx(x: Int, y: Int, holdMs: Long) = main {
        if (holdMs > 0) pointer.hold(x.toFloat(), y.toFloat(), holdMs) else pointer.ripple(x.toFloat(), y.toFloat())
    }

    suspend fun swipeFx(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long) = main {
        pointer.trail(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), ms)
    }

    suspend fun typeFx(text: String, box: Box) = main {
        pointer.badge(text, box.l.toFloat(), box.t.toFloat() - 4 * d)
    }

    suspend fun looking() = main { pointer.pulse() }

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
        val m = (12 * d).toInt()
        return x >= loc[0] - m && x <= loc[0] + pill.width + m && y >= loc[1] - m && y <= loc[1] + pill.height + m
    }

    private suspend fun setPillTouchable(on: Boolean) = main {
        if (!attached) return@main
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
        main {
            pointer.suppressed = true
            pill.alpha = 0f
        }
        repeat(3) { awaitFrame() }
        delay(40)
    }

    fun showAfterCapture() {
        svc.mainExecutor.execute {
            pointer.suppressed = false
            pill.alpha = 1f
            capturing = false
        }
    }

    private suspend fun awaitFrame() = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            android.view.Choreographer.getInstance().postFrameCallback { if (cont.isActive) cont.resume(Unit) }
        }
    }

    private suspend fun main(block: () -> Unit) = withContext(Dispatchers.Main) { block() }
}
