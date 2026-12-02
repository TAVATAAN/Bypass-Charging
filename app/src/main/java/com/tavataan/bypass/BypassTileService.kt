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
        com.tavataan.bypass.backend.NoRootController.init(applicationContext)
        if (toggleJob?.isActive == true) return
        refreshJob?.cancel()
        refreshJob = serviceScope.launch {
            val active = if (com.tavataan.bypass.backend.NoRootController.getOperationCategory(applicationContext) ==
                com.tavataan.bypass.backend.BackendCategory.NO_ROOT
            ) {
                com.tavataan.bypass.backend.NoRootController.enforceBatteryFloorIfNeeded(applicationContext)
                com.tavataan.bypass.backend.NoRootController.readPassThroughUnprivileged(applicationContext)
            } else {
                RootHandler.syncAndSanitizeState()
                RootHandler.getBypassState()
            }
            updateTileVisuals(active)
            BypassWidgetProvider.renderAll(applicationContext, active)
        }
    }

    override fun onClick() {
        super.onClick()
        RootHandler.init(applicationContext)
        com.tavataan.bypass.backend.NoRootController.init(applicationContext)
        if (toggleJob?.isActive == true) return
        refreshJob?.cancel()
        updateTileVisuals(null)
        toggleJob = serviceScope.launch {
            if (com.tavataan.bypass.backend.NoRootController.getOperationCategory(applicationContext) ==
                com.tavataan.bypass.backend.BackendCategory.NO_ROOT
            ) {
                val res = com.tavataan.bypass.backend.NoRootController.togglePassThrough(applicationContext)
                updateTileVisuals(res.active)
                BypassWidgetProvider.renderAll(applicationContext, res.active)
                val blocked = res.blockedReason
                val (message, duration) = when {
                    blocked != null -> RootHandler.formatActivationBlockMessage(
                        context = applicationContext,
                        targetMode = RootHandler.BypassMode.PASS_THROUGH,
                        reason = blocked,
                        batteryPercent = res.batteryPercent,
                        includeShortcutFallbackHint = false
                    ) to Toast.LENGTH_LONG
                    !res.success -> (res.errorMessage ?: getString(R.string.no_root_error_executor)) to Toast.LENGTH_LONG
                    res.active == true -> getString(R.string.bypass_activated) to Toast.LENGTH_SHORT
                    else -> getString(R.string.bypass_deactivated) to Toast.LENGTH_SHORT
                }
                Toast.makeText(applicationContext, message, duration).show()
            } else {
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
