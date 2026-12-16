/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.ios

import org.jetbrains.amper.ProcessRunner
import org.jetbrains.amper.cli.telemetry.setProcessResultAttributes
import org.jetbrains.amper.cli.userReadableError
import org.jetbrains.amper.concurrency.StripedMutex
import org.jetbrains.amper.concurrency.withLock
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.TestTask
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.processes.output.ProcessOutputMode
import org.jetbrains.amper.tasks.EmptyTaskResult
import org.jetbrains.amper.tasks.NativeTestRunSettings
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.artifacts.ArtifactTaskBase
import org.jetbrains.amper.tasks.native.NativeLinkTask
import org.jetbrains.amper.tasks.native.StructuredNativeTestProcessOutputListener
import org.jetbrains.amper.tasks.native.swiftpm.parsedLdCallArtifact
import org.jetbrains.amper.tasks.native.toNativeTestExecutableArgs
import org.jetbrains.amper.teamcity.events.TeamCityMessageProcessor
import org.jetbrains.amper.telemetry.setListAttribute
import org.jetbrains.amper.telemetry.spanBuilder
import org.jetbrains.amper.telemetry.use
import org.jetbrains.amper.test.tagFiltersWouldMatchUntaggedTests
import org.jetbrains.amper.util.BuildType
import org.slf4j.LoggerFactory
import kotlin.io.path.absolutePathString

internal class IosKotlinTestTask(
    override val taskName: Name,
    override val module: AmperModule,
    private val runSettings: NativeTestRunSettings,
    override val platform: Platform,
    override val buildType: BuildType,
    private val processRunner: ProcessRunner,
    private val linkedTestBinaryDependency: TaskDependency<NativeLinkTask.Result>,
    private val xcodeEnvironmentDependency: TaskDependency<XcodeEnvironmentTask.Result>,
) : ArtifactTaskBase<EmptyTaskResult>(), TestTask<EmptyTaskResult> {

    private val swiftPMImportParsedLdCall by parsedLdCallArtifact(
        module = module,
        platform = platform,
    )

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): EmptyTaskResult = context(
        xcodeEnvironmentDependency.result.environment,
    ) {
        if (!runSettings.testFilters.tagFiltersWouldMatchUntaggedTests()) {
            logger.debug("Skipping tests of module '${module.userReadableName}' for platform '${platform.pretty}' " +
                    "because Kotlin/Native tests are all untagged, and the given tag filters exclude untagged tests")
            return EmptyTaskResult
        }

        val compileTaskResult = linkedTestBinaryDependency.result
        val workingDir = module.source.moduleDir
        val executable = compileTaskResult.linkedBinary
        if (executable == null) {
            logger.debug("No test binary was found for ${platform.pretty}, skipping test run")
            return EmptyTaskResult
        }
        // FIXME: Introduce a build-service-like thing that manages the simulator
        //  including the new provisioning logic if there are no simulators available.
        val chosenDevice = processRunner.selectBestIosSimulator() ?: error("No available device")

        DeviceLock.withLock(hash = chosenDevice.value.hashCode()) {
            val spawnTestsCommand = listOf(
                XCRUN_EXECUTABLE,
                "simctl",
                "spawn",
                chosenDevice.value,
                executable.absolutePathString(),
                "--",
            ) + runSettings.toNativeTestExecutableArgs()

            return spanBuilder("ios-kotlin-test")
                .setAttribute("executable", spawnTestsCommand.first())
                .setListAttribute("args", spawnTestsCommand.drop(1))
                .use { span ->
                    processRunner.ensureSimulatorBooted(chosenDevice, failIfAlreadyBooted = false)

                    val swiftPMSearchPaths = swiftPMImportParsedLdCall?.parsedLdCall?.dyldEnvSearchPaths(
                        isSimctlCall = true
                    ) ?: emptyMap()

                    val result = processRunner.runProcess(
                        workingDir = workingDir,
                        command = spawnTestsCommand,
                        span = span,
                        configureEnvironment = {
                            contextOf<XcodeEnvironment>().configureCommandEnvironment()
                            putAll(swiftPMSearchPaths)
                        },
                        outputMode = ProcessOutputMode.listen(StructuredNativeTestProcessOutputListener(
                            teamCityMessageProcessor = TeamCityMessageProcessor(executionContext.eventSink),
                        )),
                    )
                    span.setProcessResultAttributes(result)
                    if (result.exitCode.value != 0) {
                        userReadableError(
                            "Kotlin/Native $platform tests failed for module " +
                                    "'${module.userReadableName}' with exit code ${result.exitCode} (see errors above)"
                        )
                    }
                    processRunner.shutdownDevice(chosenDevice)
                    EmptyTaskResult
                }
        }
    }

    private companion object {
        // Need to lock the device to avoid racy situations
        // when a parallel task shuts the simulator down while we still use it.
        val DeviceLock = StripedMutex()
    }

    private val logger = LoggerFactory.getLogger(javaClass)

    class Name(compilation: Compilation) : CompilationTaskName<EmptyTaskResult>(
        compilation = compilation,
        internalName = "test",
        operationMoniker = "running unit tests",
    )
}
