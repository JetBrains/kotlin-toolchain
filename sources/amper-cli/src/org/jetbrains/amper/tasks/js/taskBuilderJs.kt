/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.js

import org.jetbrains.amper.dependency.resolution.ResolutionScope
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.tasks.CommonFragmentTaskType
import org.jetbrains.amper.tasks.CommonTaskType
import org.jetbrains.amper.tasks.LinkTaskType
import org.jetbrains.amper.tasks.ProjectTasksBuilder
import org.jetbrains.amper.tasks.ProjectTasksBuilder.Companion.getTaskOutputPath
import org.jetbrains.amper.tasks.getModuleDependencies
import org.jetbrains.amper.tasks.getTaskName
import org.jetbrains.amper.tasks.kotlinCompilerEmbeddableProvisionTaskName
import org.jetbrains.amper.util.BuildType

fun ProjectTasksBuilder.setupJsTasks() {

    allModules()
        .alsoPlatforms(Platform.JS)
        .alsoTests()
        .withEach {
            val compileKLibTaskName = CommonTaskType.Compile.getTaskName(module, platform, isTest)
            val leafFragment = module.leafFragments.single { it.platform == platform && it.isTest == isTest }
            val compilerPluginsTaskName = CommonFragmentTaskType.DownloadCompilerPlugins.getTaskName(leafFragment)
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
                    add(kotlinCompilerEmbeddableProvisionTaskName(leafFragment.settings.kotlin.version))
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

            if (needsLinkedExecutable(module, isTest)) {
                val linkAppTaskName = LinkTaskType.getTaskName(module, platform, isTest)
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
                        add(kotlinCompilerEmbeddableProvisionTaskName(leafFragment.settings.kotlin.version))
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

private fun needsLinkedExecutable(module: AmperModule, isTest: Boolean) =
    module.type.isApplication() || isTest
