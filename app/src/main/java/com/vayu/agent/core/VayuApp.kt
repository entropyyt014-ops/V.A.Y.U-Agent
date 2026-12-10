package com.vayu.agent.core

import android.app.Application
import com.vayu.agent.tools.ToolRouter

class VayuApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        Agent.init()
        Tasks.init(this)
        ToolRouter.init(this)
    }
}
