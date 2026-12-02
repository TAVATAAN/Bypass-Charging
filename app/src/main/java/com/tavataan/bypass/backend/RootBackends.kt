package com.tavataan.bypass.backend

import com.tavataan.bypass.RootHandler

class RootPassThroughBackend : BypassBackend {
    override val category: BackendCategory = BackendCategory.ROOT

    override suspend fun checkCompatibility(): BackendCompatibility {
        val caps = RootHandler.ensureCapabilitiesDetected()
        return BackendCompatibility(
            supported = caps.hasPassThrough,
            reason = if (caps.hasPassThrough) null else "pass_through sysfs node not found"
        )
    }

    override suspend fun isBypassEnabled(): Boolean? {
        return RootHandler.getDualSnapshot().passThroughActive
    }

    override suspend fun setBypassEnabled(enabled: Boolean): Result<Boolean> {
        val res = RootHandler.setBypass(enabled, RootHandler.BypassMode.PASS_THROUGH)
        return if (res.success && res.active == enabled) {
            Result.success(enabled)
        } else {
            Result.failure(IllegalStateException(res.blockedReason?.name ?: "Root pass_through failed"))
        }
    }
}

class RootSysfsBackend : BypassBackend {
    override val category: BackendCategory = BackendCategory.ROOT

    override suspend fun checkCompatibility(): BackendCompatibility {
        val caps = RootHandler.ensureCapabilitiesDetected()
        return BackendCompatibility(
            supported = caps.hasTestMode,
            reason = if (caps.hasTestMode) null else "test_mode sysfs node not found"
        )
    }

    override suspend fun isBypassEnabled(): Boolean? {
        return RootHandler.getDualSnapshot().testModeActive
    }

    override suspend fun setBypassEnabled(enabled: Boolean): Result<Boolean> {
        val res = RootHandler.setBypass(enabled, RootHandler.BypassMode.LEGACY_TEST_MODE)
        return if (res.success && res.active == enabled) {
            Result.success(enabled)
        } else {
            Result.failure(IllegalStateException(res.blockedReason?.name ?: "Root test_mode failed"))
        }
    }
}
