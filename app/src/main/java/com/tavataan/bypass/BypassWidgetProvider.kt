package com.tavataan.bypass

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BypassWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val appContext = context.applicationContext
        RootHandler.init(appContext)
        com.tavataan.bypass.backend.NoRootController.init(appContext)
        receiveAsync {
            val active = if (com.tavataan.bypass.backend.NoRootController.getOperationCategory(appContext) ==
                com.tavataan.bypass.backend.BackendCategory.NO_ROOT
            ) {
                com.tavataan.bypass.backend.NoRootController.enforceBatteryFloorIfNeeded(appContext)
                com.tavataan.bypass.backend.NoRootController.readPassThroughUnprivileged(appContext)
            } else {
                RootHandler.syncAndSanitizeState()
                RootHandler.getBypassState()
            }
            for (id in appWidgetIds) applyVisuals(appContext, appWidgetManager, id, active)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_TOGGLE) {
            val appContext = context.applicationContext
            RootHandler.init(appContext)
            com.tavataan.bypass.backend.NoRootController.init(appContext)
            receiveAsync {
                if (com.tavataan.bypass.backend.NoRootController.getOperationCategory(appContext) ==
                    com.tavataan.bypass.backend.BackendCategory.NO_ROOT
                ) {
                    val res = com.tavataan.bypass.backend.NoRootController.togglePassThrough(appContext)
                    renderAll(appContext, res.active)
                    android.service.quicksettings.TileService.requestListeningState(
                        appContext, ComponentName(appContext, BypassTileService::class.java)
                    )
                    val blocked = res.blockedReason
                    val feedback = when {
                        blocked != null -> RootHandler.formatActivationBlockMessage(
                            context = appContext,
                            targetMode = RootHandler.BypassMode.PASS_THROUGH,
                            reason = blocked,
                            batteryPercent = res.batteryPercent,
                            includeShortcutFallbackHint = false
                        ) to Toast.LENGTH_LONG
                        !res.success -> (res.errorMessage ?: appContext.getString(R.string.no_root_error_executor)) to Toast.LENGTH_LONG
                        else -> null
                    }
                    if (feedback != null) {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(appContext, feedback.first, feedback.second).show()
                        }
                    }
                } else {
                    val result = RootHandler.toggleBypass()
                    renderAll(appContext, result.active)
                    android.service.quicksettings.TileService.requestListeningState(
                        appContext, ComponentName(appContext, BypassTileService::class.java)
                    )
                    val blocked = result.blockedReason
                    val feedback = when {
                        blocked != null -> RootHandler.formatActivationBlockMessage(
                            context = appContext,
                            targetMode = RootHandler.resolveShortcutMode(),
                            reason = blocked,
                            batteryPercent = result.batteryPercent,
                            includeShortcutFallbackHint = true
                        ) to Toast.LENGTH_LONG
                        !result.success -> appContext.getString(R.string.tile_error_root) to Toast.LENGTH_SHORT
                        else -> null
                    }
                    if (feedback != null) {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(appContext, feedback.first, feedback.second).show()
                        }
                    }
                }
            }
        }
    }

    private fun receiveAsync(block: suspend () -> Unit) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                kotlinx.coroutines.withTimeout(8500) { block() }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                android.util.Log.e("BypassWidget", "Widget update failed", error)
            } finally {
                pending.finish()
            }
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val prefs = context.getSharedPreferences("WidgetPrefs", Context.MODE_PRIVATE).edit()
        for (id in appWidgetIds) {
            prefs.remove("dynamic_$id")
        }
        prefs.apply()
    }

    companion object {
        
        // Keep the old action so already-installed PendingIntents continue to work.
        private const val ACTION_TOGGLE = "ACTION_TOGGLE_BYPASS"

        fun updateAllWidgets(context: Context) {
            val appContext = context.applicationContext
            val manager = AppWidgetManager.getInstance(appContext)
            val ids = manager.getAppWidgetIds(ComponentName(appContext, BypassWidgetProvider::class.java))
            if (ids.isEmpty()) return
            // Let the receiver own the asynchronous work and its PendingResult lifetime.
            appContext.sendBroadcast(Intent(appContext, BypassWidgetProvider::class.java).apply {
                action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
            })
        }

        fun renderAll(context: Context, active: Boolean?) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, BypassWidgetProvider::class.java))
            for (id in ids) applyVisuals(context, manager, id, active)
        }

        private fun applyVisuals(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, isActive: Boolean?) {
            val views = RemoteViews(context.packageName, R.layout.widget_bypass)

            val prefs = context.getSharedPreferences("WidgetPrefs", Context.MODE_PRIVATE)
            val useDynamicColor = prefs.getBoolean("dynamic_$appWidgetId", false)
            
            if (useDynamicColor) {
                views.setInt(R.id.widget_root_layout, "setBackgroundResource", R.drawable.bg_widget_dynamic)
            } else {
                views.setInt(R.id.widget_root_layout, "setBackgroundResource", R.drawable.bg_glass_card)
            }
        
            val intent = Intent(context, BypassWidgetProvider::class.java).apply {
                action = ACTION_TOGGLE
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context, appWidgetId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root_layout, pendingIntent)

            views.setTextViewText(R.id.widget_text, when (isActive) {
                true -> "ON"
                false -> "OFF"
                null -> "—"
            })
            val contentColorRes = when {
                useDynamicColor && isActive == true -> R.color.oneui_widget_dynamic_on
                useDynamicColor && isActive == false -> R.color.oneui_widget_dynamic_off
                useDynamicColor -> R.color.oneui_widget_dynamic_unavailable
                isActive == true -> R.color.oneui_accent
                isActive == false -> R.color.oneui_text_secondary
                else -> R.color.oneui_text_tertiary
            }
            views.setColor(R.id.widget_text, "setTextColor", contentColorRes)
            views.setColorStateList(R.id.widget_icon, "setImageTintList", contentColorRes)

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}
