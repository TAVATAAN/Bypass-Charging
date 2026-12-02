package com.tavataan.bypass

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter

class BypassApplication : Application() {
    private val powerDisconnectReceiver = PowerAndBootReceiver()

    override fun onCreate() {
        super.onCreate()
        RootHandler.init(this)
        com.tavataan.bypass.backend.NoRootController.init(this)
        registerReceiver(
            powerDisconnectReceiver,
            IntentFilter(Intent.ACTION_POWER_DISCONNECTED),
            Context.RECEIVER_EXPORTED
        )
    }
}
