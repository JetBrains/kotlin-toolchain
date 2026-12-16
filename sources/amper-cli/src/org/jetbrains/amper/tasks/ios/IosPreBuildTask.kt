/*
 * Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.ios

import kotlinx.serialization.Serializable
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.serialization.paths.SerializablePath
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.artifacts.ArtifactTaskBase
import org.jetbrains.amper.tasks.native.NativeLinkTask
import org.jetbrains.amper.tasks.native.swiftpm.XcodeWiredSwiftPMImportPackage
import org.jetbrains.amper.tasks.native.swiftpm.generatedPackage

class IosPreBuildTask internal constructor(
    module: AmperModule,
    override val taskName: Name,
    private val composeResourcesDependency: TaskDependency<IosComposeResourcesTask.Result>,
    private val frameworkDependency: TaskDependency<NativeLinkTask.Result>,
) : ArtifactTaskBase<IosPreBuildTask.Result>() {
    override val executionPool: ExecutionPool
        get() = ExecutionPool.IoIntensive

    private val generatedPackage by generatedPackage<XcodeWiredSwiftPMImportPackage>(module)

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): Result {
        val frameworkPath = checkNotNull(
            frameworkDependency.result.linkedBinary
        ) { "Framework must always be linked" }

        val composeResourcesPath = composeResourcesDependency.result.composeResourcesDirectory

        return Result(
            appFrameworkPath = frameworkPath,
            composeResourcesDirectoryPath = composeResourcesPath,
        )
    }

    @Serializable
    class Result(
        val appFrameworkPath: SerializablePath,
        val composeResourcesDirectoryPath: SerializablePath?,
    ) : TaskResult {
        companion object {
            /**
             * If set, signals the integration command that there is a super Amper call and all the necessary tasks have
             * been run.
             */
            const val ENV_JSON_NAME = "AMPER_XCI_INFO_JSON"
        }
    }

    class Name(compilation: Compilation) : CompilationTaskName<Result>(
        compilation = compilation,
        internalName = "preBuildIosApp",
        operationMoniker = "preparing for xcodebuild",
    )
}