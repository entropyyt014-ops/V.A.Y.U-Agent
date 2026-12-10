package com.vayu.agent.tools

import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_POWER_DIALOG
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN
import android.app.SearchManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import com.vayu.agent.a11y.VayuAccessibilityService
import com.vayu.agent.core.Agent
import com.vayu.agent.tools.ToolRouter.Out
import com.vayu.agent.tools.ToolRouter.actedAt
import com.vayu.agent.tools.ToolRouter.app
import com.vayu.agent.tools.ToolRouter.diffSince
import com.vayu.agent.tools.ToolRouter.markAction
import com.vayu.agent.tools.ToolRouter.settleOnPackage
import com.vayu.agent.tools.ToolRouter.settledSnap
import com.vayu.agent.tools.ToolRouter.snap
import com.vayu.agent.tools.ToolRouter.start
import com.vayu.agent.tools.ToolRouter.startAndSettle
import com.vayu.agent.tools.ToolRouter.svc
import com.vayu.agent.tools.ToolRouter.tracker
import kotlinx.coroutines.delay
import org.json.JSONObject

/** Moving around: system keys, apps, links, settings pages, waiting. */
internal object Nav {

    suspend fun pressKey(a: JSONObject): Out {
        val s = svc()
        val key = a.optString("key").trim().lowercase()
        when (key) {
            "previous_app", "last_app", "switch_app" -> return previousApp()
            "volume_up", "volume_down", "mute" -> return DeviceTools.run(JSONObject().put("action", "volume")
                .put("level", key.removePrefix("volume_")))
            "play_pause", "play", "pause", "next", "previous", "media_next", "media_previous" -> return DeviceTools.run(
                JSONObject().put("action", "media").put("key", key.removePrefix("media_")))
            "backspace", "delete" -> return Type.edit(JSONObject().put("action", "backspace").put("count", a.optInt("times", 1)))
        }
        val before = tracker.last
        val times = a.optInt("times", 1).coerceIn(1, 10)
        Agent.touch("pressing $key")
        for (i in 0 until times) {
            markAction()
            val ok = when (key) {
                "back" -> s.global(GLOBAL_ACTION_BACK)
                "home" -> s.global(GLOBAL_ACTION_HOME)
                "recents" -> s.global(GLOBAL_ACTION_RECENTS)
                "notifications" -> s.global(GLOBAL_ACTION_NOTIFICATIONS)
                "quick_settings" -> s.global(GLOBAL_ACTION_QUICK_SETTINGS)
                "lock" -> s.global(GLOBAL_ACTION_LOCK_SCREEN)
                "save_screenshot", "screenshot" -> s.global(GLOBAL_ACTION_TAKE_SCREENSHOT)
                "power_menu", "power" -> s.global(GLOBAL_ACTION_POWER_DIALOG)
                "split_screen" -> s.global(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
                "enter", "search", "send", "done", "go" -> s.imeEnter(null)
                else -> throw ToolError("Unknown key \"$key\". Keys: back, home, recents, enter, notifications, quick_settings, lock, previous_app, save_screenshot, power_menu, split_screen, volume_up, volume_down, mute, play_pause, next, previous, backspace")
            }
            if (!ok) throw ToolError("Key \"$key\" was not accepted here.")
            if (i < times - 1) s.settle(250, 1500, since = actedAt)
        }
        if (key == "home") homePackage()?.let { home ->
            // A slow phone can still show the old app a second after the press: wait for the launcher.
            val t0 = SystemClock.uptimeMillis()
            while (s.topPackage() != home && SystemClock.uptimeMillis() - t0 < 3000) delay(100)
        }
        val (after, ms) = settledSnap(300, 4000)
        val what = if (times > 1) "$key ×$times" else key
        return Out("✓ pressed $what · ${ms}ms\n" + diffSince(before, after))
    }

    private fun homePackage(): String? = app.packageManager.resolveActivity(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY,
    )?.activityInfo?.packageName

    private suspend fun previousApp(): Out {
        val s = svc()
        val cur = snap().info.pkg
        val skip = setOf(cur, homePackage(), app.packageName, VayuAccessibilityService.SYSTEM_UI)
        val prev = s.recentPackages().firstOrNull { it !in skip }
        val launch = prev?.let { app.packageManager.getLaunchIntentForPackage(it) }
        if (launch != null) {
            Agent.touch("back to ${s.appLabel(prev)}")
            launch.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            start(launch, "open ${s.appLabel(prev)}")
            val (after, ms) = settleOnPackage(prev)
            return Out("✓ switched to ${s.appLabel(prev)} · ${ms}ms\n" + after.format())
        }
        // Unknown history (VAYU just started): the system's own quick switch.
        markAction()
        s.global(GLOBAL_ACTION_RECENTS)
        delay(450)
        s.global(GLOBAL_ACTION_RECENTS)
        val (after, ms) = settledSnap(400, 4000)
        return Out("✓ quick-switched apps · ${ms}ms\n" + after.format())
    }

    suspend fun openApp(a: JSONObject): Out {
        val name = a.optString("name")
        val found = Apps.resolve(app, name) ?: run {
            val sug = Apps.suggestions(app, name)
            throw ToolError("No app matches \"$name\"." + if (sug.isNotEmpty()) " Close: " + sug.joinToString { "${it.label} = ${it.pkg}" } else " Use apps action=list.")
        }
        Agent.touch("opening ${found.label}")
        val intent = app.packageManager.getLaunchIntentForPackage(found.pkg)
            ?: throw ToolError("${found.label} has no launcher screen.")
        intent.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        start(intent, "open ${found.label}")
        val (after, ms) = settleOnPackage(found.pkg)
        return Out("✓ opened ${found.label} · ${ms}ms\n" + after.format())
    }

    /** Named Settings pages: one call instead of three screens of navigation. */
    val SETTINGS = linkedMapOf(
        "main" to Settings.ACTION_SETTINGS,
        "wifi" to Settings.ACTION_WIFI_SETTINGS,
        "bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS,
        "network" to Settings.ACTION_WIRELESS_SETTINGS,
        "mobile_data" to Settings.ACTION_DATA_ROAMING_SETTINGS,
        "data_usage" to Settings.ACTION_DATA_USAGE_SETTINGS,
        "airplane" to Settings.ACTION_AIRPLANE_MODE_SETTINGS,
        "hotspot" to "android.settings.TETHER_SETTINGS",
        "vpn" to Settings.ACTION_VPN_SETTINGS,
        "nfc" to Settings.ACTION_NFC_SETTINGS,
        "display" to Settings.ACTION_DISPLAY_SETTINGS,
        "night_light" to Settings.ACTION_NIGHT_DISPLAY_SETTINGS,
        "sound" to Settings.ACTION_SOUND_SETTINGS,
        "dnd" to Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS,
        "notifications" to "android.settings.NOTIFICATION_SETTINGS",
        "battery" to Intent.ACTION_POWER_USAGE_SUMMARY,
        "battery_saver" to Settings.ACTION_BATTERY_SAVER_SETTINGS,
        "storage" to Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
        "apps" to Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS,
        "default_apps" to Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS,
        "location" to Settings.ACTION_LOCATION_SOURCE_SETTINGS,
        "security" to Settings.ACTION_SECURITY_SETTINGS,
        "privacy" to Settings.ACTION_PRIVACY_SETTINGS,
        "accessibility" to Settings.ACTION_ACCESSIBILITY_SETTINGS,
        "date" to Settings.ACTION_DATE_SETTINGS,
        "language" to Settings.ACTION_LOCALE_SETTINGS,
        "keyboard" to Settings.ACTION_INPUT_METHOD_SETTINGS,
        "accounts" to Settings.ACTION_SYNC_SETTINGS,
        "cast" to Settings.ACTION_CAST_SETTINGS,
        "home_app" to Settings.ACTION_HOME_SETTINGS,
        "developer" to Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
        "about" to Settings.ACTION_DEVICE_INFO_SETTINGS,
        // Special permissions (default: VAYU's own page, so the AI can grant VAYU a power).
        "app" to Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        "app_notifications" to Settings.ACTION_APP_NOTIFICATION_SETTINGS,
        "notification_access" to Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS,
        "dnd_access" to Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS,
        "write_settings" to Settings.ACTION_MANAGE_WRITE_SETTINGS,
        "overlay" to Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        "unknown_apps" to Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
        "all_files" to Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
        "usage_access" to Settings.ACTION_USAGE_ACCESS_SETTINGS,
        "battery_optimization" to Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
    )
    private val PER_APP = setOf("app", "write_settings", "overlay", "unknown_apps", "all_files")

    suspend fun openLink(a: JSONObject): Out {
        val url = a.optString("url").trim()
        val search = a.optString("search").trim()
        val page = a.optString("settings").trim().lowercase()
        when {
            page.isNotEmpty() -> return settingsPage(page, a.optString("package").trim())
            search.isNotEmpty() -> {
                Agent.touch("searching \"${search.take(24)}\"")
                val web = Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, search)
                val (after, ms) = if (web.resolveActivity(app.packageManager) != null) startAndSettle(web, "search the web")
                else startAndSettle(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(search))), "open a browser")
                return Out("✓ searched \"${search.take(40)}\" · ${ms}ms\n" + after.format())
            }
            url.isEmpty() -> throw ToolError("Give url, search or settings.")
        }
        Agent.touch("opening ${url.take(30)}")
        val full = if (Regex("^[a-z][a-z0-9+.-]*:", RegexOption.IGNORE_CASE).containsMatchIn(url)) url else "https://$url"
        val intent = if (full.startsWith("intent:")) Intent.parseUri(full, Intent.URI_INTENT_SCHEME)
        else Intent(Intent.ACTION_VIEW, Uri.parse(full))
        a.optString("package").takeIf { it.isNotBlank() }?.let { p -> intent.setPackage(Apps.resolve(app, p)?.pkg ?: p) }
        val (after, ms) = startAndSettle(intent, "open $url")
        return Out("✓ opened link · ${ms}ms\n" + after.format())
    }

    private suspend fun settingsPage(page: String, pkgArg: String): Out {
        val action = SETTINGS[page] ?: page.takeIf { it.startsWith("android.settings.") }
            ?: throw ToolError("Unknown settings page \"$page\". Pages: ${SETTINGS.keys.joinToString()}")
        val pkg = if (pkgArg.isEmpty()) app.packageName else (Apps.resolve(app, pkgArg)?.pkg ?: pkgArg)
        // CLEAR_TASK: otherwise Android only brings back the Settings task as it was left
        // (e.g. on the Sound page) when its first screen happens to be this same page.
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
        if (page in PER_APP) intent.data = Uri.parse("package:$pkg")
        if (page == "app_notifications") intent.putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
        Agent.touch("opening $page settings")
        if (intent.resolveActivity(app.packageManager) == null) {
            if (page == "hotspot" || page == "notifications") return settingsPage(if (page == "hotspot") "network" else "main", pkgArg)
            throw ToolError("This phone has no \"$page\" settings page.")
        }
        val (after, ms) = startAndSettle(intent, "open $page settings")
        return Out("✓ opened $page settings · ${ms}ms\n" + after.format())
    }

    suspend fun waitFor(a: JSONObject): Out {
        val q = a.optString("text").trim()
        val before = tracker.last
        if (q.isEmpty()) {
            val ms = a.optLong("ms", 1000).coerceIn(50, 120_000)
            Agent.touch("waiting ${"%.1f".format(ms / 1000.0)}s")
            delay(ms)
            return Out("✓ waited ${ms}ms\n" + diffSince(before, snap()))
        }
        val gone = a.optBoolean("gone")
        val timeout = a.optLong("timeout_ms", 10_000).coerceIn(500, 120_000)
        Agent.touch(if (gone) "waiting for \"$q\" to go" else "waiting for \"$q\"")
        val t0 = SystemClock.uptimeMillis()
        while (true) {
            val s = snap()
            // An input counts only by its name ("First name"), never by what is typed in it: the text the AI
            // just typed must not satisfy its own wait.
            val present = s.elements.any {
                if (it.role == "input") it.label.contains(q, true) && it.value?.contains(q, true) != true
                else it.label.contains(q, true) || (it.value?.contains(q, true) ?: false)
            }
            if (present != gone) {
                return Out("✓ \"$q\" ${if (gone) "gone" else "visible"} after ${SystemClock.uptimeMillis() - t0}ms\n" + diffSince(before, s))
            }
            if (SystemClock.uptimeMillis() - t0 > timeout) {
                throw ToolError("Timed out after ${timeout}ms waiting for \"$q\"${if (gone) " to disappear" else ""}.\n" + diffSince(before, s))
            }
            svc().settle(250, 1000)
        }
    }
}
