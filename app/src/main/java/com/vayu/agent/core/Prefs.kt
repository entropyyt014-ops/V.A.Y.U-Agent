package com.vayu.agent.core

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import com.vayu.agent.BuildConfig
import java.security.SecureRandom

object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("vayu", Context.MODE_PRIVATE)
        // Installs from before public builds used the built-in relay without saving it: keep them on it.
        if (!sp.getString(KEY_DEVICE, null).isNullOrEmpty() && !sp.contains(KEY_RELAY))
            sp.edit().putString(KEY_RELAY, LEGACY_RELAY).apply()
        // A new install saves its relay (empty in public builds) with its key, so it never looks like an old one.
        if (sp.getString(KEY_DEVICE, null).isNullOrEmpty())
            sp.edit().putString(KEY_DEVICE, newKey()).putString(KEY_RELAY, BuildConfig.DEFAULT_RELAY_URL.trim().trimEnd('/')).commit()
    }

    var relayUrl: String
        get() = (sp.getString(KEY_RELAY, null) ?: BuildConfig.DEFAULT_RELAY_URL).trim().trimEnd('/')
        set(v) = sp.edit().putString(KEY_RELAY, v.trim().trimEnd('/')).apply()

    val deviceKey: String get() = sp.getString(KEY_DEVICE, "")!!

    fun regenerateKey() = sp.edit().putString(KEY_DEVICE, newKey()).apply()

    /** MCP link to paste into Claude / ChatGPT / Claude Code. */
    val mcpUrl: String get() = if (relayUrl.isEmpty()) "" else "$relayUrl/mcp/$deviceKey"

    /** Show mode = full, slightly slowed animation for recordings. Fast = cursor + ripple only. */
    var showMode: Boolean
        get() = sp.getBoolean("show_mode", true)
        set(v) = sp.edit().putBoolean("show_mode", v).apply()

    var pointerEnabled: Boolean
        get() = sp.getBoolean("pointer", true)
        set(v) = sp.edit().putBoolean("pointer", v).apply()

    /** Pill position from the top (px). 0 = over the status bar, out of the app's way. */
    var pillY: Int
        get() = sp.getInt("pill_y", 0)
        set(v) = sp.edit().putInt("pill_y", v).apply()

    /** False after the kill switch; survives restarts until the user re-arms in the app. */
    var armed: Boolean
        get() = sp.getBoolean("armed", true)
        set(v) = sp.edit().putBoolean("armed", v).commit().let { }

    /** Lock-screen PIN/password the AI may use (device action=unlock remember=true). The user's choice. */
    var pin: String
        get() = sp.getString("pin", "") ?: ""
        set(v) = sp.edit().putString("pin", v).apply()

    var volumeKill: Boolean
        get() = sp.getBoolean("volume_kill", true)
        set(v) = sp.edit().putBoolean("volume_kill", v).apply()

    private fun newKey(): String {
        val b = ByteArray(18).also { SecureRandom().nextBytes(it) }
        return Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    private const val LEGACY_RELAY = "https://vayu-relay.onrender.com"
    private const val KEY_RELAY = "relay_url"
    private const val KEY_DEVICE = "device_key"
}
