/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.jvm

import org.jetbrains.amper.compilation.singleLeafFragment
import org.jetbrains.amper.dependency.resolution.ResolutionScope
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.doCapitalize
import org.jetbrains.amper.frontend.dr.resolver.ModuleDependencies
import org.jetbrains.amper.frontend.isPublishingEnabled
import org.jetbrains.amper.frontend.jdkSettings
import org.jetbrains.amper.frontend.schema.DependencyMode
import org.jetbrains.amper.frontend.schema.enabled
import org.jetbrains.amper.frontend.testJdkSettings
import org.jetbrains.amper.tasks.CommonFragmentTaskType
import org.jetbrains.amper.tasks.CommonTaskType
import org.jetbrains.amper.tasks.NoopTask
import org.jetbrains.amper.tasks.ProjectTasksBuilder
import org.jetbrains.amper.tasks.ProjectTasksBuilder.Companion.getTaskOutputPath
import org.jetbrains.amper.tasks.TaskNameFactory
import org.jetbrains.amper.tasks.compose.MergePreparedComposeResourcesTask
import org.jetbrains.amper.tasks.compose.isComposeEnabledFor
import org.jetbrains.amper.tasks.composeHotReloadMode
import org.jetbrains.amper.tasks.getModuleDependencies
import org.jetbrains.amper.tasks.getTaskName
import org.jetbrains.amper.tasks.maven.KnownMavenPhase
import org.jetbrains.amper.tasks.publishTaskNameFor

fun ProjectTasksBuilder.setupJvmTasks(moduleDependenciesMap: Map<AmperModule, ModuleDependencies>) {
    val mavenCompatibilityEnabled = includePluginTasks && context.projectContext.externalMavenPlugins.isNotEmpty()
    allModules()
        .alsoPlatforms(Platform.JVM)
        .alsoTests()
        .withEach {
            val fragments = module.fragments.filter { it.isTest == isTest && it.platforms.contains(platform) }
            val leafFragment = fragments.singleLeafFragment()
            val compileTaskName = CommonTaskType.Compile.getTaskName(module, platform, isTest)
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
                    add(kotlinToolchainsProvisionTaskName(leafFragment.settings.kotlin.version))
                    add(CommonFragmentTaskType.DownloadCompilerPlugins.getTaskName(leafFragment))
                    add(provideJdkTaskName(module.jdkSettings))
                    add(CommonTaskType.Dependencies.getTaskName(module, platform, isTest))
                    if (isTest) {
                        // test compilation depends on main classes
                        add(CommonTaskType.Compile.getTaskName(module, platform, isTest = false))
                    }
                    if (mavenCompatibilityEnabled) {
                        if (isTest) {
                            add(KnownMavenPhase.`process-test-sources`.afterTaskName)
                            add(KnownMavenPhase.`process-test-resources`.afterTaskName)
                        } else {
                            add(KnownMavenPhase.`process-sources`.afterTaskName)
                            add(KnownMavenPhase.`process-resources`.afterTaskName)
                        }
                    }

                    if (fragments.any { it.settings.java.annotationProcessing.enabled }) {
                        add(JvmSpecificTaskType.JavaAnnotationProcessorClasspath.getTaskName(module, platform, isTest))
                    }

                    val moduleDependencies = moduleDependenciesMap[module]!!
                    moduleDependencies.getModuleDependencies(
                        isTest = isTest,
                        platform = platform,
                        dependencyReason = ResolutionScope.COMPILE,
                    ).forEach {
                        add(CommonTaskType.Compile.getTaskName(it, platform, isTest = false))
                    }
                }
            )

            val runtimeClasspathTaskName = CommonTaskType.RuntimeClasspath.getTaskName(module, platform, isTest)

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
                        add(CommonTaskType.Compile.getTaskName(module, platform, isTest = true))
                    }
                    val mode = when (runtimeClasspathMode) {
                        DependencyMode.JARS -> CommonTaskType.Jar
                        DependencyMode.CLASSES -> CommonTaskType.Classes
                    }
                    add(mode.getTaskName(module, platform, isTest = false))

                    val moduleDependencies = moduleDependenciesMap[module]!!
                    moduleDependencies.getModuleDependencies(
                        isTest = isTest,
                        platform = platform,
                        dependencyReason = ResolutionScope.RUNTIME,
                    ).forEach {
                        add(mode.getTaskName(it, platform, isTest = false))
                    }

                    add(CommonTaskType.Dependencies.getTaskName(module, platform, isTest))
                }
            )

            if (!isTest) {
                // We do not pack test classes into a jar.
                val jarTaskName = CommonTaskType.Jar.getTaskName(module, platform, isTest = false)
                tasks.registerTask(
                    JvmClassesJarTask(
                        taskName = jarTaskName,
                        module = module,
                        taskOutputRoot = context.getTaskOutputPath(jarTaskName),
                        incrementalCache = context.incrementalCache,
                    ),
                    dependsOn = buildList {
                        add(CommonTaskType.Compile.getTaskName(module, platform, isTest = false))
                        if (mavenCompatibilityEnabled) add(KnownMavenPhase.compile.afterTaskName)
                    },
                )

                val classesTaskName = CommonTaskType.Classes.getTaskName(module, platform, isTest = false)
                tasks.registerTask(
                    task = JvmClassesTask(classesTaskName),
                    dependsOn = buildList {
                        add(CommonTaskType.Compile.getTaskName(module, platform, isTest = false))
                        if (mavenCompatibilityEnabled) add(KnownMavenPhase.compile.afterTaskName)
                    },
                )

                val mergedClassesTaskName = CommonTaskType.MergedClasses.getTaskName(module, platform, isTest = false)
                tasks.registerTask(  // Only ever called by plugins currently.
                    task = JvmMergedClassesTask(
                        taskName = mergedClassesTaskName,
                        module = module,
                        taskOutputRoot = context.getTaskOutputPath(mergedClassesTaskName),
                        incrementalCache = context.incrementalCache,
                    ),
                    dependsOn = classesTaskName,
                )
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
                        taskName = HotReloadTaskType.HotRun.getTaskName(module, platform),
                        runSettings = runSettings,
                        terminal = context.terminal,
                        tempRoot = context.projectTempRoot,
                        incrementalCache = context.incrementalCache,
                        jdkProvider = context.jdkProvider,
                        processRunner = context.processRunner,
                        hotReloadSettings = runSettings.composeHotReloadSettings,
                    ),
                    CommonTaskType.RuntimeClasspath.getTaskName(module, platform),
                )
            }

            if (module.type.isApplication()) {
                tasks.registerTask(
                    JvmRunTask(
                        module = module,
                        userCacheRoot = context.userCacheRoot,
                        projectRoot = context.projectRoot,
                        taskName = CommonTaskType.Run.getTaskName(module, platform),
                        runSettings = runSettings,
                        terminal = context.terminal,
                        tempRoot = context.projectTempRoot,
                        incrementalCache = context.incrementalCache,
                        jdkProvider = context.jdkProvider,
                        processRunner = context.processRunner,
                    ),
                    dependsOn = listOf(
                        CommonTaskType.RuntimeClasspath.getTaskName(module, platform),
                        provideJdkTaskName(module.jdkSettings),
                    ),
                )

                val executableJarTaskName = JvmSpecificTaskType.ExecutableJar.getTaskName(module, platform)
                tasks.registerTask(
                    ExecutableJarTask(
                        taskName = executableJarTaskName,
                        module = module,
                        incrementalCache = context.incrementalCache,
                        userCacheRoot = context.userCacheRoot,
                        taskOutputRoot = context.getTaskOutputPath(executableJarTaskName),
                    ),
                    dependsOn = buildList {
                        add(CommonTaskType.Compile.getTaskName(module, platform, isTest = false))
                        add(CommonTaskType.RuntimeClasspath.getTaskName(module, platform, isTest = false))
                    }
                )

                // Register a task to run the executable jar
                val executableJarRunTaskName = JvmSpecificTaskType.RunExecutableJar.getTaskName(module, platform)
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
                    dependsOn = listOf(executableJarTaskName, provideJdkTaskName(module.jdkSettings))
                )
            }

            // TODO This is only kept for a transition period while we replace 'publishJvmToX' with module-wide
            //  'publishToX'. Remove after transitioning.
            if (module.isPublishingEnabled()) {
                val publishRepositories = module.mavenPublishRepositories
                for (repository in publishRepositories) {
                    val publishTaskSuffix = "To${repository.id.doCapitalize()}"
                    @Suppress("DEPRECATION")
                    val publishTaskName = CommonTaskType.Publish.getTaskName(module, platform, suffix = publishTaskSuffix)
                    tasks.registerTask(
                        task = NoopTask(taskName = publishTaskName),
                        dependsOn = listOf(publishTaskNameFor(module, repository))
                    )
                }
            }
        }

    allModules()
        .alsoPlatforms(Platform.JVM)
        .withEach {
            val testTaskName = CommonTaskType.Test.getTaskName(module, platform)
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
                    add(CommonTaskType.Compile.getTaskName(module, platform, true))
                    add(CommonTaskType.RuntimeClasspath.getTaskName(module, platform, true))
                    add(provideJdkTaskName(module.testJdkSettings))
                    if (mavenCompatibilityEnabled) add(KnownMavenPhase.`test-compile`.afterTaskName)
                }
            )
        }
}

internal enum class HotReloadTaskType(
    override val internalName: String,
    override val operationMoniker: String,
) : TaskNameFactory.LeafPlatform {
    HotRun("hotRun", "running (hot)"),
}

// Adding a specific task type for JVM-specific tasks
internal enum class JvmSpecificTaskType(
    override val internalName: String,
    override val operationMoniker: String,
) : TaskNameFactory.LeafPlatform {
    ExecutableJar("executableJar", "writing executable JAR"),
    RunExecutableJar("runExecutableJar", "running executable JAR"),
    JavaAnnotationProcessorDependencies("resolveJavaAnnotationProcessorDependencies", "resolving external annotation processor dependencies"),
    JavaAnnotationProcessorClasspath("javaAnnotationProcessorClasspath", "assembling Java annotation processors classpath"),
}
