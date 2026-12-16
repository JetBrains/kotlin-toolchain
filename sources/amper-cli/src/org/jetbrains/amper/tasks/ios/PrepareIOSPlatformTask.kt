/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.ios

import com.github.ajalt.mordant.terminal.Terminal
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.apache.maven.artifact.versioning.ComparableVersion
import org.jetbrains.amper.cli.userReadableError
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.ModuleTaskName
import org.jetbrains.amper.engine.Task
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.events.emitProgressUpdated
import org.jetbrains.amper.events.payload.ProgressState
import org.jetbrains.amper.events.sink.OperationEventSink
import org.jetbrains.amper.events.sink.operationEventScope
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.processes.output.ProcessOutputListener
import org.jetbrains.amper.processes.output.ProcessOutputMode
import org.jetbrains.amper.processes.runProcess
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.native.swiftpm.XcodebuildPlatform
import org.slf4j.LoggerFactory
import kotlin.io.path.Path
import kotlin.time.Duration.Companion.seconds

internal class PrepareIOSPlatformTask(
    override val taskName: Name,
    private val module: AmperModule,
    private val terminal: Terminal,
    private val xcodeEnvironmentDependency: TaskDependency<XcodeEnvironmentTask.Result>,
) : Task<PrepareIOSPlatformTask.Result> {
    override val executionPool: ExecutionPool
        get() = ExecutionPool.IoIntensive

    class Result(
        val destinations: List<XcodeDestination>,
    ) : TaskResult

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): Result = context(
        executionContext.eventSink,
        xcodeEnvironmentDependency.result.environment,
    ) {
        var destinations: List<XcodeDestination> = operationEventScope("Querying Xcode project destinations") {
            listXcodeDestinations(
                projectDir = module.xcodeProjectPath,
                schemeName = IosConventions.SCHEME_NAME,
            )
        }

        var missingAnyIosDevicePlaceholder = if (contextOf<XcodeEnvironment>().version < ComparableVersion("27.0")) {
            /*
             For Xcode versions < 27.0:
             If there is no latest (corresponding to the Xcode version) iOS Simulator platform installed,
             then destinations are reported like this:
             ```text
             Ineligible destinations for the "app" scheme:
                     { platform:iOS, id:dvtdevice-DVTiPhonePlaceholder-iphoneos:placeholder, name:Any iOS Device, error:iOS 26.5 is not installed. Please download and install the platform from Xcode > Settings > Components. }
             ```
             And no build is possible.
             So if this is the case, we need to ensure the platform is downloaded before we build anything.

             This behavior is fixed since 27.0, so this task doesn't really do anything besides listing destinations.
            */
            destinations.find { it.placeholderIosDeviceWithError() }
        } else null

        if (missingAnyIosDevicePlaceholder == null) {
            return Result(
                destinations = destinations.filterNot { it.isBuildOnly },
            )
        }

        logger.debug("Missing iOS platform signal: {}", missingAnyIosDevicePlaceholder)
        terminal.println("Missing iOS platform detected, downloading now (may take a while)")

        provisionIosPlatform()

        // The platform doesn't come online immediately;
        // so we wait and ensure the error disappeared from the destination list
        operationEventScope("Verifying the platform is ready") {
            var retryCount = 0
            do {
                destinations = listXcodeDestinations(
                    projectDir = module.xcodeProjectPath,
                    schemeName = IosConventions.SCHEME_NAME,
                )
                missingAnyIosDevicePlaceholder = destinations.find { it.placeholderIosDeviceWithError() }
                if (missingAnyIosDevicePlaceholder == null) {
                    break
                }
                if (retryCount++ > MAX_DESTINATION_RETRIES) {
                    userReadableError(
                        "No valid iOS destination is detected after downloading the iOS platform " +
                                "(${missingAnyIosDevicePlaceholder.error})"
                    )
                }
                delay(1.seconds)
            } while (true)
        }

        return Result(
            destinations = destinations.filterNot { it.isBuildOnly },
        )
    }

    companion object {
        /*
         Mutex is fine here because if multiple processes try to download the same thing simultaneously,
         they share the same internal download.
        */
        private val mutex = Mutex()
        private var downloaded = false

        private val logger = LoggerFactory.getLogger(javaClass)

        context(_: OperationEventSink, xcodeEnvironment: XcodeEnvironment)
        suspend fun provisionIosPlatform() = mutex.withLock {
            if (downloaded) {
                return@withLock
            }
            val preDownloadedImagePath = System.getenv("KTC_IOS_PLATFORM_IMAGE_PATH")
            val moniker: String
            val command = buildList {
                add(XCRUN_EXECUTABLE)
                add("xcodebuild")
                if (preDownloadedImagePath != null) {
                    add("-importPlatform")
                    add(preDownloadedImagePath)
                    moniker = "importing the platform image"
                } else {
                    add("-downloadPlatform")
                    add("iOS")
                    moniker = "downloading the platform image"
                }
            }
            val exit = operationEventScope(moniker) {
                runProcess(
                    workingDir = Path("."),
                    command = command,
                    configureEnvironment = { xcodeEnvironment.configureCommandEnvironment() },
                    outputMode = ProcessOutputMode.listen(object : ProcessOutputListener {
                        override fun onStdoutLine(line: String, pid: Long) {
                            val ratio = DownloadPercentRegex.find(line)?.let {
                                it.groupValues[1].replace(',', '.').toFloatOrNull()
                            }?.div(100f)
                            if (ratio != null) {
                                // TODO: we can probably try to parse the done/total size as well
                                //  and represent it as a proper download
                                emitProgressUpdated(ProgressState.Generic(ratio.coerceIn(0f, 1f)))
                            }
                        }
                        override fun onStderrLine(line: String, pid: Long) {
                            logger.error("[download:$pid] $line")
                        }
                    }),
                )
            }
            if (exit.exitCode.value != 0) {
                userReadableError("Unable to download iOS platform, see errors above")
            }
            downloaded = true
        }
    }

    class Name(module: AmperModule) : ModuleTaskName<Result>(
        module = module,
        internalName = "downloadIosPlatform",
        operationMoniker = "preparing iOS platform",
    )
}

private const val MAX_DESTINATION_RETRIES = 20

// NBSP is here as well because `-downloadPlatform` uses it in its output, and it's not included into `\s` in regex.
private val DownloadPercentRegex = """(\d+,\d+)[\u00A0\s]*?%""".toRegex()

private fun XcodeDestination.placeholderIosDeviceWithError() =
    platform == XcodebuildPlatform.iOS && error != null && isBuildOnly
