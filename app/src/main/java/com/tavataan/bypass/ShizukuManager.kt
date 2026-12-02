package com.tavataan.bypass

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.IBinder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

/**
 * Manages Shizuku binder lifecycle, permissions, and AIDL UserService connection.
 */
object ShizukuManager {
    private const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
    private const val REQUEST_CODE_SHIZUKU = 9001

    @Volatile
    private var initialized = false

    @Volatile
    private var binderReady = false

    @Volatile
    private var userService: IShizukuBypassService? = null

    private var pendingBindDeferred: CompletableDeferred<IShizukuBypassService?>? = null
    private var permissionCallback: ((Boolean) -> Unit)? = null
    private var stateListeners = LinkedHashSet<() -> Unit>()
    private val serviceMutex = Mutex()
    private var userServiceArgs: Shizuku.UserServiceArgs? = null

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        binderReady = true
        notifyStateChanged()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        binderReady = false
        userService = null
        pendingBindDeferred?.complete(null)
        pendingBindDeferred = null
        notifyStateChanged()
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == REQUEST_CODE_SHIZUKU) {
                val granted = grantResult == PackageManager.PERMISSION_GRANTED
                permissionCallback?.invoke(granted)
                permissionCallback = null
                notifyStateChanged()
            }
        }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val stub = service?.let { IShizukuBypassService.Stub.asInterface(it) }
            userService = stub
            pendingBindDeferred?.complete(stub)
            pendingBindDeferred = null
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            userService = null
            pendingBindDeferred?.complete(null)
            pendingBindDeferred = null
        }
    }

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appCtx = context.applicationContext
            val isDebuggable = (appCtx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            val versionCode = runCatching {
                appCtx.packageManager.getPackageInfo(appCtx.packageName, 0).longVersionCode.toInt()
            }.getOrDefault(1)

            userServiceArgs = Shizuku.UserServiceArgs(
                ComponentName(appCtx, ShizukuBypassService::class.java)
            )
                .daemon(false)
                .processNameSuffix("bypass_service")
                .debuggable(isDebuggable)
                .version(versionCode)

            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
            binderReady = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
            initialized = true
        }
    }

    fun addStateListener(listener: () -> Unit) {
        synchronized(stateListeners) {
            stateListeners.add(listener)
        }
    }

    fun removeStateListener(listener: () -> Unit) {
        synchronized(stateListeners) {
            stateListeners.remove(listener)
        }
    }

    private fun notifyStateChanged() {
        val snapshot = synchronized(stateListeners) { stateListeners.toList() }
        snapshot.forEach { runCatching { it.invoke() } }
    }

    fun isShizukuInstalled(context: Context): Boolean {
        return try {
            context.packageManager.getPackageInfo(SHIZUKU_PKG, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    fun isShizukuRunning(): Boolean {
        val ping = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        binderReady = ping
        return ping
    }

    fun hasShizukuPermission(): Boolean {
        if (!isShizukuRunning()) return false
        return runCatching {
            !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    fun requestPermission(onResult: (Boolean) -> Unit) {
        if (!isShizukuRunning()) {
            onResult(false)
            return
        }
        if (hasShizukuPermission()) {
            onResult(true)
            return
        }
        permissionCallback = onResult
        runCatching {
            Shizuku.requestPermission(REQUEST_CODE_SHIZUKU)
        }.onFailure {
            permissionCallback = null
            onResult(false)
        }
    }

    private suspend fun getOrBindService(context: Context): IShizukuBypassService? =
        serviceMutex.withLock {
            init(context)
            if (!hasShizukuPermission()) return@withLock null
            val existing = userService
            if (existing != null && runCatching { existing.isAlive }.getOrDefault(false)) {
                return@withLock existing
            }
            val args = userServiceArgs ?: return@withLock null
            val deferred = CompletableDeferred<IShizukuBypassService?>()
            pendingBindDeferred = deferred
            try {
                Shizuku.bindUserService(args, serviceConnection)
            } catch (_: Throwable) {
                pendingBindDeferred = null
                return@withLock null
            }
            withTimeoutOrNull(6000) { deferred.await() }
        }

    suspend fun setPassThrough(context: Context, value: Int): Result<Boolean> =
        withContext(Dispatchers.IO) {
            val svc = getOrBindService(context)
                ?: return@withContext Result.failure(IllegalStateException("Shizuku service unavailable"))
            try {
                val res = svc.setPassThrough(value) ?: "ERR:null"
                if (res.startsWith("OK:")) {
                    Result.success(res.removePrefix("OK:") == "1")
                } else {
                    Result.failure(IllegalStateException(res.removePrefix("ERR:")))
                }
            } catch (t: Throwable) {
                userService = null
                Result.failure(t)
            }
        }

    suspend fun installHelperApk(context: Context, apkBytes: ByteArray, helperPkg: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            val svc = getOrBindService(context)
                ?: return@withContext Result.failure(IllegalStateException("Shizuku service unavailable"))
            try {
                val res = svc.installHelperApk(apkBytes, helperPkg) ?: "ERR:null"
                if (res == "OK") {
                    Result.success(Unit)
                } else {
                    Result.failure(IllegalStateException(res.removePrefix("ERR:")))
                }
            } catch (t: Throwable) {
                userService = null
                Result.failure(t)
            }
        }

    fun unbindIfNeeded() {
        val args = userServiceArgs ?: return
        if (userService != null && isShizukuRunning()) {
            runCatching { Shizuku.unbindUserService(args, serviceConnection, true) }
        }
        userService = null
    }
}
