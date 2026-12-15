/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.js

import org.jetbrains.amper.dependency.resolution.ResolutionScope
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.tasks.DownloadCompilerPluginsTask
import org.jetbrains.amper.tasks.ProjectTasksBuilder
import org.jetbrains.amper.tasks.ProjectTasksBuilder.Companion.getTaskOutputPath
import org.jetbrains.amper.tasks.ProvideEmbeddableKotlinCompilerTask
import org.jetbrains.amper.tasks.ResolveExternalDependenciesTask
import org.jetbrains.amper.tasks.getModuleDependencies
import org.jetbrains.amper.util.BuildType

fun ProjectTasksBuilder.setupJsTasks() {

    allModules()
        .alsoPlatforms(Platform.JS)
        .alsoTests()
        .withEach {
            val compileKLibTaskName = JsCompileKlibTask.Name(Compilation(module, platform, isTest))
            val leafFragment = module.leafFragments.single { it.platform == platform && it.isTest == isTest }
            val compilerPluginsTaskName = DownloadCompilerPluginsTask.Name(leafFragment)
            tasks.registerTask(
                task = JsCompileKlibTask(
                    module = module,
                    platform = platform,
                    taskOutputRoot = context.getTaskOutputPath(compileKLibTaskName),
                    incrementalCache = context.incrementalCache,
                    taskName = compileKLibTaskName,
                    tempRoot = context.projectTempRoot,
                    isTest = isTest,
                    processRunner = context.processRunner,
                    terminal = context.terminal,
                ),
                dependsOn = buildList {
                    add(compilerPluginsTaskName)
                    add(ProvideEmbeddableKotlinCompilerTask.Name(leafFragment.settings.kotlin.version))
                    add(ResolveExternalDependenciesTask.Name(Compilation(module, platform, isTest)))
                    moduleDependencies.getModuleDependencies(
                        isTest = isTest,
                        platform = platform,
                        dependencyReason = ResolutionScope.COMPILE,
                    ).forEach { dependsOn ->
                        add(JsCompileKlibTask.Name(Compilation(dependsOn, platform, isTest = false)))
                    }
                    if (isTest) {
                        // todo (AB) : Check if this is required for test KLib compilation
                        add(JsCompileKlibTask.Name(Compilation(module, platform, isTest = false)))
                    }
                },
            )

            if (needsLinkedExecutable(module, isTest)) {
                val linkAppTaskName = JsLinkTask.Name(Compilation(module, platform, isTest))
                tasks.registerTask(
                    task = JsLinkTask(
                        module = module,
                        platform = platform,
                        buildOutputRoot = context.buildOutputRoot,
                        incrementalCache = context.incrementalCache,
                        taskName = linkAppTaskName,
                        tempRoot = context.projectTempRoot,
                        isTest = isTest,
                        compileKLibTaskId = compileKLibTaskName.id,
                        processRunner = context.processRunner,
                        buildType = BuildType.Release,
                    ),
                    dependsOn = buildList {
                        add(compilerPluginsTaskName)
                        add(ProvideEmbeddableKotlinCompilerTask.Name(leafFragment.settings.kotlin.version))
                        add(compileKLibTaskName)
                        add(ResolveExternalDependenciesTask.Name(Compilation(module, platform, isTest)))
                        moduleDependencies.getModuleDependencies(
                            isTest = isTest,
                            platform = platform,
                            dependencyReason = ResolutionScope.RUNTIME,
                        ).forEach { dependsOn ->
                            add(JsCompileKlibTask.Name(Compilation(dependsOn, platform, isTest = false)))
                        }
                        if (isTest) {
                            add(JsCompileKlibTask.Name(Compilation(module, platform, isTest = false)))
                        }
                    }
                )
            }
        }
}

private fun needsLinkedExecutable(module: AmperModule, isTest: Boolean) =
    module.type.isApplication() || isTest
