package com.vayu.agent.tools

import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.res.Configuration
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.vayu.agent.a11y.VayuAccessibilityService
import com.vayu.agent.core.Agent
import com.vayu.agent.core.NotifListener
import com.vayu.agent.core.Prefs
import com.vayu.agent.screen.Element
import com.vayu.agent.screen.Snapshot
import com.vayu.agent.tools.ToolRouter.CONTAINERS
import com.vayu.agent.tools.ToolRouter.Out
import com.vayu.agent.tools.ToolRouter.app
import com.vayu.agent.tools.ToolRouter.diffSince
import com.vayu.agent.tools.ToolRouter.markAction
import com.vayu.agent.tools.ToolRouter.onOff
import com.vayu.agent.tools.ToolRouter.parseOnOff
import com.vayu.agent.tools.ToolRouter.settledSnap
import com.vayu.agent.tools.ToolRouter.snap
import com.vayu.agent.tools.ToolRouter.start
import com.vayu.agent.tools.ToolRouter.svc
import com.vayu.agent.tools.ToolRouter.tapTarget
import com.vayu.agent.tools.ToolRouter.target
import com.vayu.agent.tools.ToolRouter.tracker
import com.vayu.agent.ui.HelperActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

/** The phone itself: status, quick-settings toggles, volume, brightness, media, torch, wake, unlock, alarms. */
internal object DeviceTools {

    suspend fun run(args: JSONObject): Out {
        val act = args.optString("action").ifBlank { "status" }
        // Volume, ringer and DND changes lower stream volumes: keep the Volume Down kill detector
        // from counting them as the user's presses (it did, and killed VAYU mid-test).
        Agent.quietAudio()
        try { return dispatch(act, normalize(act, args)) } finally { Agent.quietAudio() }
    }

    /** The schema advertises one generic "value"; map it onto each action's own argument. */
    private fun normalize(act: String, args: JSONObject): JSONObject {
        val a = JSONObject(args.toString())
        val v = a.opt("value")?.toString()?.trim() ?: return a
        val key = when (act) {
            "toggle", "torch", "flashlight" -> "state"
            "volume", "brightness" -> "level"
            "media" -> "key"
            "ringer" -> "mode"
            "alarm" -> "time"
            "timer" -> "duration"
            else -> null
        }
        if (key != null && !a.has(key)) a.put(key, v)
        return a
    }

    private suspend fun dispatch(act: String, a: JSONObject): Out = when (act) {
        "status" -> status()
        "toggle" -> toggle(a)
        "volume" -> volume(a)
        "brightness" -> brightness(a)
        "media" -> media(a)
        "torch", "flashlight" -> torch(a)
        "ringer" -> ringer(a)
        "wake" -> wake()
        "unlock" -> unlock(a)
        "alarm" -> alarm(a)
        "timer" -> timer(a)
        else -> throw ToolError("action \"$act\": use status, toggle, volume, brightness, media, torch, ringer, wake, unlock, alarm or timer")
    }

    // ---------------------------------------------------------------- status

    private suspend fun status(): Out {
        // The torch callback reports the current state right after it is registered.
        if (torchOn == null) {
            try { watchTorch(app.getSystemService(CameraManager::class.java)); delay(150) } catch (_: Exception) { }
        }
        val cr = app.contentResolver
        val bm = app.getSystemService(BatteryManager::class.java)
        val am = app.getSystemService(AudioManager::class.java)
        val pm = app.getSystemService(PowerManager::class.java)
        val km = app.getSystemService(KeyguardManager::class.java)
        val nm = app.getSystemService(NotificationManager::class.java)
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = try { cm.getNetworkCapabilities(cm.activeNetwork) } catch (_: Exception) { null }
        val net = when {
            caps == null -> "offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            else -> "online"
        }
        fun vol(s: Int) = "${am.getStreamVolume(s) * 100 / am.getStreamMaxVolume(s).coerceAtLeast(1)}%"
        val ringer = when (am.ringerMode) { AudioManager.RINGER_MODE_SILENT -> "silent"; AudioManager.RINGER_MODE_VIBRATE -> "vibrate"; else -> "ring" }
        val airplane = Settings.Global.getInt(cr, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        val bt = try { app.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled } catch (_: SecurityException) { null }
        val bright = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, -1)
        val autoBright = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, 0) == 1
        val loc = try { app.getSystemService(LocationManager::class.java).isLocationEnabled } catch (_: Exception) { null }
        val dnd = nm.currentInterruptionFilter.let { it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN }
        val dark = app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val st = StatFs(Environment.getDataDirectory().path)
        val time = SimpleDateFormat("EEE d MMM yyyy HH:mm", Locale.US).format(Date())
        val lines = listOf(
            "battery ${bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%${if (bm.isCharging) " charging" else ""}" +
                " · power saving ${onOff(pm.isPowerSaveMode)}",
            "screen ${if (pm.isInteractive) "on" else "off"} · ${if (km.isKeyguardLocked) "locked" else "unlocked"}" +
                "${if (km.isDeviceSecure) " (PIN/password set)" else ""} · dark mode ${onOff(dark)}",
            "network $net · airplane ${onOff(airplane)} · bluetooth ${bt?.let(::onOff) ?: "?"} · location ${loc?.let(::onOff) ?: "?"}",
            "volume media ${vol(AudioManager.STREAM_MUSIC)} · ring ${vol(AudioManager.STREAM_RING)} · alarm ${vol(AudioManager.STREAM_ALARM)}" +
                " · ringer $ringer · do not disturb ${onOff(dnd)}",
            "brightness ${if (bright >= 0) "${bright * 100 / 255}%" else "?"}${if (autoBright) " (auto)" else ""}" +
                " · torch ${torchOn?.let(::onOff) ?: "?"}",
            "storage ${Files.human(st.availableBytes)} free of ${Files.human(st.totalBytes)} · $time ${TimeZone.getDefault().id}",
            "VAYU access: notifications ${onOff(NotifListener.enabled(app))} · modify settings ${onOff(Settings.System.canWrite(app))}" +
                " · files ${onOff(Files.hasAccess(app))} · saved PIN ${onOff(Prefs.pin.isNotEmpty())}",
        )
        return Out(lines.joinToString("\n"))
    }

    // ---------------------------------------------------------------- quick settings toggles

    private val TILES = mapOf(
        "wifi" to listOf("wi-fi", "wi‑fi", "wifi", "wlan", "internet"),
        "bluetooth" to listOf("bluetooth"),
        "airplane" to listOf("airplane", "aeroplane", "flight mode"),
        "torch" to listOf("flashlight", "torch"),
        "location" to listOf("location"),
        "hotspot" to listOf("hotspot", "tethering"),
        "dnd" to listOf("do not disturb", "dnd"),
        "rotation" to listOf("auto-rotate", "auto rotate", "rotate", "portrait", "landscape"),
        "battery_saver" to listOf("battery saver", "power saving", "battery saving", "power mode"),
        "dark_mode" to listOf("dark theme", "dark mode"),
        "mobile_data" to listOf("mobile data", "cellular data"),
        "nfc" to listOf("nfc"),
        "night_light" to listOf("night light", "eye comfort", "blue light"),
        "sync" to listOf("sync"),
        "cast" to listOf("cast", "smart view", "screen cast"),
        "screen_record" to listOf("screen record"),
        "vibrate" to listOf("vibrate", "sound"),
    )
    private val ALIASES = mapOf("wi-fi" to "wifi", "flight" to "airplane", "flight_mode" to "airplane", "airplane_mode" to "airplane",
        "flashlight" to "torch", "auto_rotate" to "rotation", "dark" to "dark_mode", "dark_theme" to "dark_mode",
        "power_saving" to "battery_saver", "data" to "mobile_data", "do_not_disturb" to "dnd", "gps" to "location")

    private fun key(name: String): String {
        val k = name.trim().lowercase().replace(' ', '_').replace('-', '_')
        return ALIASES[k] ?: k
    }

    private fun tileState(e: Element): Boolean? {
        if (e.value == "on") return true
        if (e.value == "off") return false
        val l = e.label.lowercase()
        return when {
            Regex("[,·]\\s*on\\b").containsMatchIn(l) -> true
            Regex("[,·]\\s*off\\b").containsMatchIn(l) -> false
            else -> null
        }
    }

    private fun tileName(e: Element) = cleanTile(e.label)

    private fun shadeOpen(s: Snapshot) = s.info.pkg == VayuAccessibilityService.SYSTEM_UI

    private suspend fun openShade(): Snapshot {
        openShadeFast()
        return snap()
    }

    private suspend fun toggle(a: JSONObject): Out {
        val name = a.optString("name").trim().ifEmpty { throw ToolError("toggle needs name, e.g. wifi, bluetooth, airplane, torch, location, hotspot, dnd, rotation, battery_saver, dark_mode, mobile_data, nfc") }
        val want = a.optString("state", "toggle").trim().lowercase()
        if (want !in setOf("toggle", "") && parseOnOff(want) == null) throw ToolError("state must be on, off or toggle")
        val k = key(name)
        val words = TILES[k] ?: listOf(name.lowercase())
        // Ask Android first: if the setting is already as wanted, no shade, no taps.
        val sys = systemState(k)
        if (sys != null && want != "toggle" && want.isNotEmpty() && parseOnOff(want) == sys) {
            return Out("✓ ${pretty(k, name)} already ${onOff(sys)}")
        }
        val goal = if (want == "toggle" || want.isEmpty()) sys?.not() else parseOnOff(want)
        direct(k, goal)?.let { return it }
        Agent.touch("quick settings: $name")
        if (!openShadeFast()) throw ToolError("Quick settings did not open.")
        // Fast path: ask System UI for the tile by name (one IPC) instead of reading the whole shade.
        // The panel can still be sliding open, so look again for a moment before reading everything.
        var node: AccessibilityNodeInfo? = null
        val t0 = SystemClock.uptimeMillis()
        while (node == null && SystemClock.uptimeMillis() - t0 < 2500) {
            node = findTileNode(words)
            if (node == null) delay(150)
        }
        node?.let { n -> fastToggle(n, k, name, goal)?.let { return it } }
        return slowToggle(name, goal, words)
    }

    /**
     * Settings Android lets VAYU change itself when the matching access is granted: Do Not Disturb
     * (DND access), auto-rotate (Modify system settings), Bluetooth (Android 12 and older). No shade,
     * no taps, nothing that a different Quick Settings layout can break. Null: use the tile.
     */
    @Suppress("DEPRECATION", "MissingPermission")
    private suspend fun direct(k: String, goal: Boolean?): Out? {
        if (goal == null) return null
        val done = try {
            when (k) {
                "dnd" -> {
                    val nm = app.getSystemService(NotificationManager::class.java)
                    if (!nm.isNotificationPolicyAccessGranted) return null
                    markAction()
                    nm.setInterruptionFilter(if (goal) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
                    true
                }
                "rotation" -> {
                    if (!Settings.System.canWrite(app)) return null
                    Settings.System.putInt(app.contentResolver, Settings.System.ACCELEROMETER_ROTATION, if (goal) 1 else 0)
                }
                "bluetooth" -> {
                    if (Build.VERSION.SDK_INT > 32) return null
                    val ad = app.getSystemService(BluetoothManager::class.java)?.adapter ?: return null
                    if (goal) ad.enable() else ad.disable()
                }
                else -> return null
            }
        } catch (_: SecurityException) { return null }
        if (!done) return null
        val t0 = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - t0 < 6000) {
            if (systemState(k) == goal) return Out("✓ ${pretty(k, k)} ${onOff(goal)}")
            delay(150)
        }
        return null // did not take: try the tile
    }

    private fun pretty(k: String, name: String) = when (k) {
        "wifi" -> "Wi-Fi"; "dnd" -> "Do Not Disturb"; "torch" -> "Flashlight"; "rotation" -> "Auto-rotate"
        "battery_saver" -> "Battery saver"; "dark_mode" -> "Dark mode"; "mobile_data" -> "Mobile data"
        "airplane" -> "Airplane mode"; "nfc" -> "NFC"
        else -> name.replaceFirstChar { it.uppercase() }
    }

    /** The real setting behind a tile, read from Android (null: unknown here, trust the tile). */
    private fun systemState(k: String): Boolean? = try {
        val cr = app.contentResolver
        when (k) {
            "wifi" -> app.getSystemService(WifiManager::class.java)?.isWifiEnabled
            "bluetooth" -> app.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled
            "airplane" -> Settings.Global.getInt(cr, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
            "location" -> app.getSystemService(LocationManager::class.java)?.isLocationEnabled
            "dnd" -> app.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter?.let {
                it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
            }
            "rotation" -> Settings.System.getInt(cr, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
            "battery_saver" -> app.getSystemService(PowerManager::class.java)?.isPowerSaveMode
            "dark_mode" -> app.getSystemService(android.app.UiModeManager::class.java)?.nightMode?.let {
                when (it) { android.app.UiModeManager.MODE_NIGHT_YES -> true; android.app.UiModeManager.MODE_NIGHT_NO -> false; else -> null }
            }
            "torch" -> torchOn
            "nfc" -> android.nfc.NfcAdapter.getDefaultAdapter(app)?.isEnabled
            else -> null
        }
    } catch (_: Exception) { null }

    private fun shadeUp() = svc().topPackage() == VayuAccessibilityService.SYSTEM_UI

    private suspend fun openShadeFast(): Boolean {
        markAction()
        svc().global(GLOBAL_ACTION_QUICK_SETTINGS)
        svc().settle(250, 2000, since = ToolRouter.actedAt)
        repeat(15) { if (shadeUp()) return true; delay(100) }
        return false
    }

    private suspend fun closeShadeFast() { ToolRouter.closeShade() }

    /** Best tile node for [words]: visible, switch-like, name first. Null when System UI has none. */
    private fun findTileNode(words: List<String>): AccessibilityNodeInfo? {
        val root = svc().topRoot()?.takeIf { it.packageName == VayuAccessibilityService.SYSTEM_UI } ?: return null
        for (w in words) {
            val hits = try { root.findAccessibilityNodeInfosByText(w) } catch (_: Exception) { emptyList() }
            val tiles = hits.mapNotNull { h ->
                var n: AccessibilityNodeInfo? = h
                var d = 0
                while (n != null && d < 4 && !n.isClickable && !n.isCheckable) { n = n.parent; d++ }
                n?.takeIf { (it.isClickable || it.isCheckable) && it.rangeInfo == null }
            }
            val best = tiles.maxByOrNull { n ->
                val switchy = n.isCheckable || n.className?.contains("Switch") == true ||
                    (Build.VERSION.SDK_INT >= 30 && n.stateDescription != null)
                val starts = tileLabel(n).lowercase().startsWith(w)
                (if (n.isVisibleToUser) 4 else 0) + (if (switchy) 2 else 0) + (if (starts) 1 else 0)
            }
            if (best != null) return best
        }
        return null
    }

    private fun tileLabel(n: AccessibilityNodeInfo): String {
        val text = n.text?.toString()
        val raw = if (text == null || parseOnOff(text) != null) n.contentDescription?.toString() ?: text else text
        return cleanTile(raw ?: "")
    }

    private fun cleanTile(s: String) = s.substringBefore(" · ").substringBefore(",").trim().trimEnd('.', ',', ':', ';').trim()

    private fun stateIn(s: String): Boolean? {
        val l = s.lowercase()
        return when {
            Regex("(^|[,·]\\s*)on\\b").containsMatchIn(l) -> true
            Regex("(^|[,·]\\s*)off\\b").containsMatchIn(l) -> false
            else -> null
        }
    }

    private fun nodeState(n: AccessibilityNodeInfo): Boolean? {
        if (n.isCheckable) return n.isChecked
        if (Build.VERSION.SDK_INT >= 30) n.stateDescription?.toString()?.let { sd -> (parseOnOff(sd) ?: stateIn(sd))?.let { return it } }
        n.text?.toString()?.let { t -> parseOnOff(t)?.let { return it } }
        return stateIn(listOfNotNull(n.contentDescription, n.text).joinToString(","))
    }

    /**
     * Taps the tile, then watches Android's own setting (or the tile, for settings Android does not
     * expose) for the new state. Null: fall back to the slow path.
     */
    private suspend fun fastToggle(n: AccessibilityNodeInfo, k: String, name: String, wanted: Boolean?): Out? {
        if (!n.isVisibleToUser) return null
        val before = tracker.last
        val label = tileLabel(n).ifEmpty { pretty(k, name) }
        val cur = systemState(k) ?: nodeState(n)
        val goal = wanted ?: cur?.not() ?: true
        if (cur == goal) {
            closeShadeFast()
            return Out("✓ $label already ${onOff(goal)}")
        }
        val r = android.graphics.Rect().also { n.getBoundsInScreen(it) }
        val x = r.centerX(); val y = r.centerY()
        val s = svc()
        s.overlay.pointAt(x, y, com.vayu.agent.screen.Box(r.left, r.top, r.right, r.bottom), label)
        markAction()
        val ok = s.overlay.passThrough(x to y) { s.overlay.tapFx(x, y, 0); s.tapAt(x, y) }
        if (!ok && !n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) throw ToolError("The tap on $label was rejected.")
        var now: Boolean? = null
        val t0 = SystemClock.uptimeMillis()
        // Radios (Wi-Fi, Bluetooth, airplane) take a few seconds to switch on slow phones.
        while (SystemClock.uptimeMillis() - t0 < 6000) {
            delay(150)
            now = systemState(k) ?: if (n.refresh()) nodeState(n) else null
            if (now == goal) break
        }
        if (!shadeUp()) {
            val end = ToolRouter.settledSnap().first
            return Out("✓ tapped $label: it opened a screen instead of switching\n" + diffSince(before, end))
        }
        closeShadeFast()
        return when (now) {
            goal -> Out("✓ $label ${onOff(goal)}")
            null -> Out("✓ tapped $label (the tile does not show its state)")
            else -> Out("✗ tapped $label but it is still ${onOff(now)}", true)
        }
    }

    /** Reads the whole shade and pages through it: slower, used when the tile was not found by name. */
    private suspend fun slowToggle(name: String, wanted: Boolean?, words: List<String>): Out {
        val before = tracker.last
        var s = snap()
        // The shade closed or never came up (a slow phone mid-transition): open it once more.
        if (!shadeOpen(s) && openShadeFast()) s = snap()
        var tile: Element? = null
        for (page in 0 until 4) {
            tile = s.elements.firstOrNull { e ->
                e.actionable && e.role !in CONTAINERS && e.role != "slider" && words.any { w -> e.label.lowercase().contains(w) }
            }
            if (tile != null) break
            // More tiles on the next page.
            val pager = s.elements.firstOrNull { it.role == "pager" || it.role == "hscroll" } ?: break
            Touch.swipeOnce(JSONObject().put("direction", "right").put("id", pager.id))
            s = tracker.last ?: snap()
        }
        if (tile == null) {
            val names = s.elements.filter { it.actionable && it.role !in CONTAINERS }.map { tileName(it).take(20) }.distinct().take(20)
            closeShadeFast()
            throw ToolError("No \"$name\" tile in quick settings. Tiles: ${names.joinToString()}")
        }
        val cur = tileState(tile)
        val goal = wanted ?: cur?.not() ?: true
        val label = tileName(tile)
        if (cur == goal) {
            closeShadeFast()
            return Out("✓ $label already ${onOff(goal)}")
        }
        tapTarget(target(tile.id), 0, false, "tapped")
        val after = tracker.last ?: snap()
        val now = after.elements.firstOrNull { it.box.intersects(tile.box) && it.actionable && it.role !in CONTAINERS }?.let(::tileState)
        if (!shadeOpen(after)) return Out("✓ tapped $label: it opened a screen instead of switching\n" + diffSince(before, after))
        closeShadeFast()
        return when {
            now == null || now == goal -> Out("✓ $label ${onOff(goal)}" + if (now == null) " (state not shown on the tile)" else "")
            else -> Out("✗ tapped $label but it is still ${onOff(now)}", true)
        }
    }

    // ---------------------------------------------------------------- sound, light, media

    private fun volume(a: JSONObject): Out {
        val am = app.getSystemService(AudioManager::class.java)
        val streamName = a.optString("stream", "media").lowercase()
        val stream = when (streamName) {
            "media", "music" -> AudioManager.STREAM_MUSIC
            "ring", "ringer" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            "notification" -> AudioManager.STREAM_NOTIFICATION
            "call", "voice" -> AudioManager.STREAM_VOICE_CALL
            else -> throw ToolError("stream must be media, ring, alarm, notification or call")
        }
        val max = am.getStreamMaxVolume(stream).coerceAtLeast(1)
        val was = am.getStreamVolume(stream) * 100 / max
        val v = (a.opt("level") ?: a.opt("value"))?.toString()?.trim()?.lowercase()
            ?: return Out("$streamName volume $was%")
        try {
            when (v) {
                "up", "+" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                "down", "-" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                "mute" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                "unmute" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                "max" -> am.setStreamVolume(stream, max, AudioManager.FLAG_SHOW_UI)
                else -> {
                    val pct = v.removeSuffix("%").toFloatOrNull()?.coerceIn(0f, 100f)
                        ?: throw ToolError("level must be 0-100, up, down, mute, unmute or max")
                    am.setStreamVolume(stream, (pct * max / 100f).roundToInt(), AudioManager.FLAG_SHOW_UI)
                }
            }
        } catch (e: SecurityException) {
            throw ToolError("Android blocked the change (Do Not Disturb?): ${e.message?.take(60)}")
        }
        return Out("✓ $streamName volume ${am.getStreamVolume(stream) * 100 / max}% (was $was%)")
    }

    private suspend fun brightness(a: JSONObject): Out {
        val cr = app.contentResolver
        val v = (a.opt("level") ?: a.opt("value"))?.toString()?.trim()?.lowercase()
        val cur = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, 0) * 100 / 255
        if (v == null) return Out("brightness $cur%")
        if (Settings.System.canWrite(app)) {
            if (v == "auto") {
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC)
                return Out("✓ brightness auto")
            }
            val pct = v.removeSuffix("%").toFloatOrNull()?.coerceIn(0f, 100f) ?: throw ToolError("level must be 0-100 or auto")
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, (pct * 255 / 100).roundToInt().coerceIn(1, 255))
            return Out("✓ brightness ${pct.roundToInt()}% (was $cur%)")
        }
        // No "Modify system settings" permission: move the quick-settings slider like a person would.
        val pct = v.removeSuffix("%").toFloatOrNull()?.coerceIn(0f, 100f)
            ?: throw ToolError("Auto brightness needs VAYU's \"Modify system settings\" access: open_link settings=write_settings, then set_value on.")
        val s = openShade()
        val slider = s.elements.firstOrNull { it.role == "slider" && (it.label.contains("bright", true) || it.label.isEmpty()) }
            ?: s.elements.firstOrNull { it.role == "slider" }
        if (slider == null) {
            closeShadeFast()
            throw ToolError("No brightness slider in quick settings. Allow VAYU \"Modify system settings\": open_link settings=write_settings, then set_value on.")
        }
        val r = Touch.setValue(JSONObject().put("id", slider.id).put("value", pct))
        closeShadeFast()
        return Out("✓ brightness slider → " + (r.text.substringAfter(" = ", "${pct.roundToInt()}%").substringBefore(' ').substringBefore('\n')))
    }

    private suspend fun media(a: JSONObject): Out {
        val k = a.optString("key", "play_pause").lowercase()
        val code = when (k) {
            "play_pause", "toggle" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous", "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> throw ToolError("key must be play_pause, play, pause, next, previous or stop")
        }
        val am = app.getSystemService(AudioManager::class.java)
        val t = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        am.dispatchMediaKeyEvent(KeyEvent(t, t + 50, KeyEvent.ACTION_UP, code, 0))
        delay(600)
        return Out("✓ media $k" + (NotifListener.nowPlaying(app)?.let { " · now: $it" } ?: if (am.isMusicActive) " · audio playing" else " · nothing playing"))
    }

    @Volatile private var torchOn: Boolean? = null
    private var torchCallback: CameraManager.TorchCallback? = null

    private fun watchTorch(cm: CameraManager) {
        if (torchCallback != null) return
        torchCallback = object : CameraManager.TorchCallback() {
            override fun onTorchModeChanged(cameraId: String, enabled: Boolean) { torchOn = enabled }
        }.also { cm.registerTorchCallback(it, android.os.Handler(android.os.Looper.getMainLooper())) }
    }

    private suspend fun torch(a: JSONObject): Out {
        val cm = app.getSystemService(CameraManager::class.java)
        watchTorch(cm)
        delay(150)
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            ?: throw ToolError("This phone has no flashlight.")
        val st = a.optString("state", "toggle").lowercase()
        val goal = if (st == "toggle") !(torchOn ?: false) else parseOnOff(st) ?: throw ToolError("state must be on, off or toggle")
        try { cm.setTorchMode(id, goal) } catch (e: Exception) { throw ToolError("Flashlight busy (camera in use?): ${e.message?.take(60)}") }
        return Out("✓ flashlight ${onOff(goal)}")
    }

    private fun ringer(a: JSONObject): Out {
        val am = app.getSystemService(AudioManager::class.java)
        val mode = when (a.optString("mode").ifBlank { a.optString("state") }.lowercase()) {
            "normal", "ring", "sound", "on" -> AudioManager.RINGER_MODE_NORMAL
            "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
            "silent", "mute", "off" -> AudioManager.RINGER_MODE_SILENT
            else -> throw ToolError("mode must be ring, vibrate or silent")
        }
        try { am.ringerMode = mode } catch (e: SecurityException) {
            val dnd = systemState("dnd") == true
            throw ToolError((if (dnd) "Do Not Disturb is on, so Android" else "Android") +
                " lets only apps with Do Not Disturb access change the ringer. Turn DND off (device action=toggle name=dnd value=off)" +
                " or give VAYU access: open_link settings=dnd_access, then set_value VAYU on.")
        }
        return Out("✓ ringer ${a.optString("mode").ifBlank { a.optString("state") }}")
    }

    // ---------------------------------------------------------------- wake & unlock

    private suspend fun wake(): Out {
        val pm = app.getSystemService(PowerManager::class.java)
        val km = app.getSystemService(KeyguardManager::class.java)
        if (!pm.isInteractive) {
            @Suppress("DEPRECATION")
            val wl = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE, "vayu:wake")
            wl.acquire(5000)
            val t0 = SystemClock.uptimeMillis()
            while (!pm.isInteractive && SystemClock.uptimeMillis() - t0 < 2000) delay(50)
            delay(400)
            wl.release()
        }
        val (after, _) = settledSnap(300, 2000)
        return Out("✓ screen on" + (if (km.isKeyguardLocked) " · locked (device action=unlock)" else "") + "\n" + after.format())
    }

    private suspend fun unlock(a: JSONObject): Out {
        val km = app.getSystemService(KeyguardManager::class.java)
        wake()
        if (!km.isKeyguardLocked) return Out("✓ already unlocked\n" + snap().format())
        Agent.touch("unlocking")
        // 1) Ask Android to dismiss the lock screen: swipe-only locks open, secure locks show the PIN pad.
        val d = CompletableDeferred<Boolean>()
        HelperActivity.unlock = d
        app.startActivity(android.content.Intent(app, HelperActivity::class.java).setAction(HelperActivity.UNLOCK)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
        withTimeoutOrNull(1500) { d.await() }
        if (!km.isKeyguardLocked) return done("✓ unlocked")
        // Still a plain lock screen (no PIN pad yet): swipe up like a thumb.
        var s = settledSnap(300, 2000).first
        if (s.elements.none { isDigit(it, "1") } && s.elements.none { it.role == "input" }) {
            val sb = svc().screenBox()
            markAction()
            svc().swipeLine(sb.cx, sb.b * 85 / 100, sb.cx, sb.b * 35 / 100, 250)
            s = settledSnap(300, 2500).first
            if (!km.isKeyguardLocked) return done("✓ unlocked")
        }
        // 2) Secure lock: enter the PIN / password.
        val pin = a.optString("pin").ifBlank { Prefs.pin }
        if (pin.isEmpty()) throw ToolError("The phone has a PIN/password. Call device action=unlock pin=XXXX (remember=true stores it on the phone), or ask_user.\n" + s.format())
        if (a.optBoolean("remember")) Prefs.pin = pin
        val input = s.elements.firstOrNull { it.role == "input" }
        if (input != null) {
            val n = input.node.ref as? AccessibilityNodeInfo ?: throw ToolError("Password field went away.")
            svc().setText(n, pin)
            delay(150)
            svc().imeEnter(n)
        } else {
            for (ch in pin) {
                val key = s.elements.firstOrNull { isDigit(it, ch.toString()) }
                    ?: throw ToolError("No \"$ch\" key on the lock screen.\n" + s.format())
                svc().overlay.tapFx(key.box.cx, key.box.cy, 0)
                svc().tapAt(key.box.cx, key.box.cy)
                delay(140)
            }
            delay(300)
            if (km.isKeyguardLocked) {
                snap().elements.firstOrNull { it.actionable && it.label.lowercase() in setOf("ok", "enter", "done", "confirm") }
                    ?.let { svc().tapAt(it.box.cx, it.box.cy) }
            }
        }
        val t0 = SystemClock.uptimeMillis()
        while (km.isKeyguardLocked && SystemClock.uptimeMillis() - t0 < 4000) delay(150)
        if (km.isKeyguardLocked) throw ToolError("Still locked: wrong PIN?\n" + snap().format())
        return done("✓ unlocked with PIN")
    }

    private fun isDigit(e: Element, d: String): Boolean {
        val l = e.label.trim()
        return e.actionable && (l == d || l.startsWith("$d ·") || l.startsWith("$d,") || l.startsWith("$d "))
    }

    private suspend fun done(head: String): Out {
        markAction()
        val (after, _) = settledSnap(300, 2500)
        return Out("$head\n" + after.format())
    }

    // ---------------------------------------------------------------- clock

    private suspend fun alarm(a: JSONObject): Out {
        var h = a.optInt("hour", -1)
        var m = a.optInt("minute", 0)
        a.optString("time").trim().lowercase().takeIf { it.isNotEmpty() }?.let { t ->
            val pm = t.endsWith("pm")
            val am = t.endsWith("am")
            val parts = t.removeSuffix("pm").removeSuffix("am").trim().split(':', '.')
            var hh = parts[0].trim().toIntOrNull() ?: throw ToolError("time must look like 07:30 or 7:30 pm")
            if (pm && hh < 12) hh += 12
            if (am && hh == 12) hh = 0
            h = hh
            m = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
        }
        if (h !in 0..23 || m !in 0..59) throw ToolError("Give time=\"07:30\" (24 h, or with am/pm), or hour and minute.")
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, m)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, !a.optBoolean("show"))
        a.optString("label").takeIf { it.isNotBlank() }?.let { i.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        start(i, "set alarms")
        delay(900)
        val next = app.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime
        val at = "%02d:%02d".format(h, m)
        return Out("✓ alarm set for $at" + (next?.let { " · next alarm: " + SimpleDateFormat("EEE HH:mm", Locale.US).format(Date(it)) } ?: ""))
    }

    /** "90", "90s", "5m", "1h", "1h30m", "2 min". */
    private fun seconds(d: String): Int {
        val t = d.lowercase().replace(" ", "")
        t.toIntOrNull()?.let { return it }
        var total = 0
        for (m in Regex("(\\d+)(h|hr|hours?|m|min|mins|minutes?|s|sec|secs|seconds?)").findAll(t)) {
            val n = m.groupValues[1].toInt()
            total += when (m.groupValues[2].first()) { 'h' -> n * 3600; 'm' -> n * 60; else -> n }
        }
        return total
    }

    private suspend fun timer(a: JSONObject): Out {
        val secs = a.optInt("seconds", 0) + a.optInt("minutes", 0) * 60 + a.optInt("hours", 0) * 3600 +
            seconds(a.optString("duration"))
        if (secs !in 1..86_399) throw ToolError("Give value like 90s, 5m or 1h30m (under 24 h).")
        val i = Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, secs)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, !a.optBoolean("show"))
        a.optString("label").takeIf { it.isNotBlank() }?.let { i.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        start(i, "set timers")
        delay(700)
        return Out("✓ timer started: ${secs / 60} min ${secs % 60} s")
    }
}
