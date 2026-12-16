/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.ios

import kotlinx.coroutines.delay
import org.apache.maven.artifact.versioning.ComparableVersion
import org.jetbrains.amper.ProcessRunner
import org.jetbrains.amper.cli.userReadableError
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.Task
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.events.sink.OperationEventSink
import org.jetbrains.amper.events.sink.operationEventScope
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.processes.output.ProcessOutputMode
import org.jetbrains.amper.tasks.MobileRunSettings
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.native.swiftpm.XcodebuildPlatform
import org.jetbrains.amper.util.BuildType
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.absolutePathString
import kotlin.time.Duration.Companion.seconds

class IosPrepareDeviceForRunTask internal constructor(
    override val taskName: Name,
    private val platform: Platform,
    private val runSettings: MobileRunSettings,
    private val buildType: BuildType,
    private val processRunner: ProcessRunner,
    private val buildSettingsResolution: XcodeBuildSettingsResolution,
    private val builtAppDependency: TaskDependency<IosBuildTask.Result>,
    private val platformDependency: TaskDependency<PrepareIOSPlatformTask.Result>,
    private val xcodeEnvironmentDependency: TaskDependency<XcodeEnvironmentTask.Result>,
    private val buildSettingsDependency: TaskDependency<ManageXCodeProjectTask.Result>?,
) : Task<IosPrepareDeviceForRunTask.Result> {
    override val executionPool: ExecutionPool
        get() = ExecutionPool.IoIntensive

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): Result = context(
        executionContext.eventSink,
        xcodeEnvironmentDependency.result.environment,
    ) {
        val builtApp = builtAppDependency.result

        if (!platform.isIosSimulator && !checkAppIsSigned(builtApp.appPath)) {
            userReadableError(
                "Running an unsigned app on a physical device (${platform.pretty}) is not possible. " +
                        "Please select a development team in the Xcode project editor (Signing & Capabilities) " +
                        "or use a simulator platform instead."
            )
        }

        val destinations = platformDependency.result
            .destinations
            .filter { it.error == null }  // Filter out unsupported destinations

        val bundleId = buildSettingsResolution.getResolver(buildType, buildSettingsDependency)
            .productBundleIdentifier

        val device = if (platform.isIosSimulator) {
            prepareSimulator(
                settingsResolver = buildSettingsResolution.getResolver(buildType, buildSettingsDependency),
                userProvidedDeviceId = runSettings.deviceId?.let(::XcodeDeviceId),
                processRunner = processRunner,
                destinations = destinations,
                platform = platform,
            ).also ensureBooted@ { (id, name) ->
                operationEventScope("Waiting for the iOS Simulator `$name` to boot") {
                    processRunner.ensureSimulatorBooted(
                        deviceId = id,
                        // Maybe move this to the `run` task as a separate operation?
                        forceShowWindow = true,
                    )
                }
            }
        } else {
            preparePhysicalDevice(destinations)
        }

        operationEventScope("Installing the app on '${device.name}`") {
            if (platform.isIosSimulator) {
                processRunner.installAppOnDevice(device.id, builtApp.appPath)
            } else {
                processRunner.installAppOnPhysicalDevice(device.id, builtApp.appPath)
            }
        }

        return Result(
            readyDeviceId = device.id,
            bundleId = bundleId,
        )
    }

    private fun preparePhysicalDevice(destinations: List<XcodeDestination>): XcodeDestination {
        val matchingDestinations = destinations.filter { it.platform == XcodebuildPlatform.iOS }

        runSettings.deviceId?.let { userProvidedDeviceId ->
            val userProvidedDeviceId = XcodeDeviceId(userProvidedDeviceId)
            val destination = matchingDestinations.find { destination -> destination.id == userProvidedDeviceId }
            if (destination == null) {
                userReadableError {
                    appendLine("No physical device with the ID `$userProvidedDeviceId` is found among " +
                            "known/supported destinations for this project.")
                    appendAvailableDestinations(matchingDestinations)
                }
            }
            return destination
        }

        // Pick any physical device
        return matchingDestinations.firstOrNull() ?: userReadableError {
            appendLine("No physical device is found among " +
                    "known/supported destinations for this project.")
            appendAvailableDestinations(matchingDestinations)
        }
    }

    private suspend fun checkAppIsSigned(appPath: Path): Boolean = processRunner.runProcess(
        workingDir = Path("."),
        command = ["codesign", "-v", appPath.absolutePathString()],
        outputMode = ProcessOutputMode.Discard,
    ).exitCode.value == 0

    class Result(
        val readyDeviceId: XcodeDeviceId,
        val bundleId: String,
    ) : TaskResult

    class Name(compilation: Compilation) : CompilationTaskName<Result>(
        compilation = compilation,
        internalName = "prepareIosDevice",
        operationMoniker = "preparing to run iOS app",
    )
}

context(_: OperationEventSink, _: XcodeEnvironment)
suspend fun prepareSimulator(
    processRunner: ProcessRunner,
    settingsResolver: XcodeBuildSettingsResolution.Resolver,
    userProvidedDeviceId: XcodeDeviceId?,
    destinations: List<XcodeDestination>,
    platform: Platform,
): XcodeDestination {
    val matchingDestinations = destinations.filter { it.platform == XcodebuildPlatform.`iOS Simulator` }

    if (userProvidedDeviceId != null) {
        val matchingDestination = matchingDestinations.find { it.id == userProvidedDeviceId }
        if (matchingDestination == null) {
            userReadableError {
                appendLine("Simulator with the ID `$userProvidedDeviceId` is not a " +
                        "known/supported destination for this project.")
                appendAvailableDestinations(matchingDestinations)
                appendLine("NOTE: Simulators may be created automatically, when no device ID is provided")
            }
        }
        return matchingDestination
    }

    val destinationsById = matchingDestinations.associateBy { it.id }
    processRunner.selectBestIosSimulator(
        // Only select from the matching destinations from the project
        preFilter = { id -> id in destinationsById },
    )?.let {
        return destinationsById.getValue(it)
    }

    return operationEventScope("Creating iOS Simulator") {
        val latestSupportedPlatformVersion = processRunner.latestSimulatorSdkVersion()
        val minimumSupportedTarget = settingsResolver.iphoneOsDeploymentTarget?.let(::ComparableVersion)
            ?: latestSupportedPlatformVersion
        if (latestSupportedPlatformVersion < minimumSupportedTarget) {
            userReadableError("The current Xcode version ${contextOf<XcodeEnvironment>().version.canonical} " +
                    "only supports Simulator runtimes up to ${latestSupportedPlatformVersion.canonical} " +
                    "and it doesn't support Simulator runtime ${minimumSupportedTarget.canonical} " +
                    "which is the minimum app requirement.\n" +
                    "Please lower the deployment target in the Xcode project settings or update Xcode.")
        }

        val latestAvailableRuntime = processRunner.latestAvailableRuntimeVersion()
        if (minimumSupportedTarget > latestAvailableRuntime) {
            // This path is now reachable in Xcode 27.0+
            // because it can now build things without the latest simulator platform downloaded.
            PrepareIOSPlatformTask.provisionIosPlatform()
            operationEventScope("Verifying the platform is ready") verify@ {
                repeat(5) {
                    if (processRunner.latestAvailableRuntimeVersion() > latestAvailableRuntime) return@verify
                    delay(1.seconds)
                }
                userReadableError("No valid iOS destination is detected after downloading the iOS platform.")
            }
        }
        processRunner.provisionLatestIPhoneSimulator(platform)
    }
}

private fun StringBuilder.appendAvailableDestinations(destinations: List<XcodeDestination>) {
    if (destinations.isEmpty()) {
        appendLine("No ready destinations is available for the module.")
    } else {
        appendLine("Available destinations:")
        destinations.forEach {
            append("  - ").append(it.name)
            if (it.platform != null) {
                append(" on ").append(it.platform.destination)
            }
            if (it.os != null) {
                append(" (${it.os.canonical})")
            }
            append(" | ID: ").append(it.id)
            appendLine()
        }
        // TODO: Add more info about unsupported destinations/non-destinations?
    }
}