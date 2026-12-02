package com.tavataan.bypass.backend

import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream

/**
 * IPC client and asset exporter for the targetSdk 22 :passthrough-helper APK.
 */
object PassThroughHelperClient {
    const val HELPER_PKG = "com.tavataan.bypass.helper"
    const val HELPER_AUTHORITY = "com.tavataan.bypass.helper.provider"
    private val HELPER_URI: Uri = Uri.parse("content://$HELPER_AUTHORITY")
    private const val ASSET_NAME = "passthrough-helper.apk"
    const val DOWNLOAD_FILE_NAME = "BypassCharging_Helper.apk"

    data class HelperStatus(
        val installed: Boolean,
        val providerReachable: Boolean,
        val canWrite: Boolean,
        val needsUnstop: Boolean = false,
        val error: String? = null
    )

    fun isInstalled(context: Context): Boolean {
        return try {
            context.packageManager.getPackageInfo(HELPER_PKG, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    fun queryStatus(context: Context): HelperStatus {
        if (!isInstalled(context)) {
            return HelperStatus(installed = false, providerReachable = false, canWrite = false)
        }
        return try {
            val bundle = context.contentResolver.call(HELPER_URI, "check_status", null, null)
            if (bundle == null) {
                HelperStatus(installed = true, providerReachable = false, canWrite = false, error = "Null bundle")
            } else {
                val ok = bundle.getBoolean("ok", false)
                val canWrite = bundle.getBoolean("can_write", false)
                val err = bundle.getString("error_message")
                HelperStatus(
                    installed = true,
                    providerReachable = ok,
                    canWrite = canWrite,
                    error = err
                )
            }
        } catch (e: IllegalArgumentException) {
            val isUnknownAuth = e.message?.contains("Unknown authority", ignoreCase = true) == true
            HelperStatus(
                installed = true,
                providerReachable = false,
                canWrite = false,
                needsUnstop = isUnknownAuth,
                error = e.message
            )
        } catch (t: Throwable) {
            HelperStatus(
                installed = true,
                providerReachable = false,
                canWrite = false,
                error = t.message ?: t.javaClass.simpleName
            )
        }
    }

    fun setPassThrough(context: Context, enabled: Boolean): Result<Boolean> {
        val target = if (enabled) "1" else "0"
        return try {
            val bundle = context.contentResolver.call(HELPER_URI, "set_pass_through", target, null)
                ?: return Result.failure(IllegalStateException("Helper returned null bundle"))
            val ok = bundle.getBoolean("ok", false)
            if (ok) {
                Result.success(bundle.getString("readback") == "1")
            } else {
                val errType = bundle.getString("error_type") ?: "HelperError"
                val errMsg = bundle.getString("error_message") ?: "Failed to update pass_through"
                Result.failure(IllegalStateException("$errType: $errMsg"))
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    fun extractAssetToCache(context: Context): File? {
        return runCatching {
            val outFile = File(context.cacheDir, ASSET_NAME)
            context.assets.open(ASSET_NAME).use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output)
                }
            }
            outFile
        }.getOrNull()
    }

    fun exportToDownloads(context: Context): String? {
        return runCatching {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, DOWNLOAD_FILE_NAME)
                put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                context.assets.open(ASSET_NAME).use { input ->
                    input.copyTo(out)
                }
            } ?: return null
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            "/sdcard/Download/$DOWNLOAD_FILE_NAME"
        }.getOrNull()
    }
}
