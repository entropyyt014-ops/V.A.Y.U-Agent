package com.vayu.agent.core

import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.vayu.agent.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Quick Settings tile: the kill switch that needs no buttons and no app.
 * On (armed) -> tap kills VAYU. Off (killed) -> tap re-arms it.
 */
class KillTile : TileService() {
    private var watch: Job? = null

    override fun onStartListening() {
        render()
        watch = CoroutineScope(Dispatchers.Main).launch { Agent.control.collect { render() } }
    }

    override fun onStopListening() {
        watch?.cancel(); watch = null
    }

    override fun onClick() {
        if (Agent.control.value == Control.KILLED || !Prefs.armed) Agent.rearm(applicationContext)
        else Agent.kill(applicationContext)
        render()
    }

    private fun render() {
        val t = qsTile ?: return
        val armed = Prefs.armed && Agent.control.value != Control.KILLED
        t.icon = Icon.createWithResource(this, R.drawable.ic_stat_vayu)
        t.label = if (armed) "Kill VAYU" else "VAYU killed"
        if (android.os.Build.VERSION.SDK_INT >= 29) t.subtitle = if (armed) "AI can use phone" else "Tap to re-arm"
        t.state = if (armed) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.updateTile()
    }
}
