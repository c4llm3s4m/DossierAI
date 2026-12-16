package com.siam.dossierai.safety

import com.siam.devicesafety.core.AdbCommandRunner
import com.siam.devicesafety.core.AdbExecutionResult
import com.siam.devicesafety.core.DeviceSafetyViolationCode
import com.siam.devicesafety.core.DeviceSafetyViolationException
import com.siam.devicesafety.core.EmulatorDeviceSafetyGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Deterministic safety verification suite (`S01`–`S12`) for DossierAI emulator-only
 * Gradle device guards using mocked ADB responses (never touching any physical device).
 */
class Phase4A5CDeviceSafetyTest {

    private class RecordingMockAdbRunner(
        private val responder: (List<String>) -> AdbExecutionResult
    ) : AdbCommandRunner {
        val recordedCommands = mutableListOf<List<String>>()
        override fun run(args: List<String>): AdbExecutionResult {
            recordedCommands += args
            return responder(args)
        }
    }

    private fun expectViolation(
        expectedCode: DeviceSafetyViolationCode,
        block: () -> Unit
    ): DeviceSafetyViolationException {
        try {
            block()
            fail("Expected DeviceSafetyViolationException($expectedCode) but succeeded.")
        } catch (ex: DeviceSafetyViolationException) {
            assertEquals(expectedCode, ex.code)
            return ex
        }
        throw AssertionError("Unreachable")
    }

    // S01: Approved emulator accepted (even while physical tablet is also attached)
    @Test
    fun s01_approvedEmulatorIsAcceptedEvenWhenTabletIsAlsoAttached() {
        val adb = RecordingMockAdbRunner { args ->
            when (args) {
                listOf("devices", "-l") -> AdbExecutionResult(
                    0,
                    """
                    List of devices attached
                    adb-c6d4df-eVZs0h._adb-tls-connect._tcp device product:pipa_global model:23043RP34G device:pipa transport_id:92
                    emulator-5554          device product:sdk_gphone64_x86_64 model:sdk_gphone64_x86_64 device:emu64xa transport_id:93
                    """.trimIndent()
                )
                listOf("-s", "emulator-5554", "shell", "getprop", "ro.kernel.qemu") -> AdbExecutionResult(0, "1\n")
                listOf("-s", "emulator-5554", "shell", "getprop", "ro.product.model") -> AdbExecutionResult(0, "sdk_gphone64_x86_64\n")
                listOf("-s", "emulator-5554", "shell", "getprop", "ro.product.device") -> AdbExecutionResult(0, "emu64xa\n")
                else -> AdbExecutionResult(1, "unexpected adb args: $args")
            }
        }

        val target = EmulatorDeviceSafetyGuard.verifyOrThrow(
            taskName = "connectedDebugAndroidTest",
            allowEmulatorDeviceTarget = "true",
            approvedEmulatorSerial = "emulator-5554",
            androidSerialEnv = "emulator-5554",
            adbRunner = adb
        )

        assertEquals("emulator-5554", target.serial)
        assertEquals("1", target.qemuProp)
        assertEquals("sdk_gphone64_x86_64", target.modelProp)
        assertEquals("emu64xa", target.deviceProp)
    }

    // S02: Protected tablet rejected
    @Test
    fun s02_protectedTabletSerialIsRejectedWithoutIssuingAdbShell() {
        val adb = RecordingMockAdbRunner { AdbExecutionResult(0, "") }

        expectViolation(DeviceSafetyViolationCode.PROTECTED_PHYSICAL_DEVICE) {
            EmulatorDeviceSafetyGuard.verifyOrThrow(
                taskName = "connectedDebugAndroidTest",
                allowEmulatorDeviceTarget = "true",
                approvedEmulatorSerial = "adb-c6d4df-eVZs0h._adb-tls-connect._tcp",
                androidSerialEnv = "adb-c6d4df-eVZs0h._adb-tls-connect._tcp",
                adbRunner = adb
            )
        }
        expectViolation(DeviceSafetyViolationCode.REJECTED_SERIAL_FORMAT) {
            EmulatorDeviceSafetyGuard.verifyOrThrow(
                taskName = "installDebug",
                allowEmulatorDeviceTarget = "true",
                approvedEmulatorSerial = "9A2B3C4D5E",
                androidSerialEnv = "9A2B3C4D5E",
                adbRunner = adb
            )
        }
        assertTrue(adb.recordedCommands.isEmpty())
    }

    // S03: Multiple-device ambiguity rejected
    @Test
    fun s03_multipleDeviceAmbiguityIsRejected() {
        val adbDuplicate = RecordingMockAdbRunner { args ->
            if (args == listOf("devices", "-l")) {
                AdbExecutionResult(
                    0,
                    """
                    List of devices attached
                    emulator-5554 device product:sdk_gphone64_x86_64 model:sdk_gphone64_x86_64 device:emu64xa transport_id:1
                    emulator-5554 device product:sdk_gphone64_x86_64 model:sdk_gphone64_x86_64 device:emu64xa transport_id:2
                    """.trimIndent()
                )
            } else {
                AdbExecutionResult(1, "unexpected")
            }
        }
        expectViolation(DeviceSafetyViolationCode.AMBIGUOUS_ADB_TARGET) {
            EmulatorDeviceSafetyGuard.verifyOrThrow(
                taskName = "connectedDebugAndroidTest",
                allowEmulatorDeviceTarget = "true",
                approvedEmulatorSerial = "emulator-5554",
                androidSerialEnv = "emulator-5554",
                adbRunner = adbDuplicate
            )
        }

        val adbNoCall = RecordingMockAdbRunner { AdbExecutionResult(0, "") }
        expectViolation(DeviceSafetyViolationCode.MISSING_EXPLICIT_SERIAL) {
            EmulatorDeviceSafetyGuard.verifyOrThrow(
                taskName = "connectedDebugAndroidTest",
                allowEmulatorDeviceTarget = "true",
                approvedEmulatorSerial = "",
                androidSerialEnv = "emulator-5554",
                adbRunner = adbNoCall
            )
        }
        assertTrue(adbNoCall.recordedCommands.isEmpty())
    }

    // S04: Missing or offline emulator rejected
    @Test
    fun s04_missingOrOfflineEmulatorIsRejected() {
        val adbOffline = RecordingMockAdbRunner {
            AdbExecutionResult(0, "List of devices attached\nemulator-5554 offline transport_id:3\n")
        }
        expectViolation(DeviceSafetyViolationCode.MISSING_OR_OFFLINE_EMULATOR) {
            EmulatorDeviceSafetyGuard.verifyOrThrow(
                taskName = "connectedDebugAndroidTest",
                allowEmulatorDeviceTarget = "true",
                approvedEmulatorSerial = "emulator-5554",
                androidSerialEnv = "emulator-5554",
                adbRunner = adbOffline
            )
        }
    }

    // S05: Unrestricted connected test rejected
    @Test
    fun s05_unrestrictedConnectedTestsAreRejected() {
        assertTrue(EmulatorDeviceSafetyGuard.isGuardedDeviceTask("connectedDebugAndroidTest"))
        assertTrue(EmulatorDeviceSafetyGuard.isGuardedDeviceTask("connectedAndroidTest"))
        assertTrue(EmulatorDeviceSafetyGuard.isGuardedDeviceTask("connectedCheck"))
        assertTrue(EmulatorDeviceSafetyGuard.isGuardedDeviceTask("deviceAndroidTest"))
        assertTrue(EmulatorDeviceSafetyGuard.isGuardedDeviceTask("deviceCheck"))

        val adb = RecordingMockAdbRunner { AdbExecutionResult(0, "") }
        expectViolation(DeviceSafetyViolationCode.UNAPPROVED_DEVICE_TARGET) {
            EmulatorDeviceSafetyGuard.verifyOrThrow(
                taskName = "connectedDebugAndroidTest",
                allowEmulatorDeviceTarget = null,
                approvedEmulatorSerial = "emulator-5554",
                androidSerialEnv = "emulator-5554",
                adbRunner = adb
            )
        }
        assertTrue(adb.recordedCommands.isEmpty())
    }

    // S06: Unrestricted install / uninstall rejected
    @Test
    fun s06_unrestrictedInstallAndUninstallTasksAreRejected() {
        assertTrue(EmulatorDeviceSafetyGuard.isGuardedDeviceTask("installDebug"))
        assertTrue(EmulatorDeviceSafetyGuard.isGuardedDeviceTask("installDebugAndroidTest"))
        assertTrue(EmulatorDeviceSafetyGuard.isGuardedDeviceTask("uninstallDebug"))
        assertTrue(EmulatorDeviceSafetyGuard.isGuardedDeviceTask("uninstallAll"))

        val adb = RecordingMockAdbRunner { AdbExecutionResult(0, "") }
        expectViolation(DeviceSafetyViolationCode.UNAPPROVED_DEVICE_TARGET) {
            EmulatorDeviceSafetyGuard.verifyOrThrow(
                taskName = "installDebug",
                allowEmulatorDeviceTarget = "false",
                approvedEmulatorSerial = "emulator-5554",
                androidSerialEnv = "emulator-5554",
                adbRunner = adb
            )
        }
        assertTrue(adb.recordedCommands.isEmpty())
    }

    // S07: JVM tests remain executable
    @Test
    fun s07_jvmUnitTestsAndManagedDeviceTasksAreNotBlocked() {
        assertFalse(EmulatorDeviceSafetyGuard.isGuardedDeviceTask("testDebugUnitTest"))
        assertFalse(EmulatorDeviceSafetyGuard.isGuardedDeviceTask("testReleaseUnitTest"))
        assertFalse(EmulatorDeviceSafetyGuard.isGuardedDeviceTask("compileDebugUnitTestKotlin"))
        assertFalse(EmulatorDeviceSafetyGuard.isGuardedDeviceTask("emulatorApi37DebugAndroidTest"))
    }

    // S08: Debug builds remain executable (and build.gradle.kts wires guard)
    @Test
    fun s08_debugBuildsAreNotBlockedAndBuildScriptWiresGuard() {
        assertFalse(EmulatorDeviceSafetyGuard.isGuardedDeviceTask("assembleDebug"))
        assertFalse(EmulatorDeviceSafetyGuard.isGuardedDeviceTask("compileDebugKotlin"))
        assertFalse(EmulatorDeviceSafetyGuard.isGuardedDeviceTask("packageDebug"))

        val projectRoot = findProjectRoot()
        val buildGradle = File(projectRoot, "app/build.gradle.kts").readText()
        assertTrue(buildGradle.contains("configureAppDeviceGuards"))
        assertTrue(buildGradle.contains("emulatorApi37"))
    }

    // S09: Emulator serial mismatch rejected
    @Test
    fun s09_emulatorSerialMismatchIsRejected() {
        val adb = RecordingMockAdbRunner { AdbExecutionResult(0, "") }
        expectViolation(DeviceSafetyViolationCode.SERIAL_MISMATCH) {
            EmulatorDeviceSafetyGuard.verifyOrThrow(
                taskName = "connectedDebugAndroidTest",
                allowEmulatorDeviceTarget = "true",
                approvedEmulatorSerial = "emulator-5554",
                androidSerialEnv = "emulator-5556",
                adbRunner = adb
            )
        }
        assertTrue(adb.recordedCommands.isEmpty())
    }

    // S10: ro.kernel.qemu != 1 rejected
    @Test
    fun s10_nonQemuKernelPropertyIsRejected() {
        val adb = RecordingMockAdbRunner { args ->
            when (args) {
                listOf("devices", "-l") -> AdbExecutionResult(
                    0,
                    "List of devices attached\nemulator-5554 device product:generic model:generic device:generic\n"
                )
                listOf("-s", "emulator-5554", "shell", "getprop", "ro.kernel.qemu") -> AdbExecutionResult(0, "0\n")
                listOf("-s", "emulator-5554", "shell", "getprop", "ro.product.model") -> AdbExecutionResult(0, "generic\n")
                listOf("-s", "emulator-5554", "shell", "getprop", "ro.product.device") -> AdbExecutionResult(0, "generic\n")
                else -> AdbExecutionResult(1, "unexpected")
            }
        }
        expectViolation(DeviceSafetyViolationCode.NOT_AN_EMULATOR) {
            EmulatorDeviceSafetyGuard.verifyOrThrow(
                taskName = "connectedDebugAndroidTest",
                allowEmulatorDeviceTarget = "true",
                approvedEmulatorSerial = "emulator-5554",
                androidSerialEnv = "emulator-5554",
                adbRunner = adb
            )
        }
    }

    // S11: Protected model token rejected
    @Test
    fun s11_protectedModelTokensAreRejectedOnDeviceLineAndProperties() {
        val adbOnModelProp = RecordingMockAdbRunner { args ->
            when (args) {
                listOf("devices", "-l") -> AdbExecutionResult(
                    0,
                    "List of devices attached\nemulator-5554 device product:x model:x device:x\n"
                )
                listOf("-s", "emulator-5554", "shell", "getprop", "ro.kernel.qemu") -> AdbExecutionResult(0, "1\n")
                listOf("-s", "emulator-5554", "shell", "getprop", "ro.product.model") -> AdbExecutionResult(0, "23043RP34G\n")
                listOf("-s", "emulator-5554", "shell", "getprop", "ro.product.device") -> AdbExecutionResult(0, "emu64xa\n")
                else -> AdbExecutionResult(1, "unexpected")
            }
        }
        expectViolation(DeviceSafetyViolationCode.PROTECTED_PHYSICAL_MODEL) {
            EmulatorDeviceSafetyGuard.verifyOrThrow(
                taskName = "connectedDebugAndroidTest",
                allowEmulatorDeviceTarget = "true",
                approvedEmulatorSerial = "emulator-5554",
                androidSerialEnv = "emulator-5554",
                adbRunner = adbOnModelProp
            )
        }
    }

    // S12: No implicit fallback to attached physical tablet
    @Test
    fun s12_noImplicitFallbackToAttachedTabletWhenEmulatorIsAbsent() {
        val adbOnlyTablet = RecordingMockAdbRunner { args ->
            if (args == listOf("devices", "-l")) {
                AdbExecutionResult(
                    0,
                    """
                    List of devices attached
                    adb-c6d4df-eVZs0h._adb-tls-connect._tcp device product:pipa_global model:23043RP34G device:pipa transport_id:92
                    """.trimIndent()
                )
            } else {
                AdbExecutionResult(1, "must never issue adb -s against absent emulator or tablet")
            }
        }
        expectViolation(DeviceSafetyViolationCode.MISSING_OR_OFFLINE_EMULATOR) {
            EmulatorDeviceSafetyGuard.verifyOrThrow(
                taskName = "connectedDebugAndroidTest",
                allowEmulatorDeviceTarget = "true",
                approvedEmulatorSerial = "emulator-5554",
                androidSerialEnv = "emulator-5554",
                adbRunner = adbOnlyTablet
            )
        }
        assertEquals(listOf(listOf("devices", "-l")), adbOnlyTablet.recordedCommands)
    }

    private fun findProjectRoot(): File {
        var dir = File(System.getProperty("user.dir") ?: ".").canonicalFile
        repeat(6) {
            if (File(dir, "app/build.gradle.kts").exists()) return dir
            dir = dir.parentFile ?: return@repeat
        }
        throw AssertionError("Could not locate project root from ${System.getProperty("user.dir")}")
    }
}
