/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.ksp

import org.jetbrains.amper.dependency.resolution.ResolutionScope
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.dr.resolver.ModuleDependencies
import org.jetbrains.amper.frontend.isDescendantOf
import org.jetbrains.amper.frontend.kotlinVersion
import org.jetbrains.amper.frontend.schema.UnscopedModuleDependency
import org.jetbrains.amper.frontend.schema.enabled
import org.jetbrains.amper.tasks.ProjectTasksBuilder
import org.jetbrains.amper.tasks.ProjectTasksBuilder.Companion.getTaskOutputPath
import org.jetbrains.amper.tasks.ResolveExternalDependenciesTask
import org.jetbrains.amper.tasks.android.GetAndroidPlatformJarTask
import org.jetbrains.amper.tasks.android.TransformAarExternalDependenciesTask
import org.jetbrains.amper.tasks.compilationTaskNameFor
import org.jetbrains.amper.tasks.getModuleDependencies
import org.jetbrains.amper.tasks.jvm.JvmRuntimeClasspathTask
import org.jetbrains.amper.tasks.jvm.ProvideJdkTask
import org.jetbrains.amper.tasks.native.ProvideKotlinNativeCompilerTask
import org.jetbrains.amper.util.BuildType

fun ProjectTasksBuilder.setupKspTasks(moduleDependenciesMap: Map<AmperModule, ModuleDependencies>) {
    allModules()
        .alsoPlatforms()
        .alsoTests()
        .withEach {
            val fragments = module.fragments.filter { it.isTest == isTest && it.platforms.contains(platform) }
            if (fragments.none { it.settings.kotlin.ksp.enabled }) {
                return@withEach
            }
            val processorDRTaskName = ResolveKspProcessorDependenciesTask.Name(Compilation(module, platform, isTest))
            tasks.registerTask(
                task = ResolveKspProcessorDependenciesTask(
                    taskName = processorDRTaskName,
                    module = module,
                    fragments = fragments,
                    userCacheRoot = context.userCacheRoot,
                    incrementalCache = context.incrementalCache,
                )
            )

            // settings.kotlin.ksp.processors can't provide real AmperModule instances for now, because they are
            // parsed directly from the config files (there is no conversion like for Module -> AmperModule).
            // This is why we use paths + the module source right now to find the actual AmperModule objects.
            // TODO rework AmperModule settings so we can use different types in parsing and processing
            val processorModuleDepsPaths = fragments.flatMap { it.settings.kotlin.ksp.processors }
                .filterIsInstance<UnscopedModuleDependency>()
                .map { it.path }
            val processorModuleDeps = model.modules.filter { it.source.moduleDir in processorModuleDepsPaths }

            val processorClasspathTaskName = KspProcessorClasspathTask.Name(Compilation(module, platform, isTest))
            tasks.registerTask(
                task = KspProcessorClasspathTask(
                    module = module,
                    isTest = isTest,
                    taskName = processorClasspathTaskName,
                ),
                dependsOn = buildList {
                    add(processorDRTaskName)
                    addAll(processorModuleDeps.map { processorModuleDep ->
                        JvmRuntimeClasspathTask.Name(Compilation(
                            module = processorModuleDep,
                            platform = Platform.JVM,
                            isTest = false,
                        ))
                    })
                }
            )

            val kspTaskName = KspTask.Name(Compilation(module, platform, isTest))
            tasks.registerTask(
                task = KspTask(
                    module = module,
                    isTest = isTest,
                    fragments = fragments,
                    platform = platform,
                    buildOutputRoot = context.buildOutputRoot,
                    userCacheRoot = context.userCacheRoot,
                    taskOutputRoot = context.getTaskOutputPath(kspTaskName),
                    taskName = kspTaskName,
                    incrementalCache = context.incrementalCache,
                    tempRoot = context.projectTempRoot,
                    processRunner = context.processRunner
                ),
                dependsOn = buildList {
                    add(ProvideJdkTask.Name(fragments.first().settings.jvm.jdk))
                    if (platform.isDescendantOf(Platform.NATIVE)) {
                        add(ProvideKotlinNativeCompilerTask.Name(module.kotlinVersion))
                    }
                    add(processorClasspathTaskName)

                    // we also need all compile dependencies when passing code to KSP (for resolution)
                    // TODO create a general compileClasspath task for reuse?
                    add(ResolveExternalDependenciesTask.Name(Compilation(module, platform, isTest)))
                    if (platform.isDescendantOf(Platform.ANDROID)) {
                        add(TransformAarExternalDependenciesTask.Name(Compilation(module, platform, isTest)))
                        // The Android platform jar (android.jar) is part of the compilation classpath, and processors
                        // need it to resolve references to Android SDK types
                        add(GetAndroidPlatformJarTask.Name(Compilation(module, platform, isTest)))
                    }
                    if (isTest) {
                        // test compilation depends on main classes
                        add(compilationTaskNameFor(module, platform, isTest = false, buildType = BuildType.Debug))
                    }
                    val moduleDependencies = moduleDependenciesMap[module]!!
                    moduleDependencies.getModuleDependencies(
                        isTest = isTest,
                        platform = platform,
                        dependencyReason = ResolutionScope.COMPILE,
                    ).forEach {
                        add(compilationTaskNameFor(it, platform, isTest = false,  buildType = BuildType.Debug))

                        // TODO add transitive 'exported' dependencies from module deps
                    }
                },
            )
        }

    // TODO register KSP tasks on common fragments
    //   How? Should we do each fragment with more than 2 platforms + its fragment dependencies?
}
