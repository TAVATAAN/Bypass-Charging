package com.tavataan.bypass

import java.io.File
import java.io.FileInputStream
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Shizuku UserService running at UID 2000 (shell) or UID 0 (root).
 * Avoids deprecated Shizuku.newProcess() by executing commands directly inside the UserService process.
 */
class ShizukuBypassService : IShizukuBypassService.Stub() {

    override fun isAlive(): Boolean = true

    override fun setPassThrough(value: Int): String {
        if (value != 0 && value != 1) {
            return "ERR:Invalid value $value"
        }
        return try {
            val putRes = execShell("settings put system pass_through $value", 5000)
            if (putRes.exitCode != 0) {
                return "ERR:settings put failed (${putRes.exitCode}): ${putRes.output}"
            }
            val getRes = execShell("settings get system pass_through", 3000)
            val readback = getRes.output.trim()
            if (readback == value.toString()) {
                "OK:$readback"
            } else {
                "ERR:Readback mismatch ($readback)"
            }
        } catch (t: Throwable) {
            "ERR:${t.javaClass.simpleName}:${t.message}"
        }
    }

    override fun installHelperApk(apkBytes: ByteArray?, helperPkg: String): String {
        if (apkBytes == null || apkBytes.isEmpty()) {
            return "ERR:Helper APK bytes empty"
        }
        if (!helperPkg.matches(Regex("[a-zA-Z0-9._]+"))) {
            return "ERR:Invalid helper package name"
        }

        return try {
            val size = apkBytes.size
            val installProc = ProcessBuilder(
                "pm", "install", "-r", "-S", size.toString(), "--bypass-low-target-sdk-block"
            ).redirectErrorStream(true).start()

            installProc.outputStream.use { out ->
                out.write(apkBytes)
                out.flush()
            }
            val finished = installProc.waitFor(30, TimeUnit.SECONDS)
            if (!finished) {
                installProc.destroyForcibly()
                return "ERR:pm install timed out"
            }
            val installOut = installProc.inputStream.bufferedReader().readText().trim()
            if (installProc.exitValue() != 0 || !installOut.contains("Success")) {
                return "ERR:pm install failed: $installOut"
            }

            val appOpsRes = execShell("appops set $helperPkg WRITE_SETTINGS allow", 5000)
            if (appOpsRes.exitCode != 0) {
                return "ERR:appops failed: ${appOpsRes.output}"
            }

            // Android 15+/17 keeps newly installed apps without launched Activities in stopped=true,
            // which blocks ContentProvider authority resolution until unstopped.
            val unstopRes = execShell("cmd package unstop --user 0 $helperPkg", 5000)
            if (unstopRes.exitCode != 0) {
                return "ERR:unstop failed: ${unstopRes.output}"
            }

            "OK"
        } catch (t: Throwable) {
            "ERR:${t.javaClass.simpleName}:${t.message}"
        }
    }

    override fun destroy() {
        exitProcess(0)
    }

    private data class ShellResult(val exitCode: Int, val output: String)

    private fun execShell(command: String, timeoutMs: Long): ShellResult {
        val proc = ProcessBuilder("sh", "-c", command)
            .redirectErrorStream(true)
            .start()
        val done = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!done) {
            proc.destroyForcibly()
            return ShellResult(-1, "timeout")
        }
        val out = proc.inputStream.bufferedReader().readText()
        return ShellResult(proc.exitValue(), out)
    }
}
