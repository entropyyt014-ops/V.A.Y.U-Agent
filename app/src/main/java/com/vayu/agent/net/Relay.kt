package com.vayu.agent.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.util.Log
import com.vayu.agent.BuildConfig
import com.vayu.agent.core.Agent
import com.vayu.agent.core.Conn
import com.vayu.agent.core.Control
import com.vayu.agent.core.Prefs
import com.vayu.agent.live.LiveStream
import com.vayu.agent.tools.ToolRouter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Outbound WebSocket to the relay. The phone never needs a public IP or open port:
 * it dials out, the relay forwards tool calls down this socket.
 */
object Relay {
    private const val TAG = "VayuRelay"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    @Volatile private var ws: WebSocket? = null
    @Volatile private var running = false
    private var loop: Job? = null
    private var keepAwake: Job? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var wake: (() -> Unit)? = null

    fun start(ctx: Context) {
        if (running) return
        if (Prefs.relayUrl.isEmpty()) {
            Agent.conn.value = Conn.NO_RELAY
            Agent.connDetail.value = "Set the relay URL in the app"
            return
        }
        running = true
        loop = scope.launch { runLoop() }
        keepAwake = scope.launch { keepRelayAwake() }
        registerNetwork(ctx)
    }

    /** Live frame to the relay; false (frame dropped) when offline or the uplink is backed up. */
    fun sendFrame(bytes: ByteArray): Boolean {
        val s = ws ?: return false
        if (s.queueSize() > 512 * 1024) return false // slow mobile data: drop frames, never queue them
        return s.send(bytes.toByteString())
    }

    fun sendJson(o: JSONObject) { ws?.send(o.toString()) }

    fun stop() {
        LiveStream.stop()
        running = false
        loop?.cancel(); keepAwake?.cancel()
        ws?.cancel() // immediate, also for a socket that is still connecting
        ws = null
        Agent.conn.value = Conn.OFF
        Agent.connDetail.value = "Disconnected"
    }

    /**
     * Checks that [raw] (anything the user pasted) reaches a VAYU relay. Returns its address, or null and why not.
     * A free Render service that has slept takes up to a minute to answer, hence the long timeout.
     */
    suspend fun probe(raw: String): Pair<String?, String> = withContext(Dispatchers.IO) {
        val url = RelayAddress.find(raw) ?: return@withContext null to "That isn't a web address. Copy the one ending in onrender.com."
        try {
            http.newBuilder().callTimeout(75, TimeUnit.SECONDS).readTimeout(75, TimeUnit.SECONDS).pingInterval(0, TimeUnit.SECONDS).build()
                .newCall(Request.Builder().url("$url/health").build()).execute().use { r ->
                    val name = runCatching { JSONObject(r.body?.string().orEmpty()).optString("name") }.getOrDefault("")
                    if (r.isSuccessful && name == "vayu-relay") url to "ok"
                    else null to "$url answers, but it isn't a VAYU relay (HTTP ${r.code}). Still deploying? Wait until Render says Live."
                }
        } catch (e: Exception) {
            null to "No answer from $url. If Render still shows Deploying, wait until it says Live and try again."
        }
    }

    fun restart(ctx: Context) {
        stop()
        start(ctx)
    }

    private suspend fun runLoop() {
        var attempt = 0
        while (running && scope.isActive) {
            Agent.conn.value = Conn.CONNECTING
            val closed = kotlinx.coroutines.CompletableDeferred<Unit>()
            wake = { closed.complete(Unit) }
            val wsUrl = Prefs.relayUrl
                .replaceFirst("https://", "wss://")
                .replaceFirst("http://", "ws://") + "/phone?key=" + Prefs.deviceKey
            val req = Request.Builder().url(wsUrl).build()
            val socket = http.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    // Stopped/killed while this socket was connecting: never come online.
                    if (!running || (ws != null && ws !== webSocket) || Agent.control.value == Control.KILLED) {
                        webSocket.cancel(); return
                    }
                    attempt = 0
                    Agent.conn.value = Conn.ONLINE
                    Agent.connDetail.value = "Connected to ${Prefs.relayUrl.removePrefix("https://")}"
                    webSocket.send(JSONObject()
                        .put("type", "hello")
                        .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
                        .put("android", Build.VERSION.SDK_INT)
                        .put("app", BuildConfig.VERSION_NAME)
                        .put("live", LiveStream.supported())
                        .toString())
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val m = try { JSONObject(text) } catch (_: Exception) { return }
                    if (m.optString("type") == "live") {
                        if (m.optBoolean("on")) LiveStream.start(m.optDouble("fps", 1.0), m.optInt("width", 540)) else LiveStream.stop()
                        return
                    }
                    if (m.optString("type") != "call") return
                    val id = m.optString("id")
                    val name = m.optString("name")
                    val args = m.optJSONObject("arguments") ?: JSONObject()
                    scope.launch {
                        val result = ToolRouter.call(name, args)
                        webSocket.send(JSONObject().put("type", "result").put("id", id).put("result", result).toString())
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { closed.complete(Unit) }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    Log.w(TAG, "relay failure: ${t.message}")
                    Agent.connDetail.value = t.message ?: "connection failed"
                    closed.complete(Unit)
                }
            })
            ws = socket
            closed.await()
            ws = null
            LiveStream.stop() // the relay forgets live mode when the socket drops
            if (!running) break
            if (Agent.control.value == Control.KILLED) break
            Agent.conn.value = Conn.ERROR
            val backoff = listOf(1L, 2, 4, 8, 15, 30)[minOf(attempt, 5)]
            attempt++
            // Wait for the backoff, or wake early when the network comes back.
            val wakeEarly = kotlinx.coroutines.CompletableDeferred<Unit>()
            wake = { wakeEarly.complete(Unit) }
            kotlinx.coroutines.withTimeoutOrNull(backoff * 1000) { wakeEarly.await() }
        }
    }

    /** Render's free tier sleeps without inbound HTTP traffic; a cheap GET every 10 min prevents it. */
    private suspend fun keepRelayAwake() {
        while (running) {
            delay(10 * 60 * 1000L)
            try {
                http.newCall(Request.Builder().url(Prefs.relayUrl + "/health").build()).execute().close()
            } catch (_: Exception) { }
        }
    }

    private fun registerNetwork(ctx: Context) {
        if (netCallback != null) return
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (Agent.conn.value != Conn.ONLINE) wake?.invoke()
            }
        }
        try {
            cm.registerDefaultNetworkCallback(cb)
            netCallback = cb
        } catch (_: Exception) { }
    }
}
