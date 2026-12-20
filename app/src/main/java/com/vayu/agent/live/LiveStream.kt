package com.vayu.agent.live

import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import com.vayu.agent.a11y.VayuAccessibilityService
import com.vayu.agent.core.Agent
import com.vayu.agent.core.Control
import com.vayu.agent.net.Relay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.coroutineContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Live mode: while the relay asks for it (the AI chose live mode, or someone opened the live page),
 * send the screen as small JPEG frames, about one a second, over the existing relay socket.
 *
 * - Off unless asked; the relay turns it off after 2 minutes without AI calls.
 * - Paused (no frames at all) while the user has control, pressed STOP, or is doing an ask_user
 *   hand-over (OTPs, passwords, payments).
 * - Identical frames are not resent; a frame is sent right after every tool call ([kick]).
 */
object LiveStream {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private val kicks = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var width = 540
    @Volatile private var gapMs = 1000L
    private var seq = 0

    /** For the UI: true while frames are leaving the phone (or paused but still on). */
    val on = MutableStateFlow(false)

    /** Accessibility screenshots exist from Android 11. */
    fun supported() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    @Synchronized fun start(fps: Double, w: Int) {
        if (!supported()) { tell("off", "live mode needs Android 11 or newer"); return }
        width = w.coerceIn(240, 1080)
        gapMs = (1000 / fps.coerceIn(0.2, 2.0)).toLong()
        if (job?.isActive == true) return
        on.value = true
        job = scope.launch { run() }
    }

    @Synchronized fun stop() {
        job?.cancel()
        job = null
        on.value = false
    }

    /** A tool call just finished: send a frame as soon as Android allows one. */
    fun kick() { if (on.value) kicks.trySend(Unit) }

    private suspend fun run() {
        val svc = VayuAccessibilityService.instance
        if (svc == null) { tell("off", "VAYU accessibility is off on the phone"); on.value = false; return }
        svc.busy(true) // keep screen events on, as during a tool call
        var lastHash = 0
        var lastSentAt = 0L
        var pausedFor: String? = null
        var kicked = false
        try {
            while (coroutineContext.isActive) {
                val why = pauseReason(Agent.control.value)
                if (why != null) {
                    if (why != pausedFor) { tell("paused", why); pausedFor = why }
                    delay(300)
                    continue
                }
                if (pausedFor != null) { tell("on", null); pausedFor = null; lastHash = 0 }

                val bmp = svc.liveFrame()
                if (bmp != null) {
                    val jpeg = encode(bmp)
                    val hash = jpeg.second.contentHashCode()
                    val now = SystemClock.uptimeMillis()
                    // Same picture as last time: skip it, but resend every 5 s so the relay knows we are alive,
                    // and always right after a tool call, so the AI's reply does not wait for a change that never comes.
                    if (kicked || hash != lastHash || now - lastSentAt > 5000) {
                        if (Relay.sendFrame(FrameCodec.pack(++seq, jpeg.first, bmp.width, bmp.height, jpeg.second))) {
                            lastHash = hash
                            lastSentAt = now
                        }
                    }
                    bmp.recycle()
                }
                // Wait for the next frame slot, or less if a tool call just finished.
                kicked = withTimeoutOrNull(gapMs) { kicks.receive() } != null
            }
        } finally {
            svc.busy(false)
        }
    }

    private fun pauseReason(c: Control): String? = when (c) {
        Control.ACTIVE -> null
        Control.PAUSED -> "the user has taken control"
        Control.STOPPED -> "the user pressed STOP"
        Control.HANDOFF -> "the user is doing a step you handed over (ask_user)"
        Control.KILLED -> "kill switch is on"
    }

    /** Scaled to [width] and JPEG-encoded: (frame size, bytes). */
    private fun encode(full: Bitmap): Pair<Pair<Int, Int>, ByteArray> {
        val w = minOf(width, full.width)
        val h = (full.height.toLong() * w / full.width).toInt()
        val small = if (w == full.width) full else Bitmap.createScaledBitmap(full, w, h, true)
        val out = ByteArrayOutputStream(48 * 1024)
        small.compress(Bitmap.CompressFormat.JPEG, 55, out)
        if (small !== full) small.recycle()
        return (w to h) to out.toByteArray()
    }

    private fun tell(state: String, reason: String?) {
        Relay.sendJson(JSONObject().put("type", "live").put("state", state).apply { reason?.let { put("reason", it) } })
    }
}

/** Wire format the relay reads: 'F', uint32 header length, JSON header, JPEG bytes. */
object FrameCodec {
    fun pack(seq: Int, size: Pair<Int, Int>, screenW: Int, screenH: Int, jpeg: ByteArray): ByteArray {
        val head = """{"seq":$seq,"w":${size.first},"h":${size.second},"sw":$screenW,"sh":$screenH}""".toByteArray()
        return ByteBuffer.allocate(5 + head.size + jpeg.size)
            .put('F'.code.toByte()).putInt(head.size).put(head).put(jpeg).array()
    }
}
