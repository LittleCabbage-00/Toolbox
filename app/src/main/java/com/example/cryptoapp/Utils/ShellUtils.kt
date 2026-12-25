package com.example.cryptoapp.Utils

import java.io.BufferedReader
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStreamReader

/** Shell command utility for root/sh identities, returning exit code and output. */
object ShellUtils {
    const val COMMAND_SU = "su"
    const val COMMAND_SH = "sh"
    const val COMMAND_EXIT = "exit\n"
    const val COMMAND_LINE_END = "\n"

    /** Check whether root access is available. */
    @JvmStatic
    fun checkRootPermission(): Boolean = execCommand("echo root", true, false).result == 0

    /** Execute a shell command and return results by default. */
    @JvmStatic
    fun execCommand(command: String, isRoot: Boolean): CommandResult =
        execCommand(arrayOf(command), isRoot, true)

    /** Execute a list of shell commands and return results by default. */
    @JvmStatic
    fun execCommand(commands: List<String>?, isRoot: Boolean): CommandResult =
        execCommand(commands?.toTypedArray(), isRoot, true)

    /** Execute an array of shell commands and return results by default. */
    @JvmStatic
    fun execCommand(commands: Array<String>?, isRoot: Boolean): CommandResult =
        execCommand(commands, isRoot, true)

    @JvmStatic
    fun execCommand(command: String, isRoot: Boolean, isNeedResultMsg: Boolean): CommandResult =
        execCommand(arrayOf(command), isRoot, isNeedResultMsg)

    @JvmStatic
    fun execCommand(commands: List<String>?, isRoot: Boolean, isNeedResultMsg: Boolean): CommandResult =
        execCommand(commands?.toTypedArray(), isRoot, isNeedResultMsg)

    /**
     * Execute an array of shell commands.
     * - If isNeedResultMsg is false, both successMsg and errorMsg are null.
     * - A result of -1 indicates an exception.
     */
    @JvmStatic
    fun execCommand(commands: Array<String>?, isRoot: Boolean, isNeedResultMsg: Boolean): CommandResult {
        var result = -1
        if (commands == null || commands.isEmpty()) return CommandResult(result, null, null)

        var process: Process? = null
        var successResult: BufferedReader? = null
        var errorResult: BufferedReader? = null
        var successMsg: StringBuilder? = null
        var errorMsg: StringBuilder? = null
        var os: DataOutputStream? = null
        try {
            process = Runtime.getRuntime().exec(if (isRoot) COMMAND_SU else COMMAND_SH)
            os = DataOutputStream(process.outputStream)
            for (command in commands) {
                if (command == null) continue
                // Do not use os.writeBytes(command); it can corrupt Chinese text encoding.
                os.write(command.toByteArray())
                os.writeBytes(COMMAND_LINE_END)
                os.flush()
            }
            os.writeBytes(COMMAND_EXIT)
            os.flush()
            result = process.waitFor()
            if (isNeedResultMsg) {
                successMsg = StringBuilder()
                errorMsg = StringBuilder()
                successResult = BufferedReader(InputStreamReader(process.inputStream))
                errorResult = BufferedReader(InputStreamReader(process.errorStream))
                var s: String?
                while (successResult.readLine().also { s = it } != null) successMsg.append(s)
                while (errorResult.readLine().also { s = it } != null) errorMsg.append(s)
            }
        } catch (e: IOException) {
            e.printStackTrace()
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            try {
                os?.close()
                successResult?.close()
                errorResult?.close()
            } catch (e: IOException) {
                e.printStackTrace()
            }
            process?.destroy()
        }
        return CommandResult(result, successMsg?.toString(), errorMsg?.toString())
    }

    /** Execution result: 0 indicates success; other values follow Linux shell conventions. */
    class CommandResult {
        var result = 0
        var successMsg: String? = null
        var errorMsg: String? = null

        constructor(result: Int) {
            this.result = result
        }

        constructor(result: Int, successMsg: String?, errorMsg: String?) {
            this.result = result
            this.successMsg = successMsg
            this.errorMsg = errorMsg
        }
    }
}
