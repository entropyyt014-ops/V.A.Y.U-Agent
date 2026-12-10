package com.vayu.agent.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.vayu.agent.R
import com.vayu.agent.net.Relay
import com.vayu.agent.ui.MainActivity
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Keeps the relay connection alive and puts STOP / Take over / Kill in the notification. */
class AgentService : Service() {
    private val scope = MainScope()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        ensureChannel(this)
        ServiceCompat.startForeground(
            this, NOTIF_ID, build("Starting…"),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        Relay.start(this)
        // Only a change of state reposts the notification. It used to repost on every status line
        // (several times per AI action), and each repost makes System UI rebuild the notification:
        // on a slow phone that alone stutters the status bar and the shade.
        scope.launch {
            combine(Agent.conn, Agent.control, Agent.task) { c, ctl, t ->
                when {
                    ctl == Control.KILLED -> "Kill switch on"
                    ctl == Control.PAUSED -> "You have control"
                    ctl == Control.STOPPED -> "Stopped · tap Resume in the app"
                    ctl == Control.HANDOFF -> "Waiting for you"
                    c == Conn.NO_RELAY && t?.active != true -> "Set up your relay in the app"
                    t?.active == true -> "Working on a task"
                    c == Conn.ONLINE -> "Online · ready"
                    else -> "Connecting…"
                }
            }.distinctUntilChanged().collect { line ->
                getSystemService(NotificationManager::class.java).notify(NOTIF_ID, build(line))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Agent.control.value != Control.KILLED) Relay.start(this)
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        super.onDestroy()
    }

    private fun build(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_vayu)
            .setContentTitle("VAYU")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        if (Agent.control.value != Control.KILLED) {
            b.addAction(0, "Stop", action(ACTION_STOP))
            b.addAction(0, if (Agent.control.value == Control.ACTIVE) "Take over" else "Resume", action(ACTION_TOGGLE))
            b.addAction(0, "Kill", action(ACTION_KILL))
        }
        return b.build()
    }

    private fun action(a: String) = PendingIntent.getBroadcast(
        this, a.hashCode(), Intent(this, ControlReceiver::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val CHANNEL = "vayu"
        const val NOTIF_ID = 7
        const val ACTION_STOP = "com.vayu.agent.STOP"
        const val ACTION_TOGGLE = "com.vayu.agent.TOGGLE"
        const val ACTION_KILL = "com.vayu.agent.KILL"

        @Volatile var running = false
            private set

        fun start(ctx: Context) {
            if (!Prefs.armed || running) return
            val i = Intent(ctx, AgentService::class.java)
            // Prefer startService: our process is in the foreground (activity or system-bound
            // accessibility service), and it avoids startForegroundService's hard 5-10 s
            // deadline, which a slow phone can miss while the UI is still starting.
            try {
                ctx.startService(i)
            } catch (_: IllegalStateException) {
                try { ctx.startForegroundService(i) } catch (_: Exception) { Relay.start(ctx) }
            }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, AgentService::class.java))
        }

        fun ensureChannel(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "VAYU agent", NotificationManager.IMPORTANCE_LOW))
            }
        }
    }
}

class ControlReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            AgentService.ACTION_STOP -> Agent.stop()
            AgentService.ACTION_TOGGLE -> if (Agent.control.value == Control.ACTIVE) Agent.takeOver() else Agent.resume()
            AgentService.ACTION_KILL -> Agent.kill(ctx)
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> AgentService.start(ctx)
        }
    }
}
