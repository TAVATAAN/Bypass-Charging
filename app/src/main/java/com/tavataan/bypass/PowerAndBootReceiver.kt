package com.tavataan.bypass

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.quicksettings.TileService
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

class PowerAndBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appContext = context.applicationContext
        RootHandler.init(appContext)

        val shouldRun = when (action) {
            Intent.ACTION_BOOT_COMPLETED -> RootHandler.shouldCleanupOnBoot(appContext)
            Intent.ACTION_POWER_DISCONNECTED -> RootHandler.shouldCleanupOnDisconnect(appContext)
            else -> return
        }
        if (!shouldRun) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                withTimeout(7500) {
                    val active = RootHandler.cleanupAllBypass()
                    runCatching {
                        BypassWidgetProvider.renderAll(appContext, active)
                    }
                    runCatching {
                        TileService.requestListeningState(
                            appContext,
                            ComponentName(appContext, BypassTileService::class.java)
                        )
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e("PowerAndBootReceiver", "Cleanup failed for action=$action", error)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
