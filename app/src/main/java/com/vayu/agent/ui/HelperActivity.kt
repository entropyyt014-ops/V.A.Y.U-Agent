package com.vayu.agent.ui

import android.app.Activity
import android.app.KeyguardManager
import android.content.ClipboardManager
import android.os.Bundle
import kotlinx.coroutines.CompletableDeferred

/**
 * Invisible, momentary window for the two things Android only allows a focused/visible app:
 * reading the clipboard (Android 10+) and asking to dismiss the lock screen.
 */
class HelperActivity : Activity() {

    companion object {
        const val CLIP = "com.vayu.agent.CLIP"
        const val UNLOCK = "com.vayu.agent.UNLOCK"
        @Volatile var clip: CompletableDeferred<String?>? = null
        @Volatile var unlock: CompletableDeferred<Boolean>? = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent?.action) {
            UNLOCK -> {
                setShowWhenLocked(true)
                setTurnScreenOn(true)
                val km = getSystemService(KeyguardManager::class.java)
                km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() { unlock?.complete(true); finish() }
                    override fun onDismissCancelled() { unlock?.complete(false); finish() }
                    override fun onDismissError() { unlock?.complete(false); finish() }
                })
                window.decorView.postDelayed({ if (!isFinishing) { unlock?.complete(false); finish() } }, 30_000)
            }
            CLIP -> window.decorView.postDelayed({ if (!isFinishing) { clip?.complete(null); finish() } }, 3500)
            else -> finish()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && intent?.action == CLIP) {
            val t = try {
                val cm = getSystemService(ClipboardManager::class.java)
                cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
            } catch (_: Exception) { null }
            clip?.complete(t ?: "")
            finish()
        }
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
