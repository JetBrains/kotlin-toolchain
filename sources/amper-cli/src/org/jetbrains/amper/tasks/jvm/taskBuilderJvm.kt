/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.jvm

import org.jetbrains.amper.compilation.singleLeafFragment
import org.jetbrains.amper.dependency.resolution.ResolutionScope
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.TaskName
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.dr.resolver.ModuleDependencies
import org.jetbrains.amper.frontend.jdkSettings
import org.jetbrains.amper.frontend.schema.DependencyMode
import org.jetbrains.amper.frontend.schema.enabled
import org.jetbrains.amper.frontend.testJdkSettings
import org.jetbrains.amper.tasks.DownloadCompilerPluginsTask
import org.jetbrains.amper.tasks.ProjectTasksBuilder
import org.jetbrains.amper.tasks.ProjectTasksBuilder.Companion.getTaskOutputPath
import org.jetbrains.amper.tasks.ResolveExternalDependenciesTask
import org.jetbrains.amper.tasks.compose.MergePreparedComposeResourcesTask
import org.jetbrains.amper.tasks.compose.isComposeEnabledFor
import org.jetbrains.amper.tasks.composeHotReloadMode
import org.jetbrains.amper.tasks.getModuleDependencies
import org.jetbrains.amper.tasks.java.JavaAnnotationProcessorClasspathTask
import org.jetbrains.amper.tasks.maven.AfterMavenPhaseTask
import org.jetbrains.amper.tasks.maven.KnownMavenPhase

fun ProjectTasksBuilder.setupJvmTasks(moduleDependenciesMap: Map<AmperModule, ModuleDependencies>) {
    val mavenCompatibilityEnabled = includePluginTasks && context.projectContext.externalMavenPlugins.isNotEmpty()
    allModules()
        .alsoPlatforms(Platform.JVM)
        .alsoTests()
        .withEach {
            val fragments = module.fragments.filter { it.isTest == isTest && it.platforms.contains(platform) }
            val leafFragment = fragments.singleLeafFragment()
            val compileTaskName = JvmCompileTask.Name(Compilation(module, platform, isTest))
            tasks.registerTask(
                JvmCompileTask(
                    module = module,
                    isTest = isTest,
                    fragments = fragments,
                    projectRoot = context.projectRoot,
                    tempRoot = context.projectTempRoot,
                    taskName = compileTaskName,
                    incrementalCache = context.incrementalCache,
                    buildOutputRoot = context.buildOutputRoot,
                    processRunner = context.processRunner,
                    terminal = context.terminal,
                    openTelemetry = context.openTelemetry,
                ),
                dependsOn = buildList {
                    add(ProvideKotlinToolchainsTask.Name(leafFragment.settings.kotlin.version))
                    add(DownloadCompilerPluginsTask.Name(leafFragment))
                    add(ProvideJdkTask.Name(module.jdkSettings))
                    add(ResolveExternalDependenciesTask.Name(Compilation(module, platform, isTest)))
                    if (isTest) {
                        // test compilation depends on main classes
                        add(JvmCompileTask.Name(Compilation(module, platform, isTest = false)))
                    }
                    if (mavenCompatibilityEnabled) {
                        if (isTest) {
                            add(AfterMavenPhaseTask.Name(module, KnownMavenPhase.`process-test-sources`))
                            add(AfterMavenPhaseTask.Name(module, KnownMavenPhase.`process-test-resources`))
                        } else {
                            add(AfterMavenPhaseTask.Name(module, KnownMavenPhase.`process-sources`))
                            add(AfterMavenPhaseTask.Name(module, KnownMavenPhase.`process-resources`))
                        }
                    }

                    if (fragments.any { it.settings.java.annotationProcessing.enabled }) {
                        add(JavaAnnotationProcessorClasspathTask.Name(Compilation(module, platform, isTest)))
                    }

                    val moduleDependencies = moduleDependenciesMap[module]!!
                    moduleDependencies.getModuleDependencies(
                        isTest = isTest,
                        platform = platform,
                        dependencyReason = ResolutionScope.COMPILE,
                    ).forEach {
                        add(JvmCompileTask.Name(Compilation(it, platform, isTest = false)))
                    }
                }
            )

            val runtimeClasspathTaskName = JvmRuntimeClasspathTask.Name(Compilation(module, platform, isTest))

            val runtimeClasspathMode = if (runSettings.composeHotReloadMode) {
                DependencyMode.CLASSES
            } else {
                fragments.firstOrNull { Platform.JVM in it.platforms }
                    ?.settings
                    ?.jvm
                    ?.runtimeClasspathMode ?: DependencyMode.JARS
            }

            tasks.registerTask(
                task = JvmRuntimeClasspathTask(
                    module = module,
                    isTest = isTest,
                    taskName = runtimeClasspathTaskName,
                ),
                dependsOn = buildList {
                    if (isTest) {
                        add(JvmCompileTask.Name(Compilation(module, platform, isTest = true)))
                    }
                    val modeTaskName: (AmperModule) -> TaskName<*> = when (runtimeClasspathMode) {
                        DependencyMode.JARS -> { m -> JvmClassesJarTask.Name(Compilation(m, platform, isTest = false)) }
                        DependencyMode.CLASSES -> { m -> JvmClassesTask.Name(Compilation(m, platform, isTest = false)) }
                    }
                    add(modeTaskName(module))

                    val moduleDependencies = moduleDependenciesMap[module]!!
                    moduleDependencies.getModuleDependencies(
                        isTest = isTest,
                        platform = platform,
                        dependencyReason = ResolutionScope.RUNTIME,
                    ).forEach {
                        add(modeTaskName(it))
                    }

                    add(ResolveExternalDependenciesTask.Name(Compilation(module, platform, isTest)))
                }
            )

            if (!isTest) {
                // We do not pack test classes into a jar.
                val compileTaskName = JvmCompileTask.Name(Compilation(module, platform, isTest = false))
                val afterMavenCompilePhaseName = AfterMavenPhaseTask.Name(module, KnownMavenPhase.compile)
                    .takeIf { mavenCompatibilityEnabled }

                val jarTaskName = JvmClassesJarTask.Name(Compilation(module, platform, isTest = false))
                tasks.registerTask {
                    val _ = afterMavenCompilePhaseName?.let { dependOn(it) }
                    JvmClassesJarTask(
                        taskName = jarTaskName,
                        module = module,
                        taskOutputRoot = context.getTaskOutputPath(jarTaskName),
                        incrementalCache = context.incrementalCache,
                        compile = dependOn(compileTaskName),
                    )
                }

                val classesTaskName = JvmClassesTask.Name(Compilation(module, platform, isTest = false))
                tasks.registerTask {
                    val _ = afterMavenCompilePhaseName?.let { dependOn(it) }
                    JvmClassesTask(
                        taskName = classesTaskName,
                        compile = dependOn(compileTaskName),
                    )
                }

                val mergedClassesTaskName = JvmMergedClassesTask.Name(Compilation(module, platform, isTest = false))
                tasks.registerTask {  // Only ever called by plugins currently.
                    JvmMergedClassesTask(
                        taskName = mergedClassesTaskName,
                        module = module,
                        taskOutputRoot = context.getTaskOutputPath(mergedClassesTaskName),
                        incrementalCache = context.incrementalCache,
                        classes = dependOn(classesTaskName),
                    )
                }
            }
        }

    allModules().alsoPlatforms(Platform.JVM).alsoTests().withEach {
        if (isComposeEnabledFor(module)) {
            val fragment = module.leafFragments.single { it.platform == platform && it.isTest == isTest }
            if (isTest) {
                // The merge for main compilations is registered for every leaf platform by the Compose task builder.
                // The JVM is the only platform that packages the resources of its test compilation as well, so the
                // corresponding merge is only needed, and only registered, here.
                tasks.registerTask(
                    task = MergePreparedComposeResourcesTask(
                        buildOutputRoot = context.buildOutputRoot,
                        incrementalCache = context.incrementalCache,
                        fragment = fragment,
                    ),
                )
            }
            tasks.registerTask(
                task = JvmComposeResourcesTask(
                    fragment = fragment,
                    buildOutputRoot = context.buildOutputRoot,
                    incrementalCache = context.incrementalCache,
                ),
            )
        }
    }

    allModules()
        .alsoPlatforms(Platform.JVM)
        .withEach {
            if (isComposeEnabledFor(module) && runSettings.composeHotReloadSettings != null) {
                tasks.registerTask(
                    JvmHotRunTask(
                        module = module,
                        userCacheRoot = context.userCacheRoot,
                        projectRoot = context.projectRoot,
                        buildOutputRoot = context.buildOutputRoot,
                        taskName = JvmHotRunTask.Name(Compilation(module, platform)),
                        runSettings = runSettings,
                        terminal = context.terminal,
                        tempRoot = context.projectTempRoot,
                        incrementalCache = context.incrementalCache,
                        jdkProvider = context.jdkProvider,
                        processRunner = context.processRunner,
                        hotReloadSettings = runSettings.composeHotReloadSettings,
                    ),
                    JvmRuntimeClasspathTask.Name(Compilation(module, platform)),
                )
            }

            if (module.type.isApplication()) {
                tasks.registerTask(
                    JvmRunTask(
                        module = module,
                        userCacheRoot = context.userCacheRoot,
                        projectRoot = context.projectRoot,
                        taskName = JvmRunTask.Name(Compilation(module, platform)),
                        runSettings = runSettings,
                        terminal = context.terminal,
                        tempRoot = context.projectTempRoot,
                        incrementalCache = context.incrementalCache,
                        jdkProvider = context.jdkProvider,
                        processRunner = context.processRunner,
                    ),
                    dependsOn = listOf(
                        JvmRuntimeClasspathTask.Name(Compilation(module, platform)),
                        ProvideJdkTask.Name(module.jdkSettings),
                    ),
                )

                val executableJarTaskName = ExecutableJarTask.Name(Compilation(module, platform))
                tasks.registerTask(
                    ExecutableJarTask(
                        taskName = executableJarTaskName,
                        module = module,
                        incrementalCache = context.incrementalCache,
                        userCacheRoot = context.userCacheRoot,
                        taskOutputRoot = context.getTaskOutputPath(executableJarTaskName),
                    ),
                    dependsOn = buildList {
                        add(JvmCompileTask.Name(Compilation(module, platform, isTest = false)))
                        add(JvmRuntimeClasspathTask.Name(Compilation(module, platform, isTest = false)))
                    }
                )

                // Register a task to run the executable jar
                val executableJarRunTaskName = ExecutableJarRunTask.Name(Compilation(module, platform))
                tasks.registerTask(
                    ExecutableJarRunTask(
                        taskName = executableJarRunTaskName,
                        module = module,
                        userCacheRoot = context.userCacheRoot,
                        projectRoot = context.projectRoot,
                        tempRoot = context.projectTempRoot,
                        terminal = context.terminal,
                        runSettings = runSettings,
                        jdkProvider = context.jdkProvider,
                        processRunner = context.processRunner,
                    ),
                    dependsOn = listOf(executableJarTaskName, ProvideJdkTask.Name(module.jdkSettings))
                )
            }
        }

    allModules()
        .alsoPlatforms(Platform.JVM)
        .withEach {
            val testTaskName = JvmTestTask.Name(Compilation(module, platform))
            tasks.registerTask(
                JvmTestTask(
                    module = module,
                    userCacheRoot = context.userCacheRoot,
                    tempRoot = context.projectTempRoot,
                    buildOutputRoot = context.buildOutputRoot,
                    taskName = testTaskName,
                    taskOutputRoot = context.getTaskOutputPath(testTaskName),
                    runSettings = runSettings,
                    incrementalCache = context.incrementalCache,
                    processRunner = context.processRunner,
                ),
                buildList {
                    add(JvmCompileTask.Name(Compilation(module, platform, isTest = true)))
                    add(JvmRuntimeClasspathTask.Name(Compilation(module, platform, isTest = true)))
                    add(ProvideJdkTask.Name(module.testJdkSettings))
                    if (mavenCompatibilityEnabled) add(AfterMavenPhaseTask.Name(module, KnownMavenPhase.`test-compile`))
                }
            )
        }
}
