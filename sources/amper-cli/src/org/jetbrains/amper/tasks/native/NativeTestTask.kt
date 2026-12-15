/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.native

import org.jetbrains.amper.ProcessRunner
import org.jetbrains.amper.cli.logging.infoNoConsole
import org.jetbrains.amper.cli.telemetry.setAmperModule
import org.jetbrains.amper.cli.userReadableError
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.TestTask
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.processes.output.ProcessOutputMode
import org.jetbrains.amper.tasks.EmptyTaskResult
import org.jetbrains.amper.tasks.NativeTestRunSettings
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.artifacts.ArtifactTaskBase
import org.jetbrains.amper.tasks.native.swiftpm.parsedLdCallArtifact
import org.jetbrains.amper.teamcity.events.TeamCityMessageProcessor
import org.jetbrains.amper.telemetry.setListAttribute
import org.jetbrains.amper.telemetry.spanBuilder
import org.jetbrains.amper.telemetry.use
import org.jetbrains.amper.test.tagFiltersWouldMatchUntaggedTests
import org.jetbrains.amper.util.BuildType
import org.slf4j.LoggerFactory
import kotlin.io.path.pathString

class NativeTestTask(
    override val module: AmperModule,
    private val runSettings: NativeTestRunSettings,
    override val platform: Platform,
    override val buildType: BuildType,
    private val processRunner: ProcessRunner,
) : ArtifactTaskBase<EmptyTaskResult>(), TestTask<EmptyTaskResult> {
    override val taskName: Name = Name(Compilation(module, platform, isTest = false, buildType))


    // For macOS
    private val swiftPMImportParsedLdCall by parsedLdCallArtifact(
        module = module,
        platform = platform,
    )

    private val logger = LoggerFactory.getLogger(javaClass)

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): EmptyTaskResult {
        if (!runSettings.testFilters.tagFiltersWouldMatchUntaggedTests()) {
            logger.debug("Skipping tests of module '${module.userReadableName}' for platform '${platform.pretty}' " +
                    "because Kotlin/Native tests are all untagged, and the given tag filters exclude untagged tests")
            return EmptyTaskResult
        }

        val compileTaskResult = dependenciesResult.filterIsInstance<NativeLinkTask.Result>().singleOrNull()
            ?: error("Could not find a single compile task in dependencies of $taskName")

        val executable = compileTaskResult.linkedBinary
        if (executable == null) {
            logger.debug("No test binary was found for ${platform.pretty}, skipping test run")
            return EmptyTaskResult
        }

        val command = buildList {
            add(executable.pathString)
            addAll(runSettings.toNativeTestExecutableArgs())
        }

        return spanBuilder("native-test")
            .setAmperModule(module)
            .setAttribute("executable", command.first())
            .setListAttribute("args", command.drop(1))
            .use { span ->
                logger.infoNoConsole("Testing module '${module.userReadableName}' for platform '${platform.pretty}'...")

                val workingDir = module.source.moduleDir

                val swiftPMSearchPaths = swiftPMImportParsedLdCall?.parsedLdCall?.dyldEnvSearchPaths(
                    isSimctlCall = false
                ) ?: emptyMap()

                val result = processRunner.runProcess(
                    workingDir = workingDir,
                    command = command,
                    span = span,
                    configureEnvironment = { putAll(swiftPMSearchPaths) },
                    outputMode = ProcessOutputMode.listen(StructuredNativeTestProcessOutputListener(
                        teamCityMessageProcessor = TeamCityMessageProcessor(executionContext.eventSink),
                    )),
                )
                if (result.exitCode.value != 0) {
                    userReadableError("Kotlin/Native $platform tests failed for module '${module.userReadableName}' with exit code ${result.exitCode} (see errors above)")
                }

                EmptyTaskResult
            }
    }

    class Name(compilation: Compilation) : CompilationTaskName<EmptyTaskResult>(
        compilation = compilation,
        internalName = "test",
        operationMoniker = "running unit tests",
    )
}
