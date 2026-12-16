package com.siam.devicesafety.gradle

import com.siam.devicesafety.core.EmulatorDeviceSafetyGuard
import org.gradle.api.GradleException
import org.gradle.api.Project

object GradleDeviceSafetySupport {
    fun configureAppDeviceGuards(project: Project) {
        val sdkDirEnv = project.providers.environmentVariable("ANDROID_SDK_ROOT").orNull
            ?: project.providers.environmentVariable("ANDROID_HOME").orNull
        val adbCmd = EmulatorDeviceSafetyGuard.resolveAdbCommand(project.rootDir, sdkDirEnv)
        val allowFlag = project.providers.gradleProperty("allowEmulatorDeviceTarget").orNull
        val approvedSerial = project.providers.gradleProperty("approvedEmulatorSerial").orNull
        val envSerial = project.providers.environmentVariable("ANDROID_SERIAL").orNull

        project.tasks.matching { task ->
            EmulatorDeviceSafetyGuard.isGuardedDeviceTask(task.name)
        }.configureEach {
            val taskName = name
            doFirst {
                try {
                    EmulatorDeviceSafetyGuard.verifyOrThrow(
                        taskName = taskName,
                        allowEmulatorDeviceTarget = allowFlag,
                        approvedEmulatorSerial = approvedSerial,
                        androidSerialEnv = envSerial,
                        adbRunner = EmulatorDeviceSafetyGuard.processAdbRunner(adbCmd)
                    )
                } catch (ex: Exception) {
                    throw GradleException(ex.message ?: "DEVICE SAFETY GUARD failed for '$taskName'", ex)
                }
            }
        }
    }
}
