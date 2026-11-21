package com.tavataan.bypass

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import kotlinx.coroutines.*

class BypassTileService : TileService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var refreshJob: Job? = null
    private var toggleJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        RootHandler.init(applicationContext)
        if (toggleJob?.isActive == true) return
        refreshJob?.cancel()
        refreshJob = serviceScope.launch {
            RootHandler.syncAndSanitizeState()
            val active = RootHandler.getBypassState()
            updateTileVisuals(active)
            BypassWidgetProvider.renderAll(applicationContext, active)
        }
    }

    override fun onClick() {
        super.onClick()
        RootHandler.init(applicationContext)
        if (toggleJob?.isActive == true) return
        refreshJob?.cancel()
        updateTileVisuals(null)
        toggleJob = serviceScope.launch {
            val result = RootHandler.toggleBypass()
            updateTileVisuals(result.active)
            BypassWidgetProvider.renderAll(applicationContext, result.active)
            val blocked = result.blockedReason
            val (message, duration) = when {
                blocked != null -> RootHandler.formatActivationBlockMessage(
                    context = applicationContext,
                    targetMode = RootHandler.resolveShortcutMode(),
                    reason = blocked,
                    batteryPercent = result.batteryPercent,
                    includeShortcutFallbackHint = true
                ) to Toast.LENGTH_LONG
                !result.success -> getString(R.string.tile_error_root) to Toast.LENGTH_SHORT
                result.active == true -> getString(R.string.bypass_activated) to Toast.LENGTH_SHORT
                else -> getString(R.string.bypass_deactivated) to Toast.LENGTH_SHORT
            }
            Toast.makeText(applicationContext, message, duration).show()
        }
    }

    override fun onStopListening() {
        refreshJob?.cancel()
        super.onStopListening()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun updateTileVisuals(active: Boolean?) {
        val tile = qsTile ?: return
        tile.state = when (active) {
            true -> Tile.STATE_ACTIVE
            false -> Tile.STATE_INACTIVE
            null -> Tile.STATE_UNAVAILABLE
        }
        tile.label = getString(when (active) {
            true -> R.string.bypass_on
            false -> R.string.bypass_off
            null -> R.string.app_name
        })
        tile.updateTile()
    }
}
