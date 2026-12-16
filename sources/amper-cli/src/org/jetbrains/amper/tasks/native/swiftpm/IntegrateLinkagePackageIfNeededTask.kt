/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.native.swiftpm

import com.github.ajalt.mordant.terminal.Terminal
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.ModuleTaskName
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.tasks.EmptyTaskResult
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.artifacts.ArtifactTaskBase
import org.jetbrains.amper.tasks.ios.XcodeEnvironmentTask
import org.jetbrains.amper.tasks.ios.xcodeProjectPath

/**
 * This task runs only if the build happens under Xcode build
 */
class IntegrateLinkagePackageIfNeededTask internal constructor(
    val module: AmperModule,
    private val terminal: Terminal,
    private val xcodeEnvironmentDependency: TaskDependency<XcodeEnvironmentTask.Result>,
) : ArtifactTaskBase<EmptyTaskResult>() {
    override val taskName: Name = Name(module)

    override val executionPool: ExecutionPool
        get() = ExecutionPool.IoIntensive

    private val swiftPMDependenciesArtifact by swiftPMDependenciesArtifact(module)
    private val generatedPackage by generatedPackage<XcodeWiredSwiftPMImportPackage>(module)

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): EmptyTaskResult = context(
        xcodeEnvironmentDependency.result.environment,
    ) {
        checkAndIntegrateXcodeProjectWithSwiftPMPackageIfNeeded(
            swiftPMDependenciesArtifact,
            module.xcodeProjectPath,
            terminal
        )
        return EmptyTaskResult
    }

    class Name(module: AmperModule) : ModuleTaskName<EmptyTaskResult>(
        module = module,
        internalName = "integrateLinkagePackage",
        operationMoniker = "integrating Kotlin-managed SwiftPM project with Xcode",
    )
}
