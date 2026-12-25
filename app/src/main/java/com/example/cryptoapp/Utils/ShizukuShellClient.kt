package com.example.cryptoapp.Utils

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.example.cryptoapp.BuildConfig
import com.example.cryptoapp.shizuku.IShizukuShellService
import com.example.cryptoapp.shizuku.ShizukuShellUserService
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Wrap Shizuku status and UserService connection so activities do not handle Binder directly. */
object ShizukuShellClient {
    fun isRunning(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun isAuthorized(): Boolean = isRunning() && runCatching {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun execute(context: Context, command: String, timeoutSeconds: Long = 20): ShellCommandResult {
        check(isRunning()) { L10n.text(R.string.l10n_shizuku_service_is_not_running_start_it_in_shizuku_f) }
        check(isAuthorized()) { L10n.text(R.string.l10n_shizuku_permission_has_not_been_granted) }

        val latch = CountDownLatch(1)
        var remote: IShizukuShellService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                remote = IShizukuShellService.Stub.asInterface(binder)
                latch.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                remote = null
            }
        }
        val args = Shizuku.UserServiceArgs(ComponentName(context, ShizukuShellUserService::class.java))
            .processNameSuffix("terminal")
            .debuggable(BuildConfig.DEBUG)
            // Increment when UserService implementation changes so Shizuku destroys service processes using the old APK code.
            .version(2)
            .tag("toolbox_terminal")

        Shizuku.bindUserService(args, connection)
        try {
            check(latch.await(8, TimeUnit.SECONDS)) { L10n.text(R.string.l10n_connection_to_shizuku_userservice_timed_out) }
            val values = checkNotNull(remote).execute(command, timeoutSeconds.coerceIn(1, 120).toInt())
            return ShellCommandResult(
                exitCode = values.getOrNull(0)?.toIntOrNull() ?: -1,
                standardOutput = values.getOrNull(1).orEmpty(),
                errorOutput = values.getOrNull(2).orEmpty(),
                timedOut = values.getOrNull(3).toBoolean(),
                durationMillis = values.getOrNull(4)?.toLongOrNull() ?: 0L
            )
        } finally {
            // Some ROM/Shizuku versions do not call destroy immediately with remove=true; explicitly request service exit
            // then unbind to avoid leaving a shell/root process running in the background.
            runCatching { remote?.destroy() }
            runCatching { Shizuku.unbindUserService(args, connection, true) }
        }
    }
}
