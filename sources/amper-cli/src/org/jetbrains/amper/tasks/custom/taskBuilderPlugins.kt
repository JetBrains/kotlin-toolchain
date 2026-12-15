/*
 * Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.custom

import org.jetbrains.amper.dependency.resolution.ResolutionScope
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.TaskName
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.dr.resolver.ModuleDependencies
import org.jetbrains.amper.frontend.fragmentsTargeting
import org.jetbrains.amper.frontend.plugins.generated.ShadowCompilationArtifactKind
import org.jetbrains.amper.frontend.plugins.generated.ShadowResolutionScope
import org.jetbrains.amper.frontend.plugins.generated.ShadowSourcesKind
import org.jetbrains.amper.tasks.ProjectTasksBuilder
import org.jetbrains.amper.tasks.getModuleDependencies
import org.jetbrains.amper.tasks.jvm.JvmClassesJarTask
import org.jetbrains.amper.tasks.jvm.JvmMergedClassesTask
import org.jetbrains.amper.tasks.jvm.JvmRuntimeClasspathTask

fun ProjectTasksBuilder.setupTasksFromPlugins(moduleDependenciesMap: Map<AmperModule, ModuleDependencies>) {
    if (!includePluginTasks) {
        return
    }

    allModules().withEach {
        module.tasksFromPlugins.forEach { taskDescription ->
            val taskDependencies = mutableListOf<TaskName<*>>()
            for (sourcesRequest in taskDescription.requestedModuleSources) {
                val fragments = sourcesRequest.from.fragmentsTargeting(Platform.JVM, isTest = false)
                if (sourcesRequest.node.includeGenerated) {
                    val taskName = ModuleSourcesResolveTask.Name(module, taskDescription, sourcesRequest)
                    tasks.registerTask(
                        ModuleSourcesResolveTask(
                            taskName = taskName,
                            fragmentsForSources = fragments,
                            request = sourcesRequest,
                        )
                    )
                    taskDependencies.add(taskName)
                } else {
                    sourcesRequest.node.sourceDirectories =
                        sourcesRequest.from.fragmentsTargeting(Platform.JVM, isTest = false).flatMap {
                            when (sourcesRequest.node.kind) {
                                ShadowSourcesKind.KotlinJavaSources -> it.sourceRoots
                                ShadowSourcesKind.Resources -> listOf(it.resourcesPath)
                            }
                        }
                }
            }
            for (request in taskDescription.requestedCompilationArtifacts) {
                val compilation = Compilation(request.from, Platform.JVM)
                taskDependencies += when (request.node.kind) {
                    ShadowCompilationArtifactKind.Jar -> JvmClassesJarTask.Name(compilation)
                    ShadowCompilationArtifactKind.Classes -> JvmMergedClassesTask.Name(compilation)
                }
            }
            taskDependencies += taskDescription.requestedClasspaths.map { classpathRequest ->
                val resolutionScope = when(classpathRequest.node.scope) {
                    ShadowResolutionScope.Runtime -> ResolutionScope.RUNTIME
                    ShadowResolutionScope.Compile -> ResolutionScope.COMPILE
                }
                val taskName = ResolveClasspathRequestTask.Name(module, taskDescription, classpathRequest)
                val task = ResolveClasspathRequestTask(
                    taskName = taskName,
                    classpathRequest = classpathRequest,
                )
                tasks.registerTask(
                    task,
                    dependsOn = buildList {
                        if (resolutionScope != ResolutionScope.COMPILE) {
                            classpathRequest.localDependencies.forEach { module ->
                                add(JvmClassesJarTask.Name(Compilation(module, Platform.JVM)))
                                val moduleDependencies = moduleDependenciesMap[module]!!
                                moduleDependencies.getModuleDependencies(
                                    isTest = false,
                                    platform = Platform.JVM,
                                    dependencyReason = resolutionScope,
                                ).forEach {
                                    add(JvmClassesJarTask.Name(Compilation(it, Platform.JVM)))
                                }
                            }
                        }

                        val resolveExternalTaskName =
                            ResolveCustomExternalDependenciesTask.Name(module, taskName, classpathRequest)
                        tasks.registerTask(ResolveCustomExternalDependenciesTask(
                            taskName = resolveExternalTaskName,
                            module = module,
                            incrementalCache = context.incrementalCache,
                            userCacheRoot = context.userCacheRoot,
                            resolutionScope = resolutionScope,
                            localDependencies = classpathRequest.localDependencies,
                            externalDependencies = classpathRequest.externalDependencies,
                        ))
                        add(resolveExternalTaskName)
                    }
                )
                taskName
            }
            val task = TaskFromPlugin(
                taskName = TaskFromPlugin.Name(taskDescription),
                module = module,
                description = taskDescription,
                buildOutputRoot = context.buildOutputRoot,
                terminal = context.terminal,
                incrementalCache = context.incrementalCache,
            )
            tasks.registerTask(
                task, dependsOn = buildList {
                    addAll(taskDependencies)
                    add(JvmRuntimeClasspathTask.Name(Compilation(taskDescription.codeSource, Platform.JVM, isTest = false)))
                    addAll(taskDescription.dependsOn.map { TaskFromPlugin.Name(it) })
                }
            )
        }
    }
}
