package com.vayu.agent.core

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat

/** Lets VAYU read, open, answer and dismiss notifications (when the user grants Notification access). */
class NotifListener : NotificationListenerService() {

    companion object {
        @Volatile var instance: NotifListener? = null
            private set

        fun enabled(ctx: Context): Boolean = NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)

        /** "Song — Artist (playing)" from the active media session, if any. */
        fun nowPlaying(ctx: Context): String? {
            if (instance == null) return null
            return try {
                val msm = ctx.getSystemService(MediaSessionManager::class.java)
                val c = msm.getActiveSessions(ComponentName(ctx, NotifListener::class.java)).firstOrNull() ?: return null
                val md = c.metadata
                val name = listOfNotNull(md?.getString(MediaMetadata.METADATA_KEY_TITLE), md?.getString(MediaMetadata.METADATA_KEY_ARTIST))
                    .joinToString(" — ").ifEmpty { c.packageName }
                val st = when (c.playbackState?.state) {
                    PlaybackState.STATE_PLAYING -> "playing"
                    PlaybackState.STATE_PAUSED -> "paused"
                    else -> "stopped"
                }
                "$name ($st)"
            } catch (_: Exception) { null }
        }
    }

    override fun onListenerConnected() { instance = this }
    override fun onListenerDisconnected() { if (instance === this) instance = null }
    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }
}
