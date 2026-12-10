package com.vayu.agent.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vayu.agent.a11y.VayuAccessibilityService
import com.vayu.agent.core.Agent
import com.vayu.agent.core.AgentService
import com.vayu.agent.core.NotifListener
import com.vayu.agent.core.Prefs
import com.vayu.agent.net.Relay
import com.vayu.agent.net.RelayAddress

class MainActivity : ComponentActivity() {
    private var resumeTick by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(V.Paper.toArgb(), V.Ink.toArgb()),
            navigationBarStyle = SystemBarStyle.light(V.Paper.toArgb(), V.Ink.toArgb()),
        )
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        handleLink(intent)
        AgentService.start(this)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = V.Ink, background = V.Paper, surface = V.Card)) {
                VayuApp(resumeTick)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLink(intent)
    }

    /** vayu://relay?url=https://my-relay.onrender.com */
    private fun handleLink(i: Intent?) {
        val data = i?.data ?: return
        if (data.scheme != "vayu" || data.host != "relay") return
        val url = RelayAddress.find(data.getQueryParameter("url")) ?: return
        if (url == Prefs.relayUrl) return // already on it: don't drop a working connection
        Prefs.relayUrl = url
        Relay.restart(this)
        resumeTick++
    }

    override fun onResume() {
        super.onResume()
        resumeTick++
    }
}

enum class Page { HOME, TASK, SETTINGS }

@Composable
private fun VayuApp(tick: Int) {
    var page by rememberSaveable { mutableStateOf(Page.HOME) }
    val task by Agent.task.collectAsStateWithLifecycle()
    // What is granted is read when VAYU comes to the front (every Settings trip ends with onResume),
    // not polled: each check is several calls into the system.
    var access by androidx.compose.runtime.remember { mutableStateOf<Access?>(null) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(tick) { access = Access.of(ctx) }
    // A task that starts while VAYU is open shows its live view.
    LaunchedEffect(task?.id, task?.active) {
        if (task?.active == true && page == Page.HOME) page = Page.TASK
    }
    BackHandler(enabled = page != Page.HOME) { page = Page.HOME }
    Box(Modifier.fillMaxSize().background(V.Paper).statusBarsPadding().navigationBarsPadding().imePadding()) {
        val a = access
        if (a != null) when (page) {
            Page.HOME -> HomeScreen(a, openTask = { page = Page.TASK }, openSettings = { page = Page.SETTINGS })
            Page.TASK -> TaskScreen(onHome = { page = Page.HOME })
            Page.SETTINGS -> SettingsScreen(a, tick, onBack = { page = Page.HOME })
        }
    }
}

// ---------------------------------------------------------------- what is granted

internal fun a11yOn(ctx: Context): Boolean {
    if (VayuAccessibilityService.instance != null) return true
    val s = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
    return s.split(':').any { it.startsWith(ctx.packageName + "/") }
}

internal val CALL_PERMS = arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_CONTACTS)

internal data class Access(
    val screen: Boolean, val battery: Boolean, val files: Boolean, val notifications: Boolean,
    val calls: Boolean, val settings: Boolean, val dnd: Boolean, val install: Boolean,
) {
    val essentials get() = screen && battery
    val all get() = screen && battery && files && notifications && calls && settings && dnd && install
    val count get() = listOf(screen, battery, files, notifications, calls, settings, dnd, install).count { it }

    companion object {
        fun of(ctx: Context) = Access(
            screen = a11yOn(ctx),
            battery = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName),
            files = com.vayu.agent.tools.Files.hasAccess(ctx),
            notifications = NotifListener.enabled(ctx),
            calls = CALL_PERMS.all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED },
            settings = Settings.System.canWrite(ctx),
            dnd = ctx.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted,
            install = ctx.packageManager.canRequestPackageInstalls(),
        )
    }
}

/** "Galaxy A30" on Samsung (the name set in Settings › About phone), else the model. */
internal fun deviceName(ctx: Context): String =
    Settings.Global.getString(ctx.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: Build.MODEL
