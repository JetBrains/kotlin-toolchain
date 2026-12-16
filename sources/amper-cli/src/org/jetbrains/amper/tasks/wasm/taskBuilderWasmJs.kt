/*
 * Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.wasm

import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.dr.resolver.ModuleDependencies
import org.jetbrains.amper.nodejs.NodeJsProvider
import org.jetbrains.amper.pnpm.PnpmProvider
import org.jetbrains.amper.tasks.ProjectTasksBuilder
import org.jetbrains.amper.tasks.ProjectTasksBuilder.Companion.getTaskOutputPath
import org.jetbrains.amper.tasks.ResolveExternalDependenciesTask
import org.jetbrains.amper.tasks.web.NpmInstallTask

fun ProjectTasksBuilder.setupWasmJsTasks(moduleDependenciesMap: Map<AmperModule, ModuleDependencies>) {
    setupWasmTasks(
        Platform.WASM_JS,
        WasmJsCompileKlibTask::Name,
        WasmJsLinkTask::Name,
        ::WasmJsCompileKlibTask,
        ::WasmJsLinkTask,
    )

    allModules()
        .alsoPlatforms(Platform.WASM_JS)
        .alsoTests()
        .withEach {
            val npmInstallTaskName = NpmInstallTask.Name(Compilation(module, platform, isTest))
            tasks.registerTask {
                NpmInstallTask(
                    module = module,
                    platform = platform,
                    taskOutputPath = context.getTaskOutputPath(npmInstallTaskName),
                    taskName = npmInstallTaskName,
                    processRunner = context.processRunner,
                    incrementalCache = context.incrementalCache,
                    nodeJsProvider = NodeJsProvider(
                        context.userCacheRoot,
                        context.openTelemetry,
                    ),
                    pnpmProvider = PnpmProvider(
                        context.userCacheRoot,
                        context.openTelemetry,
                    ),
                    externalDependencies = dependOn(ResolveExternalDependenciesTask.Name(Compilation(module, platform, isTest))),
                )
            }
        }

    allModules()
        .alsoPlatforms(Platform.WASM_JS)
        .alsoBuildTypes()
        .filter { needsLinkedExecutable(it.module, isTest = false) }
        .withEach {
            val buildAppTaskName = WasmJsBuildTask.Name(Compilation(module, platform, isTest, buildType))
            tasks.registerTask {
                WasmJsBuildTask(
                    platform = platform,
                    module = module,
                    buildType = buildType,
                    taskOutputPath = context.getTaskOutputPath(buildAppTaskName),
                    taskName = buildAppTaskName,
                    tempRoot = context.projectTempRoot,
                    incrementalCache = context.incrementalCache,
                    userCacheRoot = context.userCacheRoot,
                    moduleDependencies = moduleDependenciesMap.getValue(module),
                    externalDependencies = dependOn(ResolveExternalDependenciesTask.Name(Compilation(module, platform, isTest))),
                    linkedExecutable = dependOn(WasmJsLinkTask.Name(Compilation(module, platform, isTest, buildType))),
                    npmInstall = dependOn(NpmInstallTask.Name(Compilation(module, platform, isTest))),
                )
            }

            tasks.registerTask {
                BrowserRunTask(
                    taskName = BrowserRunTask.Name(Compilation(module, platform, isTest = false, buildType)),
                    platform = platform,
                    buildType = buildType,
                    module = module,
                    runSettings = runSettings,
                    builtAppDependency = dependOn(buildAppTaskName),
                )
            }
        }

    allModules()
        .alsoPlatforms(Platform.WASM_JS)
        .alsoBuildTypes()
        .withEach {
            val npmInstallTask = NpmInstallTask.Name(Compilation(module, platform, isTest = true))

            val buildAppTaskName = WasmJsBuildTestTask.Name(Compilation(module, platform, isTest = true, buildType))
            tasks.registerTask {
                val linkedExecutable = dependOn(WasmJsLinkTask.Name(Compilation(module, platform, isTest = true, buildType)))
                val externalDependencies = dependOn(ResolveExternalDependenciesTask.Name(Compilation(module, platform, isTest = true)))
                val npmInstall = dependOn(npmInstallTask)
                WasmJsBuildTestTask(
                    platform = platform,
                    module = module,
                    buildType = buildType,
                    taskOutputPath = context.getTaskOutputPath(buildAppTaskName),
                    taskName = buildAppTaskName,
                    tempRoot = context.projectTempRoot,
                    incrementalCache = context.incrementalCache,
                    userCacheRoot = context.userCacheRoot,
                    moduleDependencies = moduleDependenciesMap.getValue(module),
                    externalDependencies = externalDependencies,
                    linkedExecutable = linkedExecutable,
                    npmInstall = npmInstall,
                )
            }

            val testTaskName = BrowserTestTask.Name(Compilation(module, platform, isTest = false, buildType))
            tasks.registerTask {
                val builtApp = dependOn(buildAppTaskName)
                val npmInstallDependency = dependOn(npmInstallTask)
                BrowserTestTask(
                    taskName = testTaskName,
                    platform = platform,
                    buildType = buildType,
                    module = module,
                    processRunner = context.processRunner,
                    runSettings = runSettings,
                    nodeJsProvider = NodeJsProvider(
                        context.userCacheRoot,
                        context.openTelemetry,
                    ),
                    pnpmProvider = PnpmProvider(
                        context.userCacheRoot,
                        context.openTelemetry,
                    ),
                    taskOutputPath = context.getTaskOutputPath(testTaskName),
                    builtAppDependency = builtApp,
                    npmInstallDependency = npmInstallDependency,
                )
            }

        }
}
