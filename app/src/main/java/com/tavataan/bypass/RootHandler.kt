package com.tavataan.bypass

import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.quicksettings.TileService
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

object RootHandler {
    const val MIN_BYPASS_BATTERY_PERCENT = 20

    private const val BATTERY = "/sys/class/power_supply/battery"
    private const val CURRENT_NOW_PATH = "$BATTERY/batt_current_ua_now"
    private const val TEST_MODE_PATH = "$BATTERY/test_mode"
    private const val PASS_THROUGH_NODE_PATH = "$BATTERY/pass_through"
    private const val DIRECT_CHARGING_CHG_STATUS_PATH = "$BATTERY/direct_charging_chg_status"
    private const val CHARGING_TYPE_PATH = "$BATTERY/charging_type"
    private const val CHG_TYPE_PATH = "$BATTERY/chg_type"
    private const val CAPACITY_PATH = "$BATTERY/capacity"
    private const val PASS_THROUGH_KEY = "pass_through"
    private const val GAME_TOOLS_PKG = "com.samsung.android.game.gametools"

    private val shellMutex = Mutex()
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var appContentResolver: ContentResolver? = null
    @Volatile
    private var passThroughObserverRegistered: Boolean = false
    @Volatile
    private var suProcess: Process? = null
    private var suWriter: BufferedWriter? = null
    private var suReader: BufferedReader? = null

    private const val PREFS_NAME = "AppConfig"
    private const val KEY_CAP_PROBED = "CAP_PROBED"
    private const val KEY_CAP_PROBE_VERSION = "CAP_PROBE_VERSION"
    private const val CURRENT_CAP_PROBE_VERSION = 2
    private const val KEY_CAP_PASS_THROUGH = "CAP_PASS_THROUGH"
    private const val KEY_CAP_TEST_MODE = "CAP_TEST_MODE"
    private const val KEY_SHORTCUT_MODE = "SHORTCUT_MODE"
    private const val KEY_GAMETOOLS_DISABLED_BY_APP = "GAMETOOLS_DISABLED_BY_APP"
    private const val KEY_TEST_MODE_ENABLED_BY_APP = "TEST_MODE_ENABLED_BY_APP"
    private const val KEY_PASS_THROUGH_ACTIVE_SESSION = "PASS_THROUGH_ACTIVE_SESSION"
    private const val KEY_EXTERNAL_CONFLICT_DETECTED = "EXTERNAL_CONFLICT_DETECTED"
    private const val KEY_EXTERNAL_CONFLICT_PKG = "EXTERNAL_CONFLICT_PKG"
    private const val KEY_SETUP_COMPLETED = "SETUP_COMPLETED"

    private val stateMutex = Mutex()

    enum class BypassMode {
        AUTO,
        PASS_THROUGH,
        LEGACY_TEST_MODE
    }

    enum class ActivationBlockReason {
        NO_CHARGER,
        WIRELESS_CHARGING,
        PPS_REQUIRED,
        LOW_BATTERY
    }

    enum class PassThroughHardwareState {
        BYPASS_ACTIVE,
        ADJUSTING_PPS
    }

    data class PowerStatus(
        val batteryPercent: Int?,
        val isWired: Boolean,
        val isWireless: Boolean,
        val isPpsCharger: Boolean,
        val chargingType: String?,
        val kernelPassThroughActive: Boolean?,
        val passThroughHardwareState: PassThroughHardwareState? = null
    )

    data class ChangeResult(
        val success: Boolean,
        val active: Boolean?,
        val blockedReason: ActivationBlockReason? = null,
        val batteryPercent: Int? = null
    )

    data class Capabilities(val hasPassThrough: Boolean, val hasTestMode: Boolean)

    data class ExternalConflict(val packageName: String?, val appLabel: String?)

    data class DualSnapshot(
        val currentMa: Long?,
        val passThroughActive: Boolean?,
        val testModeActive: Boolean?,
        val powerStatus: PowerStatus = PowerStatus(
            batteryPercent = null,
            isWired = false,
            isWireless = false,
            isPpsCharger = false,
            chargingType = null,
            kernelPassThroughActive = null,
            passThroughHardwareState = null
        )
    )

    @Volatile
    var mode: BypassMode = BypassMode.AUTO

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var cachedCapabilities: Capabilities? = null

    @Volatile
    private var shortcutMode: BypassMode = BypassMode.PASS_THROUGH

    @Volatile
    private var gametoolsDisabledByApp: Boolean = false

    @Volatile
    private var testModeEnabledByApp: Boolean = false

    @Volatile
    private var passThroughActiveSession: Boolean = false

    @Volatile
    private var externalConflictDetected: Boolean = false

    @Volatile
    private var externalConflictPackage: String? = null

    fun init(context: Context) {
        val applicationContext = context.applicationContext
        if (appContext == null) {
            appContext = applicationContext
        }
        if (appContentResolver == null) {
            appContentResolver = applicationContext.contentResolver
        }
        registerPassThroughObserverIfNeeded(applicationContext)
        if (prefs != null) return
        val appPrefs = applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        synchronized(this) {
            if (prefs != null) return
            prefs = appPrefs
            val probedVersion = appPrefs.getInt(KEY_CAP_PROBE_VERSION, 0)
            if (appPrefs.getBoolean(KEY_CAP_PROBED, false) && probedVersion == CURRENT_CAP_PROBE_VERSION) {
                cachedCapabilities = Capabilities(
                    hasPassThrough = appPrefs.getBoolean(KEY_CAP_PASS_THROUGH, false),
                    hasTestMode = appPrefs.getBoolean(KEY_CAP_TEST_MODE, false)
                )
            }
            shortcutMode = when (appPrefs.getString(KEY_SHORTCUT_MODE, null)) {
                BypassMode.LEGACY_TEST_MODE.name -> BypassMode.LEGACY_TEST_MODE
                else -> BypassMode.PASS_THROUGH
            }
            gametoolsDisabledByApp = appPrefs.getBoolean(KEY_GAMETOOLS_DISABLED_BY_APP, false)
            testModeEnabledByApp = appPrefs.getBoolean(KEY_TEST_MODE_ENABLED_BY_APP, false)
            passThroughActiveSession = appPrefs.getBoolean(KEY_PASS_THROUGH_ACTIVE_SESSION, false)
            externalConflictDetected = appPrefs.getBoolean(KEY_EXTERNAL_CONFLICT_DETECTED, false)
            externalConflictPackage = appPrefs.getString(KEY_EXTERNAL_CONFLICT_PKG, null)

            if (!gametoolsDisabledByApp && readPassThroughNative() == true && isGameToolsDisabledInSystem()) {
                gametoolsDisabledByApp = true
                passThroughActiveSession = true
                appPrefs.edit()
                    .putBoolean(KEY_GAMETOOLS_DISABLED_BY_APP, true)
                    .putBoolean(KEY_PASS_THROUGH_ACTIVE_SESSION, true)
                    .apply()
            }
        }
    }

    private fun registerPassThroughObserverIfNeeded(applicationContext: Context) {
        if (passThroughObserverRegistered) return
        val resolver = applicationContext.contentResolver ?: return
        synchronized(this) {
            if (passThroughObserverRegistered) return
            runCatching {
                val uri = Settings.System.getUriFor(PASS_THROUGH_KEY)
                resolver.registerContentObserver(
                    uri,
                    false,
                    object : ContentObserver(Handler(Looper.getMainLooper())) {
                        override fun onChange(selfChange: Boolean) {
                            if (!gametoolsDisabledByApp && !passThroughActiveSession) return
                            if (readPassThroughNative() == true) return
                            backgroundScope.launch {
                                syncAndSanitizeState()
                                val active = getBypassState()
                                runCatching {
                                    BypassWidgetProvider.renderAll(applicationContext, active)
                                }
                                runCatching {
                                    TileService.requestListeningState(
                                        applicationContext,
                                        ComponentName(applicationContext, BypassTileService::class.java)
                                    )
                                }
                            }
                        }
                    }
                )
                passThroughObserverRegistered = true
            }
        }
    }

    private fun isGameToolsActive(): Boolean {
        val pm = appContext?.packageManager ?: return false
        return try {
            val appInfo = pm.getApplicationInfo(GAME_TOOLS_PKG, 0)
            val isInstalled = (appInfo.flags and ApplicationInfo.FLAG_INSTALLED) != 0
            val isSuspended = (appInfo.flags and ApplicationInfo.FLAG_SUSPENDED) != 0
            isInstalled && appInfo.enabled && !isSuspended
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    private fun isGameToolsDisabledInSystem(): Boolean {
        val pm = appContext?.packageManager ?: return false
        return try {
            val appInfo = pm.getApplicationInfo(GAME_TOOLS_PKG, 0)
            val isInstalled = (appInfo.flags and ApplicationInfo.FLAG_INSTALLED) != 0
            isInstalled && !appInfo.enabled
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    fun hasActivePassThroughSession(): Boolean = passThroughActiveSession

    fun getExternalPassThroughConflict(context: Context): ExternalConflict? {
        if (!externalConflictDetected) return null
        val pkg = externalConflictPackage
        val label = pkg?.let { packageName ->
            runCatching {
                val pm = context.packageManager
                val appInfo = pm.getApplicationInfo(packageName, 0)
                pm.getApplicationLabel(appInfo).toString()
            }.getOrNull()?.takeIf { it.isNotBlank() }
        }
        return ExternalConflict(packageName = pkg, appLabel = label)
    }

    fun dismissExternalConflict() {
        externalConflictDetected = false
        externalConflictPackage = null
        prefs?.edit()
            ?.putBoolean(KEY_EXTERNAL_CONFLICT_DETECTED, false)
            ?.remove(KEY_EXTERNAL_CONFLICT_PKG)
            ?.apply()
    }

    fun getCachedCapabilities(): Capabilities? = cachedCapabilities

    fun getShortcutMode(): BypassMode = shortcutMode

    fun setShortcutMode(targetMode: BypassMode) {
        val normalized = if (targetMode == BypassMode.LEGACY_TEST_MODE) {
            BypassMode.LEGACY_TEST_MODE
        } else {
            BypassMode.PASS_THROUGH
        }
        shortcutMode = normalized
        prefs?.edit()?.putString(KEY_SHORTCUT_MODE, normalized.name)?.apply()
    }

    fun resolveShortcutActive(snapshot: DualSnapshot): Boolean? {
        val caps = cachedCapabilities
        return when (mode) {
            BypassMode.PASS_THROUGH -> snapshot.passThroughActive
            BypassMode.LEGACY_TEST_MODE -> snapshot.testModeActive
            BypassMode.AUTO -> when {
                caps != null && caps.hasPassThrough && caps.hasTestMode -> {
                    if (shortcutMode == BypassMode.LEGACY_TEST_MODE) snapshot.testModeActive
                    else snapshot.passThroughActive
                }
                caps?.hasPassThrough == true -> snapshot.passThroughActive
                else -> snapshot.testModeActive
            }
        }
    }

    fun evaluateActivationBlock(
        targetMode: BypassMode,
        currentActive: Boolean?,
        enable: Boolean,
        power: PowerStatus
    ): ActivationBlockReason? {
        if (!enable || currentActive == true) return null
        if (power.isWireless) return ActivationBlockReason.WIRELESS_CHARGING
        if (!power.isWired) return ActivationBlockReason.NO_CHARGER
        if (targetMode == BypassMode.PASS_THROUGH && !power.isPpsCharger) {
            return ActivationBlockReason.PPS_REQUIRED
        }
        val pct = power.batteryPercent
        if (pct != null && pct < MIN_BYPASS_BATTERY_PERCENT) {
            return ActivationBlockReason.LOW_BATTERY
        }
        return null
    }

    fun formatActivationBlockMessage(
        context: Context,
        targetMode: BypassMode?,
        reason: ActivationBlockReason,
        batteryPercent: Int?,
        includeShortcutFallbackHint: Boolean = false
    ): String {
        val caps = cachedCapabilities
        return when (reason) {
            ActivationBlockReason.NO_CHARGER -> if (targetMode == BypassMode.PASS_THROUGH) {
                context.getString(R.string.toast_blocked_no_charger_pt)
            } else {
                context.getString(R.string.toast_blocked_no_charger_tm)
            }
            ActivationBlockReason.WIRELESS_CHARGING -> context.getString(R.string.toast_blocked_wireless)
            ActivationBlockReason.PPS_REQUIRED -> if (includeShortcutFallbackHint && caps?.hasTestMode == true) {
                context.getString(R.string.toast_blocked_pps_fallback_hint)
            } else {
                context.getString(R.string.toast_blocked_pps_required)
            }
            ActivationBlockReason.LOW_BATTERY -> context.getString(
                R.string.toast_blocked_low_battery,
                batteryPercent ?: 0,
                MIN_BYPASS_BATTERY_PERCENT
            )
        }
    }

    suspend fun detectCapabilities(forceRefresh: Boolean = false): Capabilities = stateMutex.withLock {
        detectCapabilitiesLocked(forceRefresh)
    }

    suspend fun ensureCapabilitiesDetected(): Capabilities = stateMutex.withLock {
        detectCapabilitiesLocked(forceRefresh = false)
    }

    suspend fun isRootGranted(): Boolean = runCommand("id -u", 15000)?.trim() == "0"

    suspend fun expandSettings(): Boolean = runCommand("cmd statusbar expand-settings") != null

    suspend fun getDualSnapshot(): DualSnapshot = stateMutex.withLock {
        val caps = detectCapabilitiesLocked(forceRefresh = false)
        val queryPassThrough = caps.hasPassThrough
        val queryTestMode = caps.hasTestMode || !caps.hasPassThrough
        val cmd = buildString {
            append("current=\$(cat $CURRENT_NOW_PATH 2>/dev/null); ")
            append("ct=\$(cat $CHARGING_TYPE_PATH 2>/dev/null); ")
            append("if [ -z \"\$ct\" ] || [ \"\$ct\" = \"NONE\" ]; then ")
            append("ct2=\$(cat $CHG_TYPE_PATH 2>/dev/null); [ -n \"\$ct2\" ] && ct=\"\$ct2\"; ")
            append("fi; ")
            append("cap=\$(cat $CAPACITY_PATH 2>/dev/null); ")
            if (queryPassThrough) {
                append("pt_hw=\$(cat $PASS_THROUGH_NODE_PATH 2>/dev/null); ")
                append("dc_stat=\$(cat $DIRECT_CHARGING_CHG_STATUS_PATH 2>/dev/null); ")
            } else {
                append("pt_hw=''; dc_stat=''; ")
            }
            if (queryTestMode) {
                append("tm=\$(cat $TEST_MODE_PATH 2>/dev/null); ")
            } else {
                append("tm=''; ")
            }
            append("printf '%s\\n%s\\n%s\\n%s\\n%s\\n%s\\n' \"\$current\" \"\$ct\" \"\$cap\" \"\$pt_hw\" \"\$tm\" \"\$dc_stat\"")
        }
        val lines = runCommand(cmd, 1500)?.split('\n')
        val currentMa = lines?.getOrNull(0)?.trim()?.toLongOrNull()?.div(1000)
        val rawChargingType = lines?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
        val sysfsCapacity = lines?.getOrNull(2)?.trim()?.toIntOrNull()?.takeIf { it in 0..100 }
        val kernelPtActive = if (queryPassThrough) parseKernelPassThroughState(lines?.getOrNull(3)) else null
        val ptActive = if (queryPassThrough) readPassThroughNative() else null
        val tmActive = if (queryTestMode) parseState(lines?.getOrNull(4)) else null
        val dcChgStatus = lines?.getOrNull(5)?.trim()?.takeIf { it.isNotEmpty() }
        val ptHwState = if (queryPassThrough) {
            resolvePassThroughHardwareState(ptActive, kernelPtActive, dcChgStatus)
        } else {
            null
        }
        val powerStatus = buildPowerStatus(
            readNativeBatteryInfo(),
            sysfsCapacity,
            rawChargingType,
            kernelPtActive,
            ptHwState
        )
        DualSnapshot(currentMa, ptActive, tmActive, powerStatus)
    }

    suspend fun getBypassState(): Boolean? = stateMutex.withLock {
        readStateForModeLocked(resolveModeLocked())
    }

    suspend fun setBypass(enable: Boolean): ChangeResult = stateMutex.withLock {
        changeBypassLocked(enable, resolveModeLocked())
    }

    suspend fun setBypass(enable: Boolean, targetMode: BypassMode): ChangeResult = stateMutex.withLock {
        val resolved = if (targetMode == BypassMode.AUTO) resolveModeLocked() else targetMode
        changeBypassLocked(enable, resolved)
    }

    suspend fun toggleBypass(): ChangeResult = stateMutex.withLock {
        val resolved = resolveModeLocked()
        val previous = readStateForModeLocked(resolved) ?: return@withLock ChangeResult(false, null)
        changeBypassLocked(!previous, resolved, knownCurrentActive = previous)
    }

    suspend fun syncAndSanitizeState(): Boolean = stateMutex.withLock {
        if (!gametoolsDisabledByApp && !passThroughActiveSession) return@withLock true
        if (readPassThroughNative() == true) return@withLock true

        val wasSessionActive = passThroughActiveSession
        val isWired = if (wasSessionActive) readNativeBatteryInfo().isWired else false
        val shouldRestoreGt = gametoolsDisabledByApp
        var gtSanitized = !shouldRestoreGt
        var isActiveInSystem = false

        if (shouldRestoreGt || appContentResolver == null) {
            val cmd = buildString {
                append(
                    if (appContentResolver != null) {
                        "state=0; rc=0; "
                    } else {
                        "state=\$(settings get system $PASS_THROUGH_KEY 2>/dev/null); rc=\$?; "
                    }
                )
                append("if [ \"\$rc\" -ne 0 ]; then printf 'ERR\\n'; ")
                append("elif [ \"\$state\" = \"1\" ]; then printf 'ACTIVE\\n'; ")
                append("else ")
                if (shouldRestoreGt) {
                    append("cmd package enable --user 0 $GAME_TOOLS_PKG >/dev/null 2>&1; ")
                }
                append("printf 'SANITIZED\\n'; ")
                append("fi")
            }
            val output = runCommand(cmd, 4500) ?: return@withLock false
            when (output.lineSequence().firstOrNull()?.trim()) {
                "ACTIVE" -> isActiveInSystem = true
                "SANITIZED" -> {
                    val stillDisabled = shouldRestoreGt && isGameToolsDisabledInSystem()
                    if (shouldRestoreGt && !stillDisabled) {
                        setGametoolsDisabledByApp(false)
                    }
                    gtSanitized = !shouldRestoreGt || !stillDisabled
                }
                else -> return@withLock false
            }
        }

        if (isActiveInSystem) return@withLock true

        if (wasSessionActive) {
            setPassThroughActiveSession(false)
            if (isWired) {
                val culpritPkg = detectExternalPassThroughCulpritLocked()
                recordExternalConflict(culpritPkg)
            }
        }
        gtSanitized
    }

    fun shouldCleanupOnDisconnect(context: Context): Boolean {
        init(context)
        if (gametoolsDisabledByApp || testModeEnabledByApp || passThroughActiveSession) return true
        return readPassThroughNative() == true
    }

    fun shouldCleanupOnBoot(context: Context): Boolean {
        init(context)
        if (gametoolsDisabledByApp || testModeEnabledByApp || passThroughActiveSession) return true
        if (readPassThroughNative() == true) return true
        return prefs?.getBoolean(KEY_SETUP_COMPLETED, false) == true
    }

    suspend fun cleanupAllBypass(): Boolean? = stateMutex.withLock {
        val caps = detectCapabilitiesLocked(forceRefresh = false)
        val shouldRestoreGt = gametoolsDisabledByApp
        val cleanPassThrough = caps.hasPassThrough || shouldRestoreGt || passThroughActiveSession
        val cleanTestMode = caps.hasTestMode
        val resolvedShortcut = resolveModeLocked()
        if (cleanPassThrough) {
            setPassThroughActiveSession(false)
        }
        val cmd = buildString {
            if (cleanPassThrough) {
                append("settings put system $PASS_THROUGH_KEY 0; ")
                if (shouldRestoreGt) {
                    append("cmd package enable --user 0 $GAME_TOOLS_PKG >/dev/null 2>&1; ")
                }
            }
            if (cleanTestMode) {
                append("if [ -e $TEST_MODE_PATH ]; then printf '0\\n' > $TEST_MODE_PATH 2>/dev/null; fi; ")
            }
            if (cleanPassThrough) {
                append("pt=\$(settings get system $PASS_THROUGH_KEY 2>/dev/null); pt_rc=\$?; ")
            } else {
                append("pt=''; pt_rc=1; ")
            }
            if (cleanTestMode || !cleanPassThrough) {
                append("tm=\$(cat $TEST_MODE_PATH 2>/dev/null); ")
            } else {
                append("tm=''; ")
            }
            append("printf '%s\\n%s\\n%s\\n' \"\$pt\" \"\$pt_rc\" \"\$tm\"")
        }
        val lines = runCommand(cmd, 5000)?.split('\n') ?: return@withLock null
        val ptState = if (cleanPassThrough) {
            parsePassThroughLines(lines.getOrNull(0), lines.getOrNull(1))
        } else {
            null
        }
        val tmState = if (cleanTestMode || !cleanPassThrough) {
            parseState(lines.getOrNull(2))
        } else {
            null
        }
        if (shouldRestoreGt && !isGameToolsDisabledInSystem()) {
            setGametoolsDisabledByApp(false)
        }
        if (tmState == false || tmState == null) {
            setTestModeEnabledByApp(false)
        }
        when (resolvedShortcut) {
            BypassMode.PASS_THROUGH -> ptState
            else -> tmState
        }
    }

    suspend fun getBatteryHealthData(): Pair<Int, Int>? {
        val output = runCommand(
            "for node in fg_fullcapnom charge_full charge_full_design; do " +
                "value=\$(cat $BATTERY/\$node 2>/dev/null); printf '%s\\n' \"\$value\"; done"
        ) ?: return null
        val lines = output.split('\n')
        fun positive(index: Int): Double? = lines.getOrNull(index)?.trim()?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it > 0 }
        val current = positive(0) ?: positive(1) ?: return null
        val design = positive(2) ?: return null
        val currentMah = if (current > 100000) current / 1000 else current
        val designMah = if (design > 100000) design / 1000 else design
        return Pair((100 * currentMah / designMah).toInt(), currentMah.toInt())
    }

    private suspend fun detectCapabilitiesLocked(forceRefresh: Boolean): Capabilities {
        if (!forceRefresh) {
            cachedCapabilities?.let { return it }
        }
        val cmd = "has_pt=0; " +
            "if [ -e $PASS_THROUGH_NODE_PATH ]; then has_pt=1; fi; " +
            "has_tm=0; " +
            "if [ -e $TEST_MODE_PATH ]; then has_tm=1; fi; " +
            "printf '%s\\n%s\\n' \"\$has_pt\" \"\$has_tm\""
        val output = runCommand(cmd, 2500)
        val lines = output?.split('\n')
        if (lines == null || lines.size < 2) {
            return cachedCapabilities ?: Capabilities(hasPassThrough = false, hasTestMode = false)
        }
        val hasPassThrough = lines[0].trim() == "1"
        val hasTestMode = lines[1].trim() == "1"

        val caps = Capabilities(
            hasPassThrough = hasPassThrough,
            hasTestMode = hasTestMode
        )
        cachedCapabilities = caps
        prefs?.edit()
            ?.putBoolean(KEY_CAP_PROBED, true)
            ?.putInt(KEY_CAP_PROBE_VERSION, CURRENT_CAP_PROBE_VERSION)
            ?.putBoolean(KEY_CAP_PASS_THROUGH, caps.hasPassThrough)
            ?.putBoolean(KEY_CAP_TEST_MODE, caps.hasTestMode)
            ?.apply()
        return caps
    }

    fun resolveShortcutMode(): BypassMode {
        val caps = cachedCapabilities
        return when (mode) {
            BypassMode.PASS_THROUGH -> BypassMode.PASS_THROUGH
            BypassMode.LEGACY_TEST_MODE -> BypassMode.LEGACY_TEST_MODE
            BypassMode.AUTO -> when {
                caps != null && caps.hasPassThrough && caps.hasTestMode -> shortcutMode
                caps?.hasPassThrough == true -> BypassMode.PASS_THROUGH
                else -> BypassMode.LEGACY_TEST_MODE
            }
        }
    }

    private suspend fun resolveModeLocked(): BypassMode {
        if (mode == BypassMode.AUTO) {
            detectCapabilitiesLocked(forceRefresh = false)
        }
        return resolveShortcutMode()
    }

    private suspend fun readStateForModeLocked(targetMode: BypassMode): Boolean? {
        return when (targetMode) {
            BypassMode.PASS_THROUGH -> readPassThroughNative() ?: run {
                val cmd = "state=\$(settings get system $PASS_THROUGH_KEY 2>/dev/null); rc=\$?; " +
                    "printf '%s\\n%s\\n' \"\$state\" \"\$rc\""
                val lines = runCommand(cmd, 2500)?.split('\n')
                parsePassThroughLines(lines?.getOrNull(0), lines?.getOrNull(1))
            }
            else -> parseState(runCommand("cat $TEST_MODE_PATH 2>/dev/null"))
        }
    }

    private suspend fun changeBypassLocked(
        enable: Boolean,
        targetMode: BypassMode,
        knownCurrentActive: Boolean? = null
    ): ChangeResult {
        val caps = detectCapabilitiesLocked(forceRefresh = false)
        if (enable) {
            val currentActive = knownCurrentActive ?: readStateForModeLocked(targetMode)
            val power = readPowerStatusLocked(includeChargingType = (targetMode == BypassMode.PASS_THROUGH))
            val blockReason = evaluateActivationBlock(targetMode, currentActive, enable = true, power)
            if (blockReason != null) {
                return ChangeResult(
                    success = false,
                    active = currentActive,
                    blockedReason = blockReason,
                    batteryPercent = power.batteryPercent
                )
            }
        }
        return when (targetMode) {
            BypassMode.PASS_THROUGH -> changePassThroughLocked(enable, caps)
            else -> changeLegacyTestModeLocked(enable, caps)
        }
    }

    private suspend fun changePassThroughLocked(enable: Boolean, caps: Capabilities): ChangeResult {
        return if (enable) {
            val shouldDisableGt = !gametoolsDisabledByApp && isGameToolsActive()
            if (shouldDisableGt) {
                setGametoolsDisabledByApp(true)
            }
            val cmd = buildString {
                if (caps.hasTestMode) {
                    append("if [ -e $TEST_MODE_PATH ]; then printf '0\\n' > $TEST_MODE_PATH 2>/dev/null; fi; ")
                }
                if (shouldDisableGt) {
                    append("cmd package disable-user --user 0 $GAME_TOOLS_PKG >/dev/null 2>&1; ")
                }
                append("settings put system $PASS_THROUGH_KEY 1; ")
                append("state=\$(settings get system $PASS_THROUGH_KEY 2>/dev/null); rc=\$?; ")
                if (shouldDisableGt || gametoolsDisabledByApp) {
                    append(
                        "if [ \"\$rc\" -eq 0 ] && [ \"\$state\" != \"1\" ]; then " +
                            "cmd package enable --user 0 $GAME_TOOLS_PKG >/dev/null 2>&1; " +
                            "fi; "
                    )
                }
                append("printf '%s\\n%s\\n' \"\$state\" \"\$rc\"")
            }
            val lines = runCommand(cmd, 5000)?.split('\n')
            val active = parsePassThroughLines(lines?.getOrNull(0), lines?.getOrNull(1))
            if (caps.hasTestMode) {
                setTestModeEnabledByApp(false)
            }
            if (active == true) {
                setPassThroughActiveSession(true)
                dismissExternalConflict()
                if (shouldDisableGt && !isGameToolsDisabledInSystem()) {
                    setGametoolsDisabledByApp(false)
                }
            } else {
                if (gametoolsDisabledByApp && !isGameToolsDisabledInSystem()) {
                    setGametoolsDisabledByApp(false)
                }
                if (active == false) {
                    setPassThroughActiveSession(false)
                    if (readNativeBatteryInfo().isWired) {
                        detectExternalPassThroughCulpritLocked()?.let { recordExternalConflict(it) }
                    }
                }
            }
            ChangeResult(active == true, active)
        } else {
            setPassThroughActiveSession(false)
            val shouldRestoreGt = gametoolsDisabledByApp
            val cmd = buildString {
                append("settings put system $PASS_THROUGH_KEY 0; ")
                if (shouldRestoreGt) {
                    append("cmd package enable --user 0 $GAME_TOOLS_PKG >/dev/null 2>&1; ")
                }
                append("state=\$(settings get system $PASS_THROUGH_KEY 2>/dev/null); rc=\$?; ")
                append("printf '%s\\n%s\\n' \"\$state\" \"\$rc\"")
            }
            val lines = runCommand(cmd, 5000)?.split('\n')
            val active = parsePassThroughLines(lines?.getOrNull(0), lines?.getOrNull(1))
            if (shouldRestoreGt && lines != null && !isGameToolsDisabledInSystem()) {
                setGametoolsDisabledByApp(false)
            }
            ChangeResult(active == false, active)
        }
    }

    private suspend fun changeLegacyTestModeLocked(enable: Boolean, caps: Capabilities): ChangeResult {
        val value = if (enable) "1" else "0"
        val needPassThroughReset = enable && (caps.hasPassThrough || gametoolsDisabledByApp || passThroughActiveSession)
        if (!needPassThroughReset) {
            val active = parseState(
                runCommand("printf '%s\\n' $value > $TEST_MODE_PATH && cat $TEST_MODE_PATH", 3000)
            )
            if (active != null) {
                setTestModeEnabledByApp(active)
            }
            return ChangeResult(active == enable, active)
        }

        setPassThroughActiveSession(false)
        val shouldRestoreGt = gametoolsDisabledByApp
        val cmd = buildString {
            append("settings put system $PASS_THROUGH_KEY 0; ")
            if (shouldRestoreGt) {
                append("cmd package enable --user 0 $GAME_TOOLS_PKG >/dev/null 2>&1; ")
            }
            append("tm_state=\$(printf '%s\\n' $value > $TEST_MODE_PATH && cat $TEST_MODE_PATH); ")
            append("printf '%s\\n' \"\$tm_state\"")
        }
        val output = runCommand(cmd, 5000)
        val active = parseState(output?.lineSequence()?.firstOrNull())
        if (shouldRestoreGt && output != null && !isGameToolsDisabledInSystem()) {
            setGametoolsDisabledByApp(false)
        }
        if (active != null) {
            setTestModeEnabledByApp(active)
        }
        return ChangeResult(active == enable, active)
    }

    private fun setGametoolsDisabledByApp(disabled: Boolean) {
        gametoolsDisabledByApp = disabled
        prefs?.edit()?.putBoolean(KEY_GAMETOOLS_DISABLED_BY_APP, disabled)?.apply()
    }

    private fun setTestModeEnabledByApp(enabled: Boolean) {
        testModeEnabledByApp = enabled
        prefs?.edit()?.putBoolean(KEY_TEST_MODE_ENABLED_BY_APP, enabled)?.apply()
    }

    private fun setPassThroughActiveSession(active: Boolean) {
        passThroughActiveSession = active
        prefs?.edit()?.putBoolean(KEY_PASS_THROUGH_ACTIVE_SESSION, active)?.apply()
    }

    private fun recordExternalConflict(culpritPackage: String?) {
        externalConflictDetected = true
        externalConflictPackage = culpritPackage
        val editor = prefs?.edit() ?: return
        editor.putBoolean(KEY_EXTERNAL_CONFLICT_DETECTED, true)
        if (culpritPackage != null) {
            editor.putString(KEY_EXTERNAL_CONFLICT_PKG, culpritPackage)
        } else {
            editor.remove(KEY_EXTERNAL_CONFLICT_PKG)
        }
        editor.apply()
    }

    private suspend fun detectExternalPassThroughCulpritLocked(): String? {
        val cmd = "dumpsys settings 2>/dev/null | awk '" +
            "/^_id:[0-9]+ name:$PASS_THROUGH_KEY / { in_pt=1; hdr=\$0; next } " +
            "in_pt && (/^[[:space:]]*$/ || /^_id:/) { exit } " +
            "in_pt { print } " +
            "END { if (hdr != \"\") printf \"__HDR__%s\\n\", hdr }'"
        val output = runCommand(cmd, 3000) ?: return null
        return parseExternalPassThroughCulprit(output, appContext?.packageName)
    }

    private fun parseExternalPassThroughCulprit(output: String, selfPkg: String?): String? {
        var hdrLine: String? = null
        var lastResetPkg: String? = null
        for (rawLine in output.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("__HDR__")) {
                hdrLine = line.removePrefix("__HDR__")
            } else if (line.contains("newValue:0")) {
                val pkg = HISTORY_PACKAGE_REGEX.find(line)?.groupValues?.getOrNull(1)
                if (!pkg.isNullOrBlank()) {
                    lastResetPkg = pkg
                }
            }
        }
        val candidate = if (lastResetPkg != null) {
            lastResetPkg
        } else {
            val hdr = hdrLine ?: return null
            val value = HEADER_VALUE_REGEX.find(hdr)?.groupValues?.getOrNull(1)
            if (value == "0") HEADER_PKG_REGEX.find(hdr)?.groupValues?.getOrNull(1) else null
        }
        return if (isIgnoredWriterPackage(candidate, selfPkg)) null else candidate
    }

    private fun isIgnoredWriterPackage(pkg: String?, selfPkg: String?): Boolean =
        pkg.isNullOrBlank() || pkg == "null" || pkg == "root" || pkg == "com.android.shell" || pkg == selfPkg

    private val HEADER_PKG_REGEX = Regex("""\bpkg:(\S+)""")
    private val HEADER_VALUE_REGEX = Regex("""\bvalue:(\S+)""")
    private val HISTORY_PACKAGE_REGEX = Regex("""\bpackage:(\S+)""")

    private fun parsePassThroughLines(rawValue: String?, rawExitCode: String?): Boolean? {
        val rc = rawExitCode?.trim()?.toIntOrNull() ?: return null
        if (rc != 0) return null
        return when (rawValue?.trim()) {
            "1" -> true
            "0", "null", "" -> false
            else -> null
        }
    }

    private fun parseState(value: String?): Boolean? = when (value?.trim()) {
        "1" -> true
        "0" -> false
        else -> null
    }

    private fun parseKernelPassThroughState(value: String?): Boolean? = when (value?.trim()) {
        "1", "2" -> true
        "0" -> false
        else -> null
    }

    private fun resolvePassThroughHardwareState(
        settingsActive: Boolean?,
        kernelPassThroughActive: Boolean?,
        directChargingStatus: String?
    ): PassThroughHardwareState? {
        if (settingsActive != true) return null
        if (directChargingStatus != null) {
            return if (directChargingStatus.equals("BYPASS_MODE", ignoreCase = true)) {
                PassThroughHardwareState.BYPASS_ACTIVE
            } else {
                PassThroughHardwareState.ADJUSTING_PPS
            }
        }
        return when (kernelPassThroughActive) {
            true -> PassThroughHardwareState.BYPASS_ACTIVE
            false -> PassThroughHardwareState.ADJUSTING_PPS
            null -> null
        }
    }

    private data class NativeBatteryInfo(
        val percent: Int?,
        val isWired: Boolean,
        val isWireless: Boolean
    )

    private fun readNativeBatteryInfo(): NativeBatteryInfo {
        val ctx = appContext ?: return NativeBatteryInfo(null, isWired = false, isWireless = false)
        val batteryIntent = runCatching {
            ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val plugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val isWired = (plugged and (BatteryManager.BATTERY_PLUGGED_AC or BatteryManager.BATTERY_PLUGGED_USB)) != 0
        val isWireless = (plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS) != 0
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val intentPercent = if (level >= 0 && scale > 0) (level * 100) / scale else null
        val bmPercent = if (intentPercent == null) {
            runCatching {
                ctx.getSystemService(BatteryManager::class.java)
                    ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                    ?.takeIf { it in 0..100 }
            }.getOrNull()
        } else {
            null
        }
        return NativeBatteryInfo(intentPercent ?: bmPercent, isWired, isWireless)
    }

    private fun buildPowerStatus(
        native: NativeBatteryInfo,
        sysfsCapacity: Int?,
        rawChargingType: String?,
        kernelPassThroughActive: Boolean?,
        passThroughHardwareState: PassThroughHardwareState? = null
    ): PowerStatus {
        val batteryPercent = native.percent ?: sysfsCapacity
        val isPps = rawChargingType?.contains("APDO", ignoreCase = true) == true
        return PowerStatus(
            batteryPercent = batteryPercent,
            isWired = native.isWired,
            isWireless = native.isWireless,
            isPpsCharger = native.isWired && isPps,
            chargingType = rawChargingType,
            kernelPassThroughActive = kernelPassThroughActive,
            passThroughHardwareState = passThroughHardwareState
        )
    }

    private suspend fun readPowerStatusLocked(includeChargingType: Boolean): PowerStatus {
        val native = readNativeBatteryInfo()
        val needCapacity = native.percent == null
        if (!includeChargingType && !needCapacity) {
            return buildPowerStatus(native, null, null, null)
        }
        val cmd = buildString {
            if (includeChargingType) {
                append("ct=\$(cat $CHARGING_TYPE_PATH 2>/dev/null); ")
                append("if [ -z \"\$ct\" ] || [ \"\$ct\" = \"NONE\" ]; then ")
                append("ct2=\$(cat $CHG_TYPE_PATH 2>/dev/null); [ -n \"\$ct2\" ] && ct=\"\$ct2\"; ")
                append("fi; ")
            } else {
                append("ct=''; ")
            }
            if (needCapacity) {
                append("cap=\$(cat $CAPACITY_PATH 2>/dev/null); ")
            } else {
                append("cap=''; ")
            }
            append("printf '%s\\n%s\\n' \"\$ct\" \"\$cap\"")
        }
        val lines = runCommand(cmd, 1500)?.split('\n')
        val rawChargingType = lines?.getOrNull(0)?.trim()?.takeIf { it.isNotEmpty() }
        val sysfsCapacity = lines?.getOrNull(1)?.trim()?.toIntOrNull()?.takeIf { it in 0..100 }
        return buildPowerStatus(native, sysfsCapacity, rawChargingType, null)
    }

    private fun readPassThroughNative(): Boolean? = runCatching {
        val cr = appContentResolver ?: return null
        Settings.System.getInt(cr, PASS_THROUGH_KEY, 0) == 1
    }.getOrNull()

    private suspend fun runCommand(command: String, timeoutMs: Long = 1500): String? =
        withContext(Dispatchers.IO) {
            shellMutex.withLock {
                val finishedNormally = AtomicBoolean(false)
                var completionHandle: kotlinx.coroutines.DisposableHandle? = null
                try {
                    withTimeoutOrNull(timeoutMs) {
                        completionHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                            if (cause != null && !finishedNormally.get()) {
                                closeProcessUnchecked(suProcess)
                            }
                        }
                        for (attempt in 0..1) {
                            val reused = suProcess?.isAlive == true
                            if (!reused) {
                                closeShellLocked()
                                val started = ProcessBuilder("su", "-mm")
                                    .redirectError(File("/dev/null"))
                                    .start()
                                suProcess = started
                                suWriter = started.outputStream.bufferedWriter()
                                suReader = started.inputStream.bufferedReader()
                            }
                            val writer = suWriter
                            val reader = suReader
                            if (writer == null || reader == null) {
                                closeShellLocked()
                                continue
                            }
                            try {
                                val token = "__END_${System.nanoTime()}__"
                                writer.write("\n{\n$command\n}\nprintf '\\n%s:%d\\n' '$token' \$?\n")
                                writer.flush()

                                val sb = StringBuilder()
                                while (true) {
                                    val line = reader.readLine() ?: throw IOException("EOF")
                                    if (line.startsWith("$token:")) {
                                        val exitCode = line.substringAfter(':').toIntOrNull() ?: 1
                                        finishedNormally.set(true)
                                        return@withTimeoutOrNull if (exitCode == 0) {
                                            if (sb.isNotEmpty() && sb[sb.length - 1] == '\n') {
                                                sb.setLength(sb.length - 1)
                                            }
                                            sb.toString()
                                        } else {
                                            null
                                        }
                                    }
                                    if (sb.length + line.length + 1 > 16384) {
                                        closeShellLocked()
                                        finishedNormally.set(true)
                                        return@withTimeoutOrNull null
                                    }
                                    sb.append(line).append('\n')
                                }
                            } catch (_: IOException) {
                                closeShellLocked()
                                if (reused && attempt == 0 && coroutineContext.isActive) {
                                    continue
                                }
                                finishedNormally.set(true)
                                return@withTimeoutOrNull null
                            }
                        }
                        finishedNormally.set(true)
                        null
                    }
                } catch (_: IOException) {
                    closeShellLocked()
                    null
                } catch (_: SecurityException) {
                    closeShellLocked()
                    null
                } finally {
                    completionHandle?.dispose()
                    if (!finishedNormally.get() || suProcess?.isAlive != true) {
                        closeShellLocked()
                    }
                }
            }
        }

    private fun closeShellLocked() {
        runCatching { suWriter?.close() }
        runCatching { suReader?.close() }
        closeProcessUnchecked(suProcess)
        suWriter = null
        suReader = null
        suProcess = null
    }

    private fun closeProcessUnchecked(proc: Process?) {
        proc ?: return
        runCatching { proc.destroyForcibly() }
        runCatching { proc.inputStream.close() }
        runCatching { proc.outputStream.close() }
        runCatching { proc.errorStream.close() }
    }
}
