package com.siam.devicesafety.core

import java.io.File
import java.util.concurrent.TimeUnit

data class AdbExecutionResult(
    val exitCode: Int,
    val output: String
)

fun interface AdbCommandRunner {
    fun run(args: List<String>): AdbExecutionResult
}

enum class DeviceSafetyViolationCode {
    UNAPPROVED_DEVICE_TARGET,
    MISSING_EXPLICIT_SERIAL,
    SERIAL_MISMATCH,
    REJECTED_SERIAL_FORMAT,
    PROTECTED_PHYSICAL_DEVICE,
    ADB_COMMAND_FAILED,
    AMBIGUOUS_ADB_TARGET,
    MISSING_OR_OFFLINE_EMULATOR,
    NOT_AN_EMULATOR,
    PROTECTED_PHYSICAL_MODEL
}

class DeviceSafetyViolationException(
    val code: DeviceSafetyViolationCode,
    override val message: String
) : IllegalStateException(message)

data class ApprovedEmulatorTarget(
    val serial: String,
    val qemuProp: String,
    val modelProp: String,
    val deviceProp: String
)

object EmulatorDeviceSafetyGuard {

    val DEFAULT_PROTECTED_TOKENS: List<String> = listOf(
        "23043rp34g",
        "pipa",
        "c6d4df"
    )

    private val EMULATOR_SERIAL_REGEX = Regex("^emulator-\\d+$")

    fun isGuardedDeviceTask(taskName: String): Boolean {
        return taskName.startsWith("connected") ||
            taskName.startsWith("install") ||
            taskName.startsWith("uninstall") ||
            taskName == "deviceAndroidTest" ||
            taskName == "deviceCheck"
    }

    fun verifyOrThrow(
        taskName: String,
        allowEmulatorDeviceTarget: String?,
        approvedEmulatorSerial: String?,
        androidSerialEnv: String?,
        adbRunner: AdbCommandRunner,
        protectedTokens: List<String> = DEFAULT_PROTECTED_TOKENS
    ): ApprovedEmulatorTarget {
        val normalizedTokens = protectedTokens.map { it.lowercase() }

        if (!allowEmulatorDeviceTarget.equals("true", ignoreCase = true)) {
            throw DeviceSafetyViolationException(
                code = DeviceSafetyViolationCode.UNAPPROVED_DEVICE_TARGET,
                message = "DEVICE SAFETY GUARD: Unrestricted device task '$taskName' is blocked to protect " +
                    "physical tablet 23043RP34G. Explicitly pass -PallowEmulatorDeviceTarget=true " +
                    "-PapprovedEmulatorSerial=<emulator-serial> with matching ANDROID_SERIAL=<emulator-serial>."
            )
        }

        val approved = approvedEmulatorSerial?.trim().orEmpty()
        val envTarget = androidSerialEnv?.trim().orEmpty()
        if (approved.isEmpty() || envTarget.isEmpty()) {
            throw DeviceSafetyViolationException(
                code = DeviceSafetyViolationCode.MISSING_EXPLICIT_SERIAL,
                message = "DEVICE SAFETY GUARD: Ambiguous or implicit device selection for '$taskName'. " +
                    "Both -PapprovedEmulatorSerial and ANDROID_SERIAL must be explicitly set to the same emulator serial."
            )
        }

        if (approved != envTarget) {
            throw DeviceSafetyViolationException(
                code = DeviceSafetyViolationCode.SERIAL_MISMATCH,
                message = "DEVICE SAFETY GUARD: Target mismatch for '$taskName': " +
                    "-PapprovedEmulatorSerial='$approved' != ANDROID_SERIAL='$envTarget'."
            )
        }

        val lowerSerial = approved.lowercase()
        if (normalizedTokens.any { lowerSerial.contains(it) }) {
            throw DeviceSafetyViolationException(
                code = DeviceSafetyViolationCode.PROTECTED_PHYSICAL_DEVICE,
                message = "DEVICE SAFETY GUARD: Protected physical device token in serial '$approved' for '$taskName'."
            )
        }
        if (!EMULATOR_SERIAL_REGEX.matches(lowerSerial)) {
            throw DeviceSafetyViolationException(
                code = DeviceSafetyViolationCode.REJECTED_SERIAL_FORMAT,
                message = "DEVICE SAFETY GUARD: Rejected non-emulator serial format '$approved' for '$taskName'. " +
                    "Expected '^emulator-<port>$'."
            )
        }

        fun runAdbChecked(args: List<String>): String {
            val result = try {
                adbRunner.run(args)
            } catch (t: Throwable) {
                throw DeviceSafetyViolationException(
                    code = DeviceSafetyViolationCode.ADB_COMMAND_FAILED,
                    message = "DEVICE SAFETY GUARD: adb ${args.joinToString(" ")} threw exception: ${t.message}"
                )
            }
            if (result.exitCode != 0) {
                throw DeviceSafetyViolationException(
                    code = DeviceSafetyViolationCode.ADB_COMMAND_FAILED,
                    message = "DEVICE SAFETY GUARD: adb ${args.joinToString(" ")} failed (exit ${result.exitCode}): ${result.output}"
                )
            }
            return result.output
        }

        val devicesOut = runAdbChecked(listOf("devices", "-l"))
        val attachedEntries = devicesOut.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("List of devices attached", ignoreCase = true) }
            .toList()

        val exactTargetEntries = attachedEntries.filter { line ->
            line.split(Regex("\\s+")).firstOrNull() == approved
        }
        val activeMatchingEntries = exactTargetEntries.filter { line ->
            line.split(Regex("\\s+")).getOrNull(1) == "device"
        }

        if (activeMatchingEntries.size > 1) {
            throw DeviceSafetyViolationException(
                code = DeviceSafetyViolationCode.AMBIGUOUS_ADB_TARGET,
                message = "DEVICE SAFETY GUARD: Multiple connected ADB entries matched '$approved' for '$taskName'.\n$devicesOut"
            )
        }
        if (activeMatchingEntries.isEmpty()) {
            throw DeviceSafetyViolationException(
                code = DeviceSafetyViolationCode.MISSING_OR_OFFLINE_EMULATOR,
                message = "DEVICE SAFETY GUARD: Expected exactly 1 connected 'device' entry for '$approved', found 0.\n$devicesOut"
            )
        }

        val deviceLine = activeMatchingEntries.single().lowercase()
        if (normalizedTokens.any { deviceLine.contains(it) }) {
            throw DeviceSafetyViolationException(
                code = DeviceSafetyViolationCode.PROTECTED_PHYSICAL_DEVICE,
                message = "DEVICE SAFETY GUARD: Protected physical tablet token detected on target line '$deviceLine'."
            )
        }

        val qemuProp = runAdbChecked(listOf("-s", approved, "shell", "getprop", "ro.kernel.qemu")).trim()
        val modelProp = runAdbChecked(listOf("-s", approved, "shell", "getprop", "ro.product.model")).trim()
        val deviceProp = runAdbChecked(listOf("-s", approved, "shell", "getprop", "ro.product.device")).trim()

        if (qemuProp != "1") {
            throw DeviceSafetyViolationException(
                code = DeviceSafetyViolationCode.NOT_AN_EMULATOR,
                message = "DEVICE SAFETY GUARD: Target '$approved' failed emulator verification " +
                    "(ro.kernel.qemu='$qemuProp', expected '1')."
            )
        }

        val lowerModel = modelProp.lowercase()
        val lowerDevice = deviceProp.lowercase()
        if (normalizedTokens.any { lowerModel.contains(it) || lowerDevice.contains(it) }) {
            throw DeviceSafetyViolationException(
                code = DeviceSafetyViolationCode.PROTECTED_PHYSICAL_MODEL,
                message = "DEVICE SAFETY GUARD: Protected physical tablet property detected on '$approved' " +
                    "(model='$modelProp', device='$deviceProp')."
            )
        }

        return ApprovedEmulatorTarget(
            serial = approved,
            qemuProp = qemuProp,
            modelProp = modelProp,
            deviceProp = deviceProp
        )
    }

    fun processAdbRunner(adbCommand: String): AdbCommandRunner = AdbCommandRunner { args ->
        val proc = ProcessBuilder(listOf(adbCommand) + args)
            .redirectErrorStream(true)
            .start()
        val completed = proc.waitFor(20, TimeUnit.SECONDS)
        if (!completed) {
            proc.destroyForcibly()
            return@AdbCommandRunner AdbExecutionResult(
                exitCode = -1,
                output = "Timed out waiting for adb ${args.joinToString(" ")}"
            )
        }
        val output = proc.inputStream.bufferedReader().use { it.readText() }
        AdbExecutionResult(exitCode = proc.exitValue(), output = output)
    }

    fun resolveAdbCommand(rootDir: File, sdkDirEnv: String?): String {
        val localPropsFile = File(rootDir, "local.properties")
        val sdkDirFromLocalProps = if (localPropsFile.exists()) {
            localPropsFile.readLines()
                .firstOrNull { it.startsWith("sdk.dir=") }
                ?.substringAfter("sdk.dir=")
                ?.replace("\\\\", "\\")
                ?.replace("\\:", ":")
                ?.trim()
        } else {
            null
        }
        val sdkPath = sdkDirFromLocalProps ?: sdkDirEnv
        val isWindows = System.getProperty("os.name")?.lowercase()?.contains("win") == true
        val exeName = if (isWindows) "adb.exe" else "adb"
        val candidate = sdkPath?.let { File(it, "platform-tools/$exeName") }
        return if (candidate != null && candidate.exists()) candidate.absolutePath else "adb"
    }
}
