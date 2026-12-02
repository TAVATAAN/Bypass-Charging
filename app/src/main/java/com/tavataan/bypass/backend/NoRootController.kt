package com.tavataan.bypass.backend

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.database.ContentObserver
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.quicksettings.TileService
import com.tavataan.bypass.BypassTileService
import com.tavataan.bypass.BypassWidgetProvider
import com.tavataan.bypass.RootHandler
import com.tavataan.bypass.ShizukuManager
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates No-Root Samsung Passthrough state, edge-case protections (20% floor,
 * Game Booster ContentObserver sync, USB-PD PPS validation, disconnect cleanup),
 * and category selection between Root and No-Root.
 */
object NoRootController {
    private const val PREFS_NAME = "AppConfig"
    private const val KEY_OPERATION_CATEGORY = "OPERATION_CATEGORY"
    private const val KEY_NO_ROOT_EXECUTOR = "NO_ROOT_EXECUTOR"
    private const val KEY_NO_ROOT_ACTIVE_SESSION = "NO_ROOT_ACTIVE_SESSION"
    private const val KEY_NO_ROOT_KEEP_ACTIVE_GB = "NO_ROOT_KEEP_ACTIVE_GB"
    private const val KEY_PASS_THROUGH = "pass_through"

    const val MIN_BATTERY_PERCENT = RootHandler.MIN_BYPASS_BATTERY_PERCENT

    data class NoRootBatterySnapshot(
        val batteryPercent: Int?,
        val isWired: Boolean,
        val isWireless: Boolean,
        val currentMa: Long?,
        val batteryStatus: Int,
        val healthPercent: Int?,
        val chargeCounterMah: Int?
    )

    data class NoRootToggleResult(
        val success: Boolean,
        val active: Boolean?,
        val blockedReason: RootHandler.ActivationBlockReason? = null,
        val batteryPercent: Int? = null,
        val errorMessage: String? = null
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateMutex = Mutex()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var backend: NoRootPassThroughBackend? = null

    @Volatile
    private var observerRegistered = false

    @Volatile
    private var operationCategory: BackendCategory = BackendCategory.ROOT

    @Volatile
    private var executorMode: NoRootExecutor = NoRootExecutor.AUTO

    @Volatile
    private var noRootActiveSession: Boolean = false

    @Volatile
    private var keepActiveAgainstGameBooster: Boolean = false

    @Volatile
    var ppsWarningActive: Boolean = false
        private set

    @Volatile
    var externalGameBoosterResetDetected: Boolean = false
        private set

    @Volatile
    var bypassStabilized: Boolean = false
        private set

    @Volatile
    private var lowCurrentStreak: Int = 0

    @Volatile
    private var ignoreObserverUntilMs: Long = 0L

    private var reapplyTimestamps = ArrayDeque<Long>()
    private var ppsCheckJob: Job? = null

    fun init(context: Context) {
        val appCtx = context.applicationContext
        if (appContext == null) {
            appContext = appCtx
        }
        ShizukuManager.init(appCtx)
        if (backend == null) {
            backend = NoRootPassThroughBackend(appCtx) { executorMode }
        }
        if (prefs == null) {
            val appPrefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            synchronized(this) {
                if (prefs == null) {
                    prefs = appPrefs
                    operationCategory = when (appPrefs.getString(KEY_OPERATION_CATEGORY, null)) {
                        BackendCategory.NO_ROOT.name -> BackendCategory.NO_ROOT
                        else -> BackendCategory.ROOT
                    }
                    executorMode = when (appPrefs.getString(KEY_NO_ROOT_EXECUTOR, null)) {
                        NoRootExecutor.HELPER_APK.name -> NoRootExecutor.HELPER_APK
                        NoRootExecutor.SHIZUKU.name -> NoRootExecutor.SHIZUKU
                        else -> NoRootExecutor.AUTO
                    }
                    noRootActiveSession = appPrefs.getBoolean(KEY_NO_ROOT_ACTIVE_SESSION, false)
                    keepActiveAgainstGameBooster = appPrefs.getBoolean(KEY_NO_ROOT_KEEP_ACTIVE_GB, false)
                }
            }
        }
        registerObserverIfNeeded(appCtx)
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        listeners.forEach { runCatching { it.invoke() } }
    }

    fun getOperationCategory(context: Context): BackendCategory {
        init(context)
        return operationCategory
    }

    fun setOperationCategory(context: Context, category: BackendCategory) {
        init(context)
        operationCategory = category
        prefs?.edit()?.putString(KEY_OPERATION_CATEGORY, category.name)?.apply()
        notifyListeners()
    }

    fun getExecutorMode(context: Context): NoRootExecutor {
        init(context)
        return executorMode
    }

    fun setExecutorMode(context: Context, mode: NoRootExecutor) {
        init(context)
        executorMode = mode
        prefs?.edit()?.putString(KEY_NO_ROOT_EXECUTOR, mode.name)?.apply()
        notifyListeners()
    }

    fun isKeepActiveAgainstGameBooster(context: Context): Boolean {
        init(context)
        return keepActiveAgainstGameBooster
    }

    fun setKeepActiveAgainstGameBooster(context: Context, enabled: Boolean) {
        init(context)
        keepActiveAgainstGameBooster = enabled
        prefs?.edit()?.putBoolean(KEY_NO_ROOT_KEEP_ACTIVE_GB, enabled)?.apply()
        notifyListeners()
    }

    fun dismissPpsWarning() {
        ppsWarningActive = false
        notifyListeners()
    }

    fun dismissExternalGameBoosterNotice() {
        externalGameBoosterResetDetected = false
        notifyListeners()
    }

    fun isNoRootSessionActive(context: Context): Boolean {
        init(context)
        return noRootActiveSession
    }

    fun shouldCleanupOnDisconnect(context: Context): Boolean {
        init(context)
        if (operationCategory != BackendCategory.NO_ROOT && !noRootActiveSession) return false
        return noRootActiveSession || readPassThroughUnprivileged(context) == true
    }

    fun readPassThroughUnprivileged(context: Context): Boolean? {
        return runCatching {
            when (Settings.System.getString(context.contentResolver, KEY_PASS_THROUGH)) {
                "1" -> true
                "0", null -> false
                else -> false
            }
        }.getOrNull()
    }

    fun hasAnyNoRootExecutorReady(context: Context): Boolean {
        init(context)
        val helper = PassThroughHelperClient.queryStatus(context)
        val helperReady = helper.installed && helper.providerReachable && helper.canWrite
        val shizukuReady = ShizukuManager.hasShizukuPermission()
        return helperReady || shizukuReady
    }

    suspend fun checkCompatibility(context: Context): BackendCompatibility {
        init(context)
        return backend?.checkCompatibility()
            ?: BackendCompatibility(false, "Backend not initialized")
    }

    fun readBatterySnapshot(context: Context): NoRootBatterySnapshot {
        val intent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val isWired = (plugged and (BatteryManager.BATTERY_PLUGGED_AC or BatteryManager.BATTERY_PLUGGED_USB)) != 0
        val isWireless = (plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS) != 0
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else null

        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
            ?: BatteryManager.BATTERY_STATUS_UNKNOWN

        val bm = context.getSystemService(BatteryManager::class.java)
        val rawCurrent = runCatching {
            bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        }.getOrNull()
        val currentMa = rawCurrent?.takeIf { it != Int.MIN_VALUE }?.let { raw ->
            // Samsung devices report current in uA when magnitude > 25000, otherwise mA
            if (kotlin.math.abs(raw) > 25_000) raw / 1000L else raw.toLong()
        }
        return NoRootBatterySnapshot(
            batteryPercent = pct,
            isWired = isWired,
            isWireless = isWireless,
            currentMa = currentMa,
            batteryStatus = status,
            healthPercent = null,
            chargeCounterMah = null
        )
    }

    fun updateStabilizationState(active: Boolean?, battery: NoRootBatterySnapshot): Boolean {
        if (active != true) {
            bypassStabilized = false
            lowCurrentStreak = 0
            return false
        }
        if (bypassStabilized) return true

        val notChargingStatus = battery.batteryStatus == BatteryManager.BATTERY_STATUS_NOT_CHARGING ||
            battery.batteryStatus == BatteryManager.BATTERY_STATUS_DISCHARGING
        if (notChargingStatus) {
            bypassStabilized = true
            return true
        }

        val ma = battery.currentMa
        if (ma != null && ma <= 250L) {
            lowCurrentStreak++
            if (lowCurrentStreak >= 2) {
                bypassStabilized = true
                return true
            }
        } else {
            lowCurrentStreak = 0
        }
        return false
    }

    fun evaluateActivationBlock(
        enable: Boolean,
        currentActive: Boolean?,
        battery: NoRootBatterySnapshot
    ): RootHandler.ActivationBlockReason? {
        if (!enable || currentActive == true) return null
        if (battery.isWireless) return RootHandler.ActivationBlockReason.WIRELESS_CHARGING
        if (!battery.isWired) return RootHandler.ActivationBlockReason.NO_CHARGER
        val pct = battery.batteryPercent
        if (pct != null && pct < MIN_BATTERY_PERCENT) {
            return RootHandler.ActivationBlockReason.LOW_BATTERY
        }
        return null
    }

    suspend fun setPassThrough(context: Context, enable: Boolean): NoRootToggleResult =
        stateMutex.withLock {
            init(context)
            val b = backend ?: return@withLock NoRootToggleResult(false, null, errorMessage = "Backend unavailable")
            val current = b.isBypassEnabled()
            val battery = readBatterySnapshot(context)

            if (enable) {
                val block = evaluateActivationBlock(enable = true, currentActive = current, battery = battery)
                if (block != null) {
                    return@withLock NoRootToggleResult(
                        success = false,
                        active = current,
                        blockedReason = block,
                        batteryPercent = battery.batteryPercent
                    )
                }
            }

            ignoreObserverUntilMs = System.currentTimeMillis() + 1500L
            val res = b.setBypassEnabled(enable)
            if (res.isSuccess) {
                val active = res.getOrNull() == true
                setNoRootSessionActive(active)
                bypassStabilized = false
                lowCurrentStreak = 0
                if (active) {
                    externalGameBoosterResetDetected = false
                    ppsWarningActive = false
                    schedulePpsVerification(context)
                } else {
                    ppsCheckJob?.cancel()
                    ppsWarningActive = false
                }
                refreshShortcuts(context, active)
                notifyListeners()
                NoRootToggleResult(success = (active == enable), active = active)
            } else {
                val err = res.exceptionOrNull()?.message ?: "Failed to set pass_through"
                val actual = b.isBypassEnabled()
                NoRootToggleResult(success = false, active = actual, errorMessage = err)
            }
        }

    suspend fun togglePassThrough(context: Context): NoRootToggleResult {
        init(context)
        val current = readPassThroughUnprivileged(context) ?: false
        return setPassThrough(context, !current)
    }

    suspend fun enforceBatteryFloorIfNeeded(context: Context) {
        init(context)
        if (!noRootActiveSession && operationCategory != BackendCategory.NO_ROOT) return
        val active = readPassThroughUnprivileged(context) ?: return
        if (!active) {
            if (noRootActiveSession) setNoRootSessionActive(false)
            return
        }
        val battery = readBatterySnapshot(context)
        val pct = battery.batteryPercent
        if (!battery.isWired || (pct != null && pct < MIN_BATTERY_PERCENT)) {
            setPassThrough(context, false)
        }
    }

    suspend fun cleanupOnDisconnect(context: Context): Boolean? {
        init(context)
        val res = setPassThrough(context, false)
        return res.active
    }

    private fun setNoRootSessionActive(active: Boolean) {
        noRootActiveSession = active
        prefs?.edit()?.putBoolean(KEY_NO_ROOT_ACTIVE_SESSION, active)?.apply()
    }

    private fun schedulePpsVerification(context: Context) {
        ppsCheckJob?.cancel()
        val appCtx = context.applicationContext
        ppsCheckJob = scope.launch {
            // Wait full ~90s Samsung PMIC PPS step-down window before checking for non-PPS charger
            delay(95_000)
            var highCurrentHits = 0
            var abnormalDrainHits = 0
            for (i in 0 until 3) {
                if (!isActive || !noRootActiveSession || readPassThroughUnprivileged(appCtx) != true) {
                    return@launch
                }
                val snap = readBatterySnapshot(appCtx)
                if (!snap.isWired) return@launch
                val ma = snap.currentMa
                if (ma != null) {
                    // Sustained high charging current (> 850 mA) or steep discharge (< -1400 mA)
                    // after 95s indicates non-PPS charger or insufficient power.
                    if (ma > 850L) highCurrentHits++
                    if (ma < -1400L) abnormalDrainHits++
                }
                if (i < 2) delay(2000)
            }
            if ((highCurrentHits >= 3 || abnormalDrainHits >= 3) && noRootActiveSession) {
                ppsWarningActive = true
                notifyListeners()
            }
        }
    }

    private fun registerObserverIfNeeded(appCtx: Context) {
        if (observerRegistered) return
        synchronized(this) {
            if (observerRegistered) return
            runCatching {
                val uri = Settings.System.getUriFor(KEY_PASS_THROUGH)
                appCtx.contentResolver.registerContentObserver(
                    uri,
                    false,
                    object : ContentObserver(Handler(Looper.getMainLooper())) {
                        override fun onChange(selfChange: Boolean) {
                            if (operationCategory != BackendCategory.NO_ROOT && !noRootActiveSession) return
                            if (System.currentTimeMillis() < ignoreObserverUntilMs) return
                            scope.launch {
                                handleExternalPassThroughChange(appCtx)
                            }
                        }
                    }
                )
                observerRegistered = true
            }
        }
    }

    private suspend fun handleExternalPassThroughChange(appCtx: Context) {
        val current = readPassThroughUnprivileged(appCtx) ?: return
        if (current) {
            externalGameBoosterResetDetected = false
            refreshShortcuts(appCtx, true)
            notifyListeners()
            return
        }

        // External overwrite to 0 (typically Game Booster closing a game)
        if (!noRootActiveSession) {
            refreshShortcuts(appCtx, false)
            notifyListeners()
            return
        }

        val battery = readBatterySnapshot(appCtx)
        val canReapply = keepActiveAgainstGameBooster &&
            battery.isWired &&
            (battery.batteryPercent == null || battery.batteryPercent >= MIN_BATTERY_PERCENT)

        if (canReapply) {
            val now = System.currentTimeMillis()
            while (reapplyTimestamps.isNotEmpty() && now - reapplyTimestamps.first() > 15_000L) {
                reapplyTimestamps.removeFirst()
            }
            if (reapplyTimestamps.size < 3) {
                reapplyTimestamps.addLast(now)
                val res = setPassThrough(appCtx, true)
                if (res.success && res.active == true) {
                    return
                }
            }
        }

        setNoRootSessionActive(false)
        ppsCheckJob?.cancel()
        ppsWarningActive = false
        if (battery.isWired) {
            externalGameBoosterResetDetected = true
        }
        refreshShortcuts(appCtx, false)
        notifyListeners()
    }

    private fun refreshShortcuts(context: Context, active: Boolean?) {
        runCatching { BypassWidgetProvider.renderAll(context, active) }
        runCatching {
            TileService.requestListeningState(
                context,
                ComponentName(context, BypassTileService::class.java)
            )
        }
    }
}
