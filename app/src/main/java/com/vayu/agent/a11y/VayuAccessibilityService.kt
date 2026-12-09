package com.vayu.agent.a11y

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.vayu.agent.core.Agent
import com.vayu.agent.core.AgentService
import com.vayu.agent.core.Control
import com.vayu.agent.core.Prefs
import com.vayu.agent.overlay.Overlay
import com.vayu.agent.screen.Box
import com.vayu.agent.screen.ScreenInfo
import com.vayu.agent.screen.ScreenParser
import com.vayu.agent.screen.UiNode
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * VAYU's body: reads the screen, performs gestures, owns the overlay.
 * All of it is driven through [com.vayu.agent.tools.ToolRouter], never directly.
 */
class VayuAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: VayuAccessibilityService? = null
            private set
    }

    @Volatile var lastEventAt: Long = SystemClock.uptimeMillis()
        private set
    /** Last time a window opened/changed (activity start, dialog): a navigation is in progress. */
    @Volatile var lastWindowAt: Long = 0
        private set
    lateinit var overlay: Overlay
        private set
    private val volumePresses = ArrayDeque<Long>()
    private val labelCache = HashMap<String, String>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        overlay = Overlay(this)
        overlay.attach()
        try {
            registerReceiver(volumeReceiver, android.content.IntentFilter("android.media.VOLUME_CHANGED_ACTION"))
        } catch (_: Exception) { }
        AgentService.start(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        if (e.packageName == packageName) return
        when (e.eventType) {
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED,
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> lastEventAt = SystemClock.uptimeMillis()
        }
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) lastWindowAt = SystemClock.uptimeMillis()
    }

    override fun onInterrupt() {}

    /**
     * Hardware kill switch: Volume Down three times within 1.5 s. Never consumes the key.
     * Two independent detectors (each needs 3 presses on its own, so one press is never
     * counted twice): the accessibility key filter, and volume-decrease broadcasts for
     * phones/situations where the filter does not see volume keys.
     */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && event.action == KeyEvent.ACTION_DOWN) countPress(volumePresses, 1500)
        return false
    }

    private val volumeDrops = ArrayDeque<Long>()
    private val volumeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: android.content.Intent) {
            val now = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1)
            val prev = i.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1)
            if (now < 0 || prev < 0 || now >= prev) return
            // Several streams can change for one press; ignore repeats within 150 ms.
            val t = SystemClock.uptimeMillis()
            if (volumeDrops.isNotEmpty() && t - volumeDrops.last() < 150) return
            countPress(volumeDrops, 2000)
        }
    }

    private fun countPress(q: ArrayDeque<Long>, windowMs: Long) {
        if (!Prefs.volumeKill) return
        val now = SystemClock.uptimeMillis()
        q.addLast(now)
        while (q.isNotEmpty() && now - q.first() > windowMs) q.removeFirst()
        if (q.size >= 3 && Agent.control.value != Control.KILLED) {
            q.clear()
            Agent.kill(this)
        }
    }

    override fun onDestroy() {
        if (::overlay.isInitialized) overlay.detach()
        try { unregisterReceiver(volumeReceiver) } catch (_: Exception) { }
        instance = null
        super.onDestroy()
    }

    // ---------- screen ----------

    fun screenBox(): Box {
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(dm)
        return Box(0, 0, dm.widthPixels, dm.heightPixels)
    }

    data class Capture(val info: ScreenInfo, val root: UiNode?)

    fun capture(): Capture {
        val wins: List<AccessibilityWindowInfo> = try { windows } catch (_: Exception) { emptyList() }
        val keyboard = wins.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        val active = wins.firstOrNull { it.isActive && it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
        var root: AccessibilityNodeInfo? = rootInActiveWindow
        if (root == null) {
            // Mid-transition there may be no active window for a moment.
            repeat(10) {
                if (root != null) return@repeat
                Thread.sleep(80)
                root = rootInActiveWindow
            }
        }
        if (root == null || root?.packageName == packageName) {
            root = wins.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .mapNotNull { it.root }
                .firstOrNull { it.packageName != packageName } ?: root
        }
        val r = root
        val pkg = r?.packageName?.toString() ?: "unknown"
        // The active window's title lags behind transitions; only trust it if it belongs to this app.
        val title = active?.takeIf { w -> w.root?.packageName?.toString() == pkg }?.title?.toString()
        val info = ScreenInfo(pkg = pkg, app = appLabel(pkg), title = title, keyboard = keyboard)
        return Capture(info, r?.let { NodeReader.read(it) })
    }

    fun appLabel(pkg: String): String = labelCache.getOrPut(pkg) {
        try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Exception) { pkg }
    }

    fun parse(c: Capture) = if (c.root == null) emptyList() else ScreenParser.parse(c.root, screenBox())

    /**
     * Wait for the UI to react and settle: first wait (up to [firstEventMs]) for any accessibility
     * event after [since] (the action), then until no event arrived for [quietMs]. Capped by [maxMs].
     * Returns how long it took.
     */
    suspend fun settle(
        quietMs: Long = 300,
        maxMs: Long = 3000,
        minMs: Long = 80,
        since: Long = SystemClock.uptimeMillis(),
        firstEventMs: Long = 1200,
    ): Long {
        val start = SystemClock.uptimeMillis()
        delay(minMs)
        while (true) {
            val now = SystemClock.uptimeMillis()
            if (now - start >= maxMs) return now - start
            val reacted = lastEventAt >= since
            if (!reacted && now - since < firstEventMs) { delay(30); continue }
            if (now - lastEventAt >= quietMs) return now - start
            delay(30)
        }
    }

    /** Waits up to [ms] for a window change after [since]; returns its time, or 0. */
    suspend fun waitWindowSince(since: Long, ms: Long): Long {
        val end = SystemClock.uptimeMillis() + ms
        while (true) {
            val w = lastWindowAt
            if (w >= since && w > 0) return w
            if (SystemClock.uptimeMillis() >= end) return 0
            delay(30)
        }
    }

    // ---------- actions ----------

    suspend fun gesture(path: Path, durationMs: Long): Boolean = suspendCancellableCoroutine { cont ->
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(1, 59_000)))
            .build()
        val ok = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(true) }
            override fun onCancelled(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(false) }
        }, null)
        if (!ok && cont.isActive) cont.resume(false)
    }

    suspend fun tapAt(x: Int, y: Int, holdMs: Long = 0): Boolean {
        val p = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        return gesture(p, if (holdMs > 0) holdMs else 60)
    }

    suspend fun swipeLine(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean {
        val p = Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }
        return gesture(p, durationMs)
    }

    fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        node.refresh()
        if (!node.isFocused) node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true
        // Fallback: clipboard paste (some WebViews ignore SET_TEXT).
        val cm = getSystemService(android.content.ClipboardManager::class.java)
        cm?.setPrimaryClip(android.content.ClipData.newPlainText("vayu", text))
        val len = node.text?.length ?: 0
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, len)
        })
        return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    fun imeEnter(node: AccessibilityNodeInfo?): Boolean {
        val target = node ?: findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return false
    }

    fun focusedInput(): AccessibilityNodeInfo? = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }

    fun global(action: Int) = performGlobalAction(action)

    /** Screenshot with the overlay hidden for the captured frame (API 30+). */
    suspend fun screenshotBitmap(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        overlay.hideForCapture()
        try {
            return suspendCancellableCoroutine { cont ->
                takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                        val bmp = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        result.hardwareBuffer.close()
                        if (cont.isActive) cont.resume(bmp)
                    }
                    override fun onFailure(errorCode: Int) { if (cont.isActive) cont.resume(null) }
                })
            }
        } finally {
            overlay.showAfterCapture()
        }
    }
}
