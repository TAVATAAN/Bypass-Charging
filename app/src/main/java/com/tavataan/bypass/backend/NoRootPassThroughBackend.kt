package com.tavataan.bypass.backend

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.tavataan.bypass.ShizukuManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * No-Root Strategy backend for Samsung native Settings.System "pass_through".
 * Reads without privileges and mutates via :passthrough-helper (primary) with Shizuku fallback.
 */
class NoRootPassThroughBackend(
    private val context: Context,
    private val executorProvider: () -> NoRootExecutor = { NoRootExecutor.AUTO }
) : BypassBackend {

    override val category: BackendCategory = BackendCategory.NO_ROOT

    override suspend fun checkCompatibility(): BackendCompatibility = withContext(Dispatchers.IO) {
        val isSamsung = Build.MANUFACTURER.equals("samsung", ignoreCase = true) ||
            Build.BRAND.equals("samsung", ignoreCase = true)
        if (!isSamsung) {
            return@withContext BackendCompatibility(
                supported = false,
                reason = "Not a Samsung device"
            )
        }
        // On Samsung One UI, Settings.System "pass_through" is often unset (null) until first written
        // by Game Tools or Bypass Charging. Only reject if reading Settings.System throws or non-Samsung.
        val readable = runCatching {
            Settings.System.getString(context.contentResolver, KEY_PASS_THROUGH)
            true
        }.getOrDefault(false)
        if (!readable) {
            return@withContext BackendCompatibility(
                supported = false,
                reason = "Unable to read Settings.System"
            )
        }
        BackendCompatibility(supported = true)
    }

    override suspend fun isBypassEnabled(): Boolean? = withContext(Dispatchers.IO) {
        runCatching {
            when (Settings.System.getString(context.contentResolver, KEY_PASS_THROUGH)) {
                "1" -> true
                "0", null -> false
                else -> false
            }
        }.getOrNull()
    }

    override suspend fun setBypassEnabled(enabled: Boolean): Result<Boolean> = withContext(Dispatchers.IO) {
        val targetInt = if (enabled) 1 else 0
        val mode = executorProvider()

        val writeAttempt: Result<Boolean> = when (mode) {
            NoRootExecutor.HELPER_APK -> PassThroughHelperClient.setPassThrough(context, enabled)
            NoRootExecutor.SHIZUKU -> ShizukuManager.setPassThrough(context, targetInt)
            NoRootExecutor.AUTO -> {
                val helperResult = PassThroughHelperClient.setPassThrough(context, enabled)
                if (helperResult.isSuccess) {
                    helperResult
                } else if (ShizukuManager.hasShizukuPermission()) {
                    ShizukuManager.setPassThrough(context, targetInt)
                } else {
                    helperResult
                }
            }
        }

        if (writeAttempt.isFailure) {
            return@withContext writeAttempt
        }

        // Mandatory unprivileged readback after writing
        val readback = isBypassEnabled()
        if (readback == enabled) {
            Result.success(readback)
        } else {
            Result.failure(
                IllegalStateException("Readback verification failed: expected=$enabled, actual=$readback")
            )
        }
    }

    companion object {
        private const val KEY_PASS_THROUGH = "pass_through"
    }
}
