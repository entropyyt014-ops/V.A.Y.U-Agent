package com.vayu.agent.a11y

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/**
 * VAYU's body: reads the screen, performs gestures, owns the overlay.
 * All of it is driven through [com.vayu.agent.tools.ToolRouter], never directly.
 */
class VayuAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: VayuAccessibilityService? = null
            private set
        const val SYSTEM_UI = "com.android.systemui"

        /** While the AI works: everything settle() and wait_for need. */
        private const val EVENTS_WORKING = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or AccessibilityEvent.TYPE_WINDOWS_CHANGED or
            AccessibilityEvent.TYPE_VIEW_SCROLLED or AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED

        /**
         * Idle: only "an app came to the front" (recent apps). Since Android 9 every app drops the
         * event types no service asked for before sending them, so while VAYU is idle no app builds
         * or ships a content-changed or scrolled event to it: scrolling elsewhere costs nothing extra.
         */
        private const val EVENTS_IDLE = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED

        /** Keep listening this long after the last call: the AI's next call usually comes sooner. */
        private const val IDLE_AFTER_MS = 15_000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private val calls = AtomicInteger(0)
    @Volatile private var listening = true
    private val goQuiet = Runnable { if (calls.get() == 0) listen(false) }

    @Volatile var lastEventAt: Long = SystemClock.uptimeMillis()
        private set
    /** Last time a window opened/changed (activity start, dialog): a navigation is in progress. */
    @Volatile var lastWindowAt: Long = 0
        private set
    /** Class name of the last full-screen activity that came to the front. */
    @Volatile var lastActivity: String? = null
        private set
    lateinit var overlay: Overlay
        private set
    private val volumePresses = ArrayDeque<Long>()
    private val labelCache = HashMap<String, String>()
    private val activityCache = HashMap<String, Boolean>()
    /** Apps that came to the front, newest first. */
    private val recentApps = ArrayDeque<String>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        // The XML asks for every event (a safe default if this call fails); drop to idle until the AI calls.
        listen(false)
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
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            lastWindowAt = SystemClock.uptimeMillis()
            noteApp(e)
        }
    }

    /** A tool call started (true) or ended (false). Calls overlap only while one waits on the lock. */
    fun busy(on: Boolean) {
        if (on) {
            calls.incrementAndGet()
            handler.removeCallbacks(goQuiet)
            if (!listening) listen(true)
        } else {
            if (calls.decrementAndGet() < 0) calls.set(0)
            handler.removeCallbacks(goQuiet)
            handler.postDelayed(goQuiet, IDLE_AFTER_MS)
        }
    }

    private fun listen(on: Boolean) {
        try {
            val info = serviceInfo ?: return
            val want = if (on) EVENTS_WORKING else EVENTS_IDLE
            if (info.eventTypes != want) {
                info.eventTypes = want
                serviceInfo = info
            }
            listening = on
        } catch (_: Exception) {
            listening = true // could not change it: the XML default (everything) stays
        }
    }

    /** Records full-screen activities (not dialogs, toasts or the shade) as "this app came to the front". */
    private fun noteApp(e: AccessibilityEvent) {
        val pkg = e.packageName?.toString() ?: return
        val cls = e.className?.toString() ?: return
        if (pkg == SYSTEM_UI) return
        val isActivity = activityCache.getOrPut("$pkg/$cls") {
            try { packageManager.getActivityInfo(ComponentName(pkg, cls), 0); true } catch (_: Exception) { false }
        }
        if (!isActivity) return
        lastActivity = cls
        synchronized(recentApps) {
            recentApps.remove(pkg)
            recentApps.addFirst(pkg)
            while (recentApps.size > 15) recentApps.removeLast()
        }
    }

    /** Apps that came to the front since VAYU started, newest first. */
    fun recentPackages(): List<String> = synchronized(recentApps) { recentApps.toList() }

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
            // The AI's own volume/ringer/DND changes also lower volumes: never count those.
            if (SystemClock.uptimeMillis() < Agent.aiAudioUntil) return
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
        handler.removeCallbacksAndMessages(null)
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

    private fun winBox(w: AccessibilityWindowInfo): Box {
        val r = android.graphics.Rect()
        w.getBoundsInScreen(r)
        return Box(r.left, r.top, r.right, r.bottom)
    }

    data class Capture(val info: ScreenInfo, val root: UiNode?)

    /**
     * The window a human is looking at. The notification shade, quick settings, lock screen and
     * power menu are system windows that are never "active", so a big visible system window wins;
     * otherwise the active app window (retrying through transitions, never VAYU itself).
     */
    private fun pickRoot(wins: List<AccessibilityWindowInfo>): Pair<AccessibilityNodeInfo?, AccessibilityWindowInfo?> {
        val big = screenBox().area * 4 / 10
        val shade = wins.asSequence()
            .filter { it.type == AccessibilityWindowInfo.TYPE_SYSTEM && winBox(it).area >= big }
            .sortedByDescending { it.layer }
            .mapNotNull { w -> w.root?.takeIf { it.isVisibleToUser && it.childCount > 0 }?.let { it to w } }
            .firstOrNull()
        if (shade != null) return shade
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
                .sortedByDescending { it.layer }
                .mapNotNull { it.root }
                .firstOrNull { it.packageName != packageName } ?: root
        }
        val win = wins.firstOrNull { it.isActive && it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
        return root to win
    }

    /** The root a human is looking at, without walking its tree (a couple of IPCs, not hundreds). */
    fun topRoot(): AccessibilityNodeInfo? {
        val wins: List<AccessibilityWindowInfo> = try { windows } catch (_: Exception) { emptyList() }
        return pickRoot(wins).first
    }

    fun topPackage(): String? = topRoot()?.packageName?.toString()

    fun isKeyguardShowing(): Boolean =
        try { getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked } catch (_: Exception) { false }

    fun capture(): Capture {
        val wins: List<AccessibilityWindowInfo> = try { windows } catch (_: Exception) { emptyList() }
        val keyboard = wins.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        val (r, win) = pickRoot(wins)
        val pkg = r?.packageName?.toString() ?: "unknown"
        // The active window's title lags behind transitions; only trust it if it belongs to this app.
        val title = win?.takeIf { w -> w.root?.packageName?.toString() == pkg }?.title?.toString()
        val locked = try { getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked } catch (_: Exception) { false }
        val awake = try { getSystemService(android.os.PowerManager::class.java).isInteractive } catch (_: Exception) { true }
        val info = ScreenInfo(pkg = pkg, app = appLabel(pkg), title = title, keyboard = keyboard, locked = locked, awake = awake)
        return Capture(info, r?.let { NodeReader.read(it) })
    }

    /** One line per window, topmost first: for debugging what VAYU can see. */
    fun debugWindows(): String {
        val wins: List<AccessibilityWindowInfo> = try { windows } catch (_: Exception) { emptyList() }
        val types = mapOf(
            AccessibilityWindowInfo.TYPE_APPLICATION to "app", AccessibilityWindowInfo.TYPE_INPUT_METHOD to "ime",
            AccessibilityWindowInfo.TYPE_SYSTEM to "system", AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY to "a11y-overlay",
            AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER to "divider",
        )
        return wins.sortedByDescending { it.layer }.joinToString("\n") { w ->
            val root = w.root
            "${types[w.type] ?: w.type} layer=${w.layer} ${winBox(w)}${if (w.isActive) " active" else ""}" +
                "${if (w.isFocused) " focused" else ""} title=${w.title} pkg=${root?.packageName} children=${root?.childCount}" +
                " visible=${root?.isVisibleToUser}"
        }.ifEmpty { "no windows" }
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

    private suspend fun dispatch(g: GestureDescription): Boolean = suspendCancellableCoroutine { cont ->
        val ok = try {
            dispatchGesture(g, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(true) }
                override fun onCancelled(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(false) }
            }, null)
        } catch (_: IllegalArgumentException) { false }
        if (!ok && cont.isActive) cont.resume(false)
    }

    /** Keeps a point inside the screen: gestures with negative or off-screen points are rejected. */
    private fun clampX(x: Float) = x.coerceIn(0f, (screenBox().r - 1).toFloat())
    private fun clampY(y: Float) = y.coerceIn(0f, (screenBox().b - 1).toFloat())

    suspend fun gesture(path: Path, durationMs: Long): Boolean =
        dispatch(GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(1, 59_000)))
            .build())

    suspend fun tapAt(x: Int, y: Int, holdMs: Long = 0): Boolean {
        val p = Path().apply { moveTo(clampX(x.toFloat()), clampY(y.toFloat())) }
        return gesture(p, if (holdMs > 0) holdMs else 60)
    }

    /** Two quick taps in one gesture (140 ms apart, inside every double-tap timeout). */
    suspend fun doubleTapAt(x: Int, y: Int): Boolean {
        val fx = clampX(x.toFloat()); val fy = clampY(y.toFloat())
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(fx, fy) }, 0, 40))
            .addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(fx, fy) }, 140, 40))
            .build()
        return dispatch(g)
    }

    suspend fun swipeLine(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean {
        val p = Path().apply {
            moveTo(clampX(x1.toFloat()), clampY(y1.toFloat()))
            lineTo(clampX(x2.toFloat()), clampY(y2.toFloat()))
        }
        return gesture(p, durationMs)
    }

    /**
     * Press, hold still for [holdMs] (long-press picks the item up), move to the target, rest
     * there briefly (drop targets react to hovering), then release: one continuous finger.
     */
    suspend fun drag(x1: Int, y1: Int, x2: Int, y2: Int, holdMs: Long, moveMs: Long): Boolean {
        val fx = clampX(x1.toFloat()); val fy = clampY(y1.toFloat())
        val tx = clampX(x2.toFloat()); val ty = clampY(y2.toFloat())
        val hold = Path().apply { moveTo(fx, fy); lineTo(fx + 1f, fy + 1f) }
        val s1 = GestureDescription.StrokeDescription(hold, 0, holdMs.coerceIn(40, 5000), true)
        if (!dispatch(GestureDescription.Builder().addStroke(s1).build())) return false
        val move = Path().apply { moveTo(fx + 1f, fy + 1f); lineTo(tx, ty) }
        val s2 = s1.continueStroke(move, 0, moveMs.coerceIn(80, 10_000), true)
        if (!dispatch(GestureDescription.Builder().addStroke(s2).build())) return false
        val rest = Path().apply { moveTo(tx, ty); lineTo(clampX(tx + 1f), ty) }
        val s3 = s2.continueStroke(rest, 0, 250, false)
        return dispatch(GestureDescription.Builder().addStroke(s3).build())
    }

    /** Two fingers on a diagonal through ([cx],[cy]) spreading apart (zoom in) or closing (zoom out). */
    suspend fun pinch(cx: Int, cy: Int, zoomIn: Boolean, spanPx: Int, durationMs: Long): Boolean {
        val near = 40f
        val far = (spanPx / 2f).coerceAtLeast(near + 60f)
        val from = if (zoomIn) near else far
        val to = if (zoomIn) far else near
        val d = 0.7071f
        fun finger(sign: Int) = Path().apply {
            moveTo(clampX(cx + sign * from * d), clampY(cy + sign * from * d))
            lineTo(clampX(cx + sign * to * d), clampY(cy + sign * to * d))
        }
        val dur = durationMs.coerceIn(150, 5000)
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(finger(-1), 0, dur))
            .addStroke(GestureDescription.StrokeDescription(finger(1), 0, dur))
            .build()
        return dispatch(g)
    }

    /** Replaces the field's text and leaves the cursor at the end, like a human who just typed it. */
    fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        node.refresh()
        if (!node.isFocused) node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            select(node, text.length, text.length)
            return true
        }
        // Fallback: clipboard paste (some WebViews ignore SET_TEXT).
        val cm = getSystemService(android.content.ClipboardManager::class.java)
        cm?.setPrimaryClip(android.content.ClipData.newPlainText("vayu", text))
        val len = node.text?.length ?: 0
        select(node, 0, len)
        return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    fun select(node: AccessibilityNodeInfo, start: Int, end: Int): Boolean =
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
        })

    fun imeEnter(node: AccessibilityNodeInfo?): Boolean {
        val target = node ?: findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return false
    }

    fun focusedInput(): AccessibilityNodeInfo? = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }

    fun global(action: Int) = performGlobalAction(action)

    // ---------- screenshots ----------

    @Volatile private var lastShot: Bitmap? = null
    @Volatile private var lastShotAt = 0L
    /** Screenshots and live frames share Android's one-a-second limit: one capture at a time. */
    private val shotLock = Mutex()

    /**
     * Screenshot with the overlay hidden for the captured frame (API 30+). Android allows one
     * per second, so this waits out the limit instead of failing. With [reuseMs] > 0 a shot that
     * young, taken after the last screen change, is reused (no new capture, no wait).
     * Returns a mutable copy: callers may draw on it.
     */
    suspend fun screenshotBitmap(reuseMs: Long = 0): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return shotLock.withLock {
            val now = SystemClock.uptimeMillis()
            val cached = lastShot
            if (reuseMs > 0 && cached != null && now - lastShotAt <= reuseMs && lastEventAt <= lastShotAt) {
                return@withLock cached.copy(Bitmap.Config.ARGB_8888, true)
            }
            val wait = 1100 - (now - lastShotAt)
            if (wait > 0) delay(wait)
            overlay.hideForCapture()
            val bmp = try { grab() } finally {
                lastShotAt = SystemClock.uptimeMillis()
                overlay.showAfterCapture()
            }
            if (bmp != null) {
                lastShot = bmp.copy(Bitmap.Config.ARGB_8888, false)
                // A full-screen ARGB copy is ~10 MB on a 1080p phone: keep it only for its reuse window.
                val at = lastShotAt
                handler.postDelayed({ if (lastShotAt == at) lastShot = null }, 3000)
            }
            bmp
        }
    }

    /**
     * One live-mode frame (API 30+). Waits out the one-a-second limit; hides Aurora only while it is
     * on screen and keeps the pill; never cached (live mode makes one a second).
     */
    suspend fun liveFrame(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return shotLock.withLock {
            val wait = 1100 - (SystemClock.uptimeMillis() - lastShotAt)
            if (wait > 0) delay(wait)
            val hid = overlay.hideBotForFrame()
            try { grab() } finally {
                lastShotAt = SystemClock.uptimeMillis()
                if (hid) overlay.showBotAfterFrame()
            }
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private suspend fun grab(): Bitmap? = suspendCancellableCoroutine { cont ->
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                val b = hw?.copy(Bitmap.Config.ARGB_8888, true)
                result.hardwareBuffer.close()
                if (cont.isActive) cont.resume(b)
            }
            override fun onFailure(errorCode: Int) { if (cont.isActive) cont.resume(null) }
        })
    }
}
