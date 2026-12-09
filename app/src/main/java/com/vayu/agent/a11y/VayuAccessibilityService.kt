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
    lateinit var overlay: Overlay
        private set
    private val volumePresses = ArrayDeque<Long>()
    private val labelCache = HashMap<String, String>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        overlay = Overlay(this)
        overlay.attach()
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
    }

    override fun onInterrupt() {}

    /** Hardware kill switch: Volume Down three times within 1.5 s. Never consumes the key. */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (Prefs.volumeKill && event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && event.action == KeyEvent.ACTION_DOWN) {
            val now = SystemClock.uptimeMillis()
            volumePresses.addLast(now)
            while (volumePresses.isNotEmpty() && now - volumePresses.first() > 1500) volumePresses.removeFirst()
            if (volumePresses.size >= 3 && Agent.control.value != Control.KILLED) {
                volumePresses.clear()
                Agent.kill(this)
            }
        }
        return false
    }

    override fun onDestroy() {
        if (::overlay.isInitialized) overlay.detach()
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
        if (root == null || root.packageName == packageName) {
            root = wins.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .mapNotNull { it.root }
                .firstOrNull { it.packageName != packageName } ?: root
        }
        val pkg = root?.packageName?.toString() ?: "unknown"
        val info = ScreenInfo(pkg = pkg, app = appLabel(pkg), title = active?.title?.toString(), keyboard = keyboard)
        return Capture(info, root?.let { NodeReader.read(it) })
    }

    fun appLabel(pkg: String): String = labelCache.getOrPut(pkg) {
        try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Exception) { pkg }
    }

    fun parse(c: Capture) = if (c.root == null) emptyList() else ScreenParser.parse(c.root, screenBox())

    /**
     * Wait until no accessibility event arrived for [quietMs] (UI settled), capped by [maxMs].
     * Returns how long it took.
     */
    suspend fun settle(quietMs: Long = 300, maxMs: Long = 3000, minMs: Long = 120): Long {
        val start = SystemClock.uptimeMillis()
        delay(minMs)
        while (true) {
            val now = SystemClock.uptimeMillis()
            if (now - lastEventAt >= quietMs || now - start >= maxMs) return now - start
            delay(40)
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
            delay(60) // let one frame render without the overlay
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
