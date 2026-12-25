package com.example.cryptoapp.Utils

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R

import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class ShellCommandResult(
    val exitCode: Int,
    val standardOutput: String,
    val errorOutput: String,
    val timedOut: Boolean,
    val durationMillis: Long
)

/** Command execution identity. Shizuku usually uses shell (uid 2000); Sui may start it as root. */
enum class ShellExecutionMode(private val titleProvider: () -> String) {
    APP({ L10n.textOr(R.string.l10n_app_sandbox, "App sandbox") }),
    ROOT({ "Root" }),
    SHIZUKU({ "Shizuku" });

    val displayName: String get() = titleProvider()
}

/**
 * Execute a single Android shell command.
 * Read stdout and stderr concurrently to avoid deadlock from full buffers; forcibly terminate timed-out commands.
 */
object ShellCommandExecutor {
    fun execute(
        context: android.content.Context,
        command: String,
        mode: ShellExecutionMode,
        timeoutSeconds: Long = 20
    ): ShellCommandResult {
        require(command.isNotBlank()) { L10n.textOr(R.string.l10n_command_cannot_be_empty, "Command cannot be empty") }
        if (mode == ShellExecutionMode.SHIZUKU) {
            return ShizukuShellClient.execute(context.applicationContext, command, timeoutSeconds)
        }
        val startedAt = System.currentTimeMillis()
        val arguments = if (mode == ShellExecutionMode.ROOT) listOf(resolveSuPath(), "-c", command)
        else listOf("/system/bin/sh", "-c", command)
        val process = ProcessBuilder(arguments).start()
        val readers = Executors.newFixedThreadPool(2)
        return try {
            val output = readers.submit<String> {
                process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
            val error = readers.submit<String> {
                process.errorStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
            val completed = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!completed) process.destroyForcibly()
            ShellCommandResult(
                exitCode = if (completed) process.exitValue() else -1,
                standardOutput = output.get(2, TimeUnit.SECONDS).trimEnd(),
                errorOutput = error.get(2, TimeUnit.SECONDS).trimEnd(),
                timedOut = !completed,
                durationMillis = System.currentTimeMillis() - startedAt
            )
        } catch (interrupted: InterruptedException) {
            process.destroyForcibly()
            Thread.currentThread().interrupt()
            throw interrupted
        } finally {
            readers.shutdownNow()
            process.destroy()
        }
    }

    /**
     * Resolve an available absolute su path. KernelSU uses /data/adb/ksu/bin and APatch uses
     * /data/adb/ap/bin, neither normally on PATH. Magisk su is usually on PATH.
     * If no candidate exists, fall back to bare "su" so system PATH resolves it or reports an error.
     */
    private fun resolveSuPath(): String {
        val candidates = listOf(
            "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su", "/data/adb/magisk/bin/su",
            "/sbin/su", "/system/bin/su", "/system/xbin/su", "su"
        )
        return candidates.firstOrNull { path -> !path.contains('/') || File(path).exists() } ?: "su"
    }
}
