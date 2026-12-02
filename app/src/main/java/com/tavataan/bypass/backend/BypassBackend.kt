package com.tavataan.bypass.backend

enum class BackendCategory {
    ROOT,
    NO_ROOT
}

enum class NoRootExecutor {
    AUTO,
    HELPER_APK,
    SHIZUKU
}

data class BackendCompatibility(
    val supported: Boolean,
    val reason: String? = null
)

interface BypassBackend {
    val category: BackendCategory
    suspend fun checkCompatibility(): BackendCompatibility
    suspend fun isBypassEnabled(): Boolean?
    suspend fun setBypassEnabled(enabled: Boolean): Result<Boolean>
}
