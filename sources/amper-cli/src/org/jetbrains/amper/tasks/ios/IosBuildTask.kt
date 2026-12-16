/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.ios

import com.github.ajalt.mordant.terminal.Terminal
import com.jetbrains.cidr.xcode.frameworks.buildSystem.BuildSettingNames
import org.jetbrains.amper.ProcessRunner
import org.jetbrains.amper.cli.userReadableError
import org.jetbrains.amper.core.AmperUserCacheRoot
import org.jetbrains.amper.engine.BuildTask
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.isDescendantOf
import org.jetbrains.amper.tasks.TaskOutputRoot
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.native.swiftpm.clangArch
import org.jetbrains.amper.tasks.native.swiftpm.xcodebuildPlatform
import org.jetbrains.amper.util.BuildType
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.div

class IosBuildTask internal constructor(
    override val platform: Platform,
    override val module: AmperModule,
    override val buildType: BuildType,
    private val taskOutputPath: TaskOutputRoot,
    override val taskName: Name,
    private val userCacheRoot: AmperUserCacheRoot,
    private val processRunner: ProcessRunner,
    private val terminal: Terminal,
    private val buildSettingsResolution: XcodeBuildSettingsResolution,
    private val preBuildDependency: TaskDependency<IosPreBuildTask.Result>,
    private val xcodeEnvironmentDependency: TaskDependency<XcodeEnvironmentTask.Result>,
    private val buildSettingsDependency: TaskDependency<ManageXCodeProjectTask.Result>?,
) : BuildTask<IosBuildTask.Result> {

    init {
        require(platform.isDescendantOf(Platform.IOS)) { "Invalid iOS platform: $platform" }
    }

    override val executionPool: ExecutionPool
        get() = ExecutionPool.CpuIntensive

    override val isTest: Boolean
        get() = false

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): Result = context(
        xcodeEnvironmentDependency.result.environment,
    ) {
        val prebuildResult = preBuildDependency.result
        val settings = buildSettingsResolution.getResolver(buildType, buildSettingsDependency)

        val workingDir = taskOutputPath.path.createDirectories()
        val dirs = XcodebuildDirs(workingDir)

        val xcodebuildArgs = buildList {
            addAll(xcodebuildCommonAppArgs(module, platform, buildType, dirs))
            addAll(xcodebuildBuildRootArgs(dirs))
            if (platform.isIosSimulator) {
                // Constrain built architectures to avoid universal simulator build
                this +="${BuildSettingNames.ARCHS}=${platform.clangArch}"
            }
            val hasTeamId = !settings.developmentTeam.isNullOrBlank()
            val isSigningDisabled = settings.codeSigningAllowed == "NO"
            if (!platform.isIosSimulator && !hasTeamId && !isSigningDisabled) {
                logger.warn("`DEVELOPMENT_TEAM` build setting is not detected in the Xcode project. " +
                        "Adding `CODE_SIGNING_ALLOWED=NO` to disable signing. " +
                        "You can still sign the app manually later.")
                this += "CODE_SIGNING_ALLOWED=NO"
            }
            this += "build"
        }

        val exitCode = runXcodebuild(
            module = module,
            command = xcodebuildArgs,
            workingDir = workingDir,
            prebuildResult = prebuildResult,
            userCacheRoot = userCacheRoot,
            terminal = terminal,
            processRunner = processRunner,
        )
        if (exitCode != 0) {
            userReadableError("xcodebuild invocation failed with exit code $exitCode, check the log above.")
        }

        return Result(
            appPath = dirs.symRootPath / "${buildType.name}-${platform.xcodebuildPlatform.sdk}" / "${settings.productName}.app",
        )
    }

    class Result(
        val appPath: Path,
    ) : TaskResult

    class Name(compilation: Compilation) : CompilationTaskName<Result>(
        compilation = compilation,
        internalName = "buildIosApp",
        operationMoniker = "building iOS app",
    )

    private val logger = LoggerFactory.getLogger(javaClass)
}

const val XCBEAUTIFY_VERSION = "3.2.1"
