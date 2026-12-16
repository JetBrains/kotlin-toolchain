/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.ksp

import org.jetbrains.amper.dependency.resolution.ResolutionScope
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.dr.resolver.ModuleDependencies
import org.jetbrains.amper.frontend.isDescendantOf
import org.jetbrains.amper.frontend.kotlinVersion
import org.jetbrains.amper.frontend.schema.UnscopedModuleDependency
import org.jetbrains.amper.frontend.schema.enabled
import org.jetbrains.amper.tasks.ClasspathProvider
import org.jetbrains.amper.tasks.ProjectTasksBuilder
import org.jetbrains.amper.tasks.ProjectTasksBuilder.Companion.getTaskOutputPath
import org.jetbrains.amper.tasks.ResolveExternalDependenciesTask
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.android.GetAndroidPlatformJarTask
import org.jetbrains.amper.tasks.android.TransformAarExternalDependenciesTask
import org.jetbrains.amper.tasks.compilationTaskNameFor
import org.jetbrains.amper.tasks.getModuleDependencies
import org.jetbrains.amper.tasks.jvm.JvmCompileTask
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
            tasks.registerTask {
                ResolveKspProcessorDependenciesTask(
                    taskName = processorDRTaskName,
                    module = module,
                    fragments = fragments,
                    userCacheRoot = context.userCacheRoot,
                    incrementalCache = context.incrementalCache,
                )
            }

            // settings.kotlin.ksp.processors can't provide real AmperModule instances for now, because they are
            // parsed directly from the config files (there is no conversion like for Module -> AmperModule).
            // This is why we use paths + the module source right now to find the actual AmperModule objects.
            // TODO rework AmperModule settings so we can use different types in parsing and processing
            val processorModuleDepsPaths = fragments.flatMap { it.settings.kotlin.ksp.processors }
                .filterIsInstance<UnscopedModuleDependency>()
                .map { it.path }
            val processorModuleDeps = model.modules.filter { it.source.moduleDir in processorModuleDepsPaths }

            val processorClasspathTaskName = KspProcessorClasspathTask.Name(Compilation(module, platform, isTest))
            tasks.registerTask {
                KspProcessorClasspathTask(
                    module = module,
                    isTest = isTest,
                    taskName = processorClasspathTaskName,
                    externalDependencies = dependOn(processorDRTaskName),
                    runtimeClasspathDependencies = processorModuleDeps.map { processorModuleDep ->
                        dependOn(JvmRuntimeClasspathTask.Name(Compilation(
                            module = processorModuleDep,
                            platform = Platform.JVM,
                            isTest = false,
                        )))
                    },
                )
            }

            val kspTaskName = KspTask.Name(Compilation(module, platform, isTest))
            tasks.registerTask {
                // we also need all compile dependencies when passing code to KSP (for resolution)
                // TODO create a general compileClasspath task for reuse?
                val compilationDependencies = mutableListOf<TaskDependency<TaskResult>>()
                val classpathElements: MutableList<TaskDependency<ClasspathProvider>> = []

                classpathElements += dependOn(ResolveExternalDependenciesTask.Name(Compilation(module, platform, isTest)))
                if (platform.isDescendantOf(Platform.ANDROID)) {
                    classpathElements += dependOn(TransformAarExternalDependenciesTask.Name(Compilation(module, platform, isTest)))
                    // The Android platform jar (android.jar) is part of the compilation classpath, and processors
                    // need it to resolve references to Android SDK types
                    classpathElements += dependOn(GetAndroidPlatformJarTask.Name(Compilation(module, platform, isTest)))
                }

                fun processModule(module: AmperModule) {
                    if (platform.isDescendantOf(Platform.ANDROID) || platform == Platform.JVM) {
                        // We need to handle ANDROID/JVM separately, because
                        val compilation = if (platform.isDescendantOf(Platform.ANDROID)) {
                            Compilation(module, platform, isTest = false, BuildType.Debug)
                        } else {
                            Compilation(module, platform, isTest = false)
                        }
                        classpathElements += dependOn(JvmCompileTask.Name(compilation))
                    } else {
                        compilationDependencies += dependOn(
                            compilationTaskNameFor(module, platform, isTest = false, buildType = BuildType.Debug)
                        )
                    }
                }

                if (isTest) {
                    // test compilation depends on main classes
                    processModule(module)
                }
                moduleDependenciesMap[module]!!.getModuleDependencies(
                    isTest = isTest,
                    platform = platform,
                    dependencyReason = ResolutionScope.COMPILE,
                ).forEach { dependencyModule ->
                    processModule(dependencyModule)
                    // TODO add transitive 'exported' dependencies from module deps
                }
                KspTask(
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
                    processRunner = context.processRunner,
                    jdkDependency = dependOn(ProvideJdkTask.Name(fragments.first().settings.jvm.jdk)),
                    processorClasspathDependency = dependOn(processorClasspathTaskName),
                    nativeCompilerDependency = if (platform.isDescendantOf(Platform.NATIVE)) {
                        dependOn(ProvideKotlinNativeCompilerTask.Name(module.kotlinVersion))
                    } else null,
                    classpathElements = classpathElements,
                    compilationDependencies = compilationDependencies,
                )
            }
        }

    // TODO register KSP tasks on common fragments
    //   How? Should we do each fragment with more than 2 platforms + its fragment dependencies?
}
