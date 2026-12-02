package com.tavataan.bypass

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import com.tavataan.bypass.backend.BackendCategory
import com.tavataan.bypass.backend.NoRootController
import com.tavataan.bypass.backend.NoRootExecutor
import com.tavataan.bypass.backend.PassThroughHelperClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shared One UI-consistent No-Root setup flows (1-tap Shizuku Helper install,
 * ADB persistent export/commands, and Direct Shizuku mode).
 */
object NoRootSetupHelper {

    fun installHelperViaShizuku(
        context: Context,
        scope: CoroutineScope,
        onComplete: (Boolean, String) -> Unit
    ) {
        if (!ShizukuManager.isShizukuInstalled(context)) {
            onComplete(false, context.getString(R.string.no_root_shizuku_not_installed))
            return
        }
        if (!ShizukuManager.isShizukuRunning()) {
            onComplete(false, context.getString(R.string.no_root_shizuku_not_running))
            return
        }

        val proceedInstall = {
            scope.launch(Dispatchers.IO) {
                val apkBytes = runCatching {
                    context.assets.open("passthrough-helper.apk").use { it.readBytes() }
                }.getOrNull()
                if (apkBytes == null || apkBytes.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        onComplete(false, context.getString(R.string.no_root_helper_install_failed, "Asset missing"))
                    }
                    return@launch
                }
                val installRes = ShizukuManager.installHelperApk(
                    context,
                    apkBytes,
                    PassThroughHelperClient.HELPER_PKG
                )
                if (installRes.isFailure) {
                    val msg = installRes.exceptionOrNull()?.message ?: "unknown"
                    withContext(Dispatchers.Main) {
                        onComplete(false, context.getString(R.string.no_root_helper_install_failed, msg))
                    }
                    return@launch
                }
                var status = PassThroughHelperClient.queryStatus(context)
                var attempts = 0
                while (!(status.installed && status.providerReachable && status.canWrite) && attempts < 10) {
                    delay(300)
                    status = PassThroughHelperClient.queryStatus(context)
                    attempts++
                }
                if (status.installed && status.providerReachable && status.canWrite) {
                    NoRootController.setOperationCategory(context, BackendCategory.NO_ROOT)
                    NoRootController.setExecutorMode(context, NoRootExecutor.AUTO)
                    withContext(Dispatchers.Main) {
                        onComplete(true, context.getString(R.string.no_root_helper_install_success))
                    }
                } else if (status.installed && (status.needsUnstop || !status.providerReachable)) {
                    withContext(Dispatchers.Main) {
                        onComplete(false, context.getString(R.string.no_root_helper_install_pending_review))
                    }
                } else {
                    val detail = status.error ?: "providerReachable=${status.providerReachable}, canWrite=${status.canWrite}"
                    withContext(Dispatchers.Main) {
                        onComplete(false, context.getString(R.string.no_root_helper_install_failed, detail))
                    }
                }
            }
        }

        if (ShizukuManager.hasShizukuPermission()) {
            proceedInstall()
        } else {
            ShizukuManager.requestPermission { granted ->
                if (granted) {
                    proceedInstall()
                } else {
                    scope.launch(Dispatchers.Main) {
                        onComplete(false, context.getString(R.string.no_root_shizuku_not_running))
                    }
                }
            }
        }
    }

    fun enableDirectShizuku(
        context: Context,
        onComplete: (Boolean, String?) -> Unit
    ) {
        if (!ShizukuManager.isShizukuInstalled(context)) {
            onComplete(false, context.getString(R.string.no_root_shizuku_not_installed))
            return
        }
        if (!ShizukuManager.isShizukuRunning()) {
            onComplete(false, context.getString(R.string.no_root_shizuku_not_running))
            return
        }
        if (ShizukuManager.hasShizukuPermission()) {
            NoRootController.setOperationCategory(context, BackendCategory.NO_ROOT)
            NoRootController.setExecutorMode(context, NoRootExecutor.SHIZUKU)
            onComplete(true, null)
        } else {
            ShizukuManager.requestPermission { granted ->
                if (granted) {
                    NoRootController.setOperationCategory(context, BackendCategory.NO_ROOT)
                    NoRootController.setExecutorMode(context, NoRootExecutor.SHIZUKU)
                    onComplete(true, null)
                } else {
                    onComplete(false, context.getString(R.string.no_root_shizuku_not_running))
                }
            }
        }
    }

    fun exportAndShowAdbDialog(context: Context, scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            val exportedPath = PassThroughHelperClient.exportToDownloads(context)
            withContext(Dispatchers.Main) {
                if (exportedPath == null) {
                    Toast.makeText(context, R.string.no_root_adb_export_failed, Toast.LENGTH_LONG).show()
                    return@withContext
                }
                Toast.makeText(
                    context,
                    context.getString(R.string.no_root_adb_exported_toast, exportedPath),
                    Toast.LENGTH_SHORT
                ).show()

                val pkg = PassThroughHelperClient.HELPER_PKG
                val adbCommands = buildString {
                    appendLine("adb install -r --bypass-low-target-sdk-block $exportedPath")
                    appendLine("adb shell appops set $pkg WRITE_SETTINGS allow")
                    append("adb shell cmd package unstop --user 0 $pkg")
                }

                AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle(R.string.no_root_adb_dialog_title)
                    .setMessage(adbCommands)
                    .setPositiveButton(R.string.no_root_adb_copy_cmd) { _, _ ->
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        cm?.setPrimaryClip(ClipData.newPlainText("BypassCharging ADB", adbCommands))
                        Toast.makeText(context, R.string.no_root_adb_copied, Toast.LENGTH_SHORT).show()
                    }
                    .setNeutralButton(R.string.no_root_btn_write_settings) { _, _ ->
                        openHelperWriteSettings(context)
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    fun openHelperWriteSettings(context: Context) {
        val pkg = PassThroughHelperClient.HELPER_PKG
        val intent = Intent(
            Settings.ACTION_MANAGE_WRITE_SETTINGS,
            Uri.parse("package:$pkg")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }
}
