/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.wasm

import com.github.ajalt.mordant.terminal.Terminal
import org.jetbrains.amper.ProcessRunner
import org.jetbrains.amper.cli.context.AmperBuildOutputRoot
import org.jetbrains.amper.cli.context.AmperProjectTempRoot
import org.jetbrains.amper.dependency.resolution.ResolutionScope
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.kotlinVersion
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.tasks.DownloadCompilerPluginsTask
import org.jetbrains.amper.tasks.ProjectTasksBuilder
import org.jetbrains.amper.tasks.ProjectTasksBuilder.Companion.getTaskOutputPath
import org.jetbrains.amper.tasks.ProvideEmbeddableKotlinCompilerTask
import org.jetbrains.amper.tasks.ResolveExternalDependenciesTask
import org.jetbrains.amper.tasks.TaskOutputRoot
import org.jetbrains.amper.tasks.getModuleDependencies
import org.jetbrains.amper.tasks.web.WebCompileKlibTask
import org.jetbrains.amper.tasks.web.WebLinkTask
import org.jetbrains.amper.util.BuildType

internal fun <
        C : CompilationTaskName<WebCompileKlibTask.Result>,
        L : CompilationTaskName<WebLinkTask.Result>,
        > ProjectTasksBuilder.setupWasmTasks(
    platform: Platform,
    compileTaskName: (Compilation) -> C,
    linkTaskName: (Compilation) -> L,
    createCompileTask: (
        module: AmperModule,
        platform: Platform,
        taskOutputRoot: TaskOutputRoot,
        incrementalCache: IncrementalCache,
        taskName: C,
        tempRoot: AmperProjectTempRoot,
        isTest: Boolean,
        processRunner: ProcessRunner,
        terminal: Terminal,
        externalDependencies: TaskDependency<ResolveExternalDependenciesTask.Result>,
        compileDependencies: List<TaskDependency<WebCompileKlibTask.Result>>,
        compilerDependency: TaskDependency<ProvideEmbeddableKotlinCompilerTask.Result>,
        compilerPluginsDependency: TaskDependency<DownloadCompilerPluginsTask.Result>,
    ) -> WebCompileKlibTask,
    createLinkTask: (
        module: AmperModule,
        platform: Platform,
        buildOutputRoot: AmperBuildOutputRoot,
        incrementalCache: IncrementalCache,
        taskName: L,
        tempRoot: AmperProjectTempRoot,
        isTest: Boolean,
        compileKLib: TaskDependency<WebCompileKlibTask.Result>,
        externalDependencies: TaskDependency<ResolveExternalDependenciesTask.Result>,
        compileDependencies: List<TaskDependency<WebCompileKlibTask.Result>>,
        compilerDependency: TaskDependency<ProvideEmbeddableKotlinCompilerTask.Result>,
        compilerPluginsDependency: TaskDependency<DownloadCompilerPluginsTask.Result>,
        processRunner: ProcessRunner,
        buildType: BuildType,
    ) -> WebLinkTask,
) {
    allModules()
        .alsoPlatforms(platform)
        .alsoTests()
        .withEach {
            val compileKLibTaskName = compileTaskName(Compilation(module, platform, isTest))
            tasks.registerTask {
                createCompileTask(
                    module,
                    platform,
                    context.getTaskOutputPath(compileKLibTaskName),
                    context.incrementalCache,
                    compileKLibTaskName,
                    context.projectTempRoot,
                    isTest,
                    context.processRunner,
                    context.terminal,
                    /*externalDependencies=*/dependOn(ResolveExternalDependenciesTask.Name(Compilation(module, platform, isTest))),
                    /*compileDependencies=*/buildList {
                        moduleDependencies.getModuleDependencies(
                            isTest = isTest,
                            platform = platform,
                            dependencyReason = ResolutionScope.COMPILE,
                        ).forEach { dependsOn ->
                            add(dependOn(compileTaskName(Compilation(dependsOn, platform, isTest = false))))
                        }
                        if (isTest) {
                            // todo (AB) : Check if this is required for test KLib compilation
                            add(dependOn(compileTaskName(Compilation(module, platform, isTest = false))))
                        }
                    },
                    /*compilerDependency=*/dependOn(ProvideEmbeddableKotlinCompilerTask.Name(module.kotlinVersion)),
                    /*compilerPluginsDependency=*/dependOn(DownloadCompilerPluginsTask.Name(
                        module.leafFragments.single { it.platform == platform && it.isTest == isTest }
                    )),
                )
            }
        }

    allModules()
        .alsoPlatforms(platform)
        .alsoTests()
        .alsoBuildTypes()
        .withEach {
            if (needsLinkedExecutable(module, isTest)) {
                tasks.registerTask {
                    createLinkTask(
                        module,
                        platform,
                        context.buildOutputRoot,
                        context.incrementalCache,
                        linkTaskName(Compilation(module, platform, isTest, buildType)),
                        context.projectTempRoot,
                        isTest,
                        /*compileKLib=*/dependOn(compileTaskName(Compilation(module, platform, isTest))),
                        /*externalDependencies=*/dependOn(ResolveExternalDependenciesTask.Name(Compilation(module, platform, isTest))),
                        /*compileDependencies=*/buildList {
                            moduleDependencies.getModuleDependencies(
                                isTest = isTest,
                                platform = platform,
                                dependencyReason = ResolutionScope.RUNTIME,
                            ).forEach { dependsOn ->
                                add(dependOn(compileTaskName(Compilation(dependsOn, platform, isTest = false))))
                            }
                            if (isTest) {
                                add(dependOn(compileTaskName(Compilation(module, platform, isTest = false))))
                            }
                        },
                        /*compilerDependency=*/dependOn(ProvideEmbeddableKotlinCompilerTask.Name(module.kotlinVersion)),
                        /*compilerPluginsDependency=*/dependOn(DownloadCompilerPluginsTask.Name(
                            module.leafFragments.single { it.platform == platform && it.isTest == isTest }
                        )),
                        context.processRunner,
                        buildType,
                    )
                }
            }
        }
}

internal fun needsLinkedExecutable(module: AmperModule, isTest: Boolean) =
    module.type.isApplication() || isTest