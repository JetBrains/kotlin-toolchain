/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.wasm

import com.github.ajalt.mordant.terminal.Terminal
import org.jetbrains.amper.ProcessRunner
import org.jetbrains.amper.cli.context.AmperBuildOutputRoot
import org.jetbrains.amper.cli.context.AmperProjectTempRoot
import org.jetbrains.amper.dependency.resolution.ResolutionScope
import org.jetbrains.amper.engine.TaskName
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.TaskId
import org.jetbrains.amper.frontend.kotlinVersion
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.tasks.CommonFragmentTaskType
import org.jetbrains.amper.tasks.CommonTaskType
import org.jetbrains.amper.tasks.LinkTaskType
import org.jetbrains.amper.tasks.ProjectTasksBuilder
import org.jetbrains.amper.tasks.ProjectTasksBuilder.Companion.getTaskOutputPath
import org.jetbrains.amper.tasks.TaskOutputRoot
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.getModuleDependencies
import org.jetbrains.amper.tasks.getTaskName
import org.jetbrains.amper.tasks.kotlinCompilerEmbeddableProvisionTaskName
import org.jetbrains.amper.tasks.web.WebCompileKlibTask
import org.jetbrains.amper.tasks.web.WebLinkTask
import org.jetbrains.amper.util.BuildType

internal fun ProjectTasksBuilder.setupWasmTasks(
    platform: Platform,
    createCompileTask: (
        module: AmperModule,
        platform: Platform,
        taskOutputRoot: TaskOutputRoot,
        incrementalCache: IncrementalCache,
        taskName: TaskName<TaskResult>,
        tempRoot: AmperProjectTempRoot,
        isTest: Boolean,
        processRunner: ProcessRunner,
        terminal: Terminal,
    ) -> WebCompileKlibTask,
    createLinkTask: (
        module: AmperModule,
        platform: Platform,
        buildOutputRoot: AmperBuildOutputRoot,
        incrementalCache: IncrementalCache,
        taskName: TaskName<TaskResult>,
        tempRoot: AmperProjectTempRoot,
        isTest: Boolean,
        compileKLibTaskId: TaskId,
        processRunner: ProcessRunner,
        buildType: BuildType,
    ) -> WebLinkTask,
) {
    allModules()
        .alsoPlatforms(platform)
        .alsoTests()
        .withEach {
            val compileKLibTaskName = CommonTaskType.Compile.getTaskName(module, platform, isTest)
            tasks.registerTask(
                task = createCompileTask(
                    module,
                    platform,
                    context.getTaskOutputPath(compileKLibTaskName),
                    context.incrementalCache,
                    compileKLibTaskName,
                    context.projectTempRoot,
                    isTest,
                    context.processRunner,
                    context.terminal,
                ),
                dependsOn = buildList {
                    add(CommonFragmentTaskType.DownloadCompilerPlugins.getTaskName(
                        module.leafFragments.single { it.platform == platform && it.isTest == isTest }
                    ))
                    add(kotlinCompilerEmbeddableProvisionTaskName(module.kotlinVersion))
                    add(CommonTaskType.Dependencies.getTaskName(module, platform, isTest))
                    moduleDependencies.getModuleDependencies(
                        isTest = isTest,
                        platform = platform,
                        dependencyReason = ResolutionScope.COMPILE,
                    ).forEach { dependsOn ->
                        add(CommonTaskType.Compile.getTaskName(dependsOn, platform, isTest = false))
                    }
                    if (isTest) {
                        // todo (AB) : Check if this is required for test KLib compilation
                        add(CommonTaskType.Compile.getTaskName(module, platform, isTest = false))
                    }
                },
            )
        }

    allModules()
        .alsoPlatforms(platform)
        .alsoTests()
        .alsoBuildTypes()
        .withEach {
            if (needsLinkedExecutable(module, isTest)) {
                val compileKLibTaskName = CommonTaskType.Compile.getTaskName(module, platform, isTest)

                val linkAppTaskName = LinkTaskType.getTaskName(module, platform, isTest, buildType)
                tasks.registerTask(
                    task = createLinkTask(
                        module,
                        platform,
                        context.buildOutputRoot,
                        context.incrementalCache,
                        linkAppTaskName,
                        context.projectTempRoot,
                        isTest,
                        compileKLibTaskName.id,
                        context.processRunner,
                        buildType,
                    ),
                    dependsOn = buildList {
                        add(CommonFragmentTaskType.DownloadCompilerPlugins.getTaskName(
                            module.leafFragments.single { it.platform == platform && it.isTest == isTest }
                        ))
                        add(kotlinCompilerEmbeddableProvisionTaskName(module.kotlinVersion))
                        add(compileKLibTaskName)
                        add(CommonTaskType.Dependencies.getTaskName(module, platform, isTest))
                        moduleDependencies.getModuleDependencies(
                            isTest = isTest,
                            platform = platform,
                            dependencyReason = ResolutionScope.RUNTIME,
                        ).forEach { dependsOn ->
                            add(CommonTaskType.Compile.getTaskName(dependsOn, platform, isTest = false))
                        }
                        if (isTest) {
                            add(CommonTaskType.Compile.getTaskName(module, platform, isTest = false))
                        }
                    }
                )
            }
        }
}

internal fun needsLinkedExecutable(module: AmperModule, isTest: Boolean) =
    module.type.isApplication() || isTest