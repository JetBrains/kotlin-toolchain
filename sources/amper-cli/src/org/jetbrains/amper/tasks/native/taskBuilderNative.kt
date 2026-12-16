/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.native

import org.jetbrains.amper.compilation.KotlinCompilationType
import org.jetbrains.amper.dependency.resolution.ResolutionScope
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.dr.resolver.ModuleDependencies
import org.jetbrains.amper.frontend.fragmentsTargeting
import org.jetbrains.amper.frontend.isDescendantOf
import org.jetbrains.amper.frontend.kotlinVersion
import org.jetbrains.amper.tasks.DownloadCompilerPluginsTask
import org.jetbrains.amper.tasks.ProjectTasksBuilder
import org.jetbrains.amper.tasks.ProjectTasksBuilder.Companion.getTaskOutputPath
import org.jetbrains.amper.tasks.ResolveExternalDependenciesTask
import org.jetbrains.amper.tasks.getModuleDependencies
import org.jetbrains.amper.util.BuildType

private fun isIosApp(platform: Platform, module: AmperModule) =
    platform.isDescendantOf(Platform.IOS) && module.type.isApplication()

fun ProjectTasksBuilder.setupNativeTasks(moduleDependenciesMap: Map<AmperModule, ModuleDependencies>) {
    tasks.registerTask {
        CommonizeNativeDistributionTask(
            model = model,
            userCacheRoot = context.userCacheRoot,
            incrementalCache = context.incrementalCache,
            tempRoot = context.projectTempRoot,
            processRunner = context.processRunner,
            nativeCompilers = model.nativePlatformSetsToCommonizeByKotlinVersion().keys.associateWith {
                dependOn(ProvideKotlinNativeCompilerTask.Name(it))
            },
        )
    }

    allModules().alsoPlatforms(Platform.NATIVE).withEach {
        tasks.registerTask {
            NativeCInteropGenerateKlibTask(
                module = module,
                platform = platform,
                fragments = module.fragmentsTargeting(platform, false),
                buildOutputRoot = context.buildOutputRoot,
                incrementalCache = context.incrementalCache,
                processRunner = context.processRunner,
                ignorePlatformFailures = cinteropGenSettings.ignorePlatformFailures,
                nativeCompilerDependency = dependOn(ProvideKotlinNativeCompilerTask.Name(module.kotlinVersion)),
            )
        }
    }

    allModules().withEach {
        if (!module.canHaveCinterop()) {
            return@withEach
        }

        tasks.registerTask {
            val _ = dependOn(CommonizeNativeDistributionTask.Name)
            CommonizeCInteropKlibsTask(
                buildOutputRoot = context.buildOutputRoot,
                userCacheRoot = context.userCacheRoot,
                incrementalCache = context.incrementalCache,
                processRunner = context.processRunner,
                tempRoot = context.projectTempRoot,
                module = module,
                nativeCompilerDependency = dependOn(ProvideKotlinNativeCompilerTask.Name(module.kotlinVersion)),
            )
        }
    }

    allModules()
        .alsoPlatforms(Platform.NATIVE)
        .alsoBuildTypes()
        .alsoTests()
        .withEach {
            val compileKLibTaskName = NativeCompileKlibTask.Name(Compilation(module, platform, isTest, buildType))
            val compilerPluginsTaskName = DownloadCompilerPluginsTask.Name(
                module.leafFragments.single { it.platform == platform && it.isTest == isTest }
            )
            tasks.registerTask {
                NativeCompileKlibTask(
                    module = module,
                    moduleDependencies = moduleDependenciesMap[module]!!,
                    platform = platform,
                    taskOutputRoot = context.getTaskOutputPath(compileKLibTaskName),
                    incrementalCache = context.incrementalCache,
                    taskName = compileKLibTaskName,
                    tempRoot = context.projectTempRoot,
                    isTest = isTest,
                    buildType = buildType,
                    processRunner = context.processRunner,
                    terminal = context.terminal,
                    compilerPluginsDependency = dependOn(compilerPluginsTaskName),
                    nativeCompilerDependency = dependOn(ProvideKotlinNativeCompilerTask.Name(module.kotlinVersion)),
                    externalDependencies = dependOn(ResolveExternalDependenciesTask.Name(Compilation(module, platform, isTest))),
                    compileDependencies = buildList {
                        moduleDependenciesMap[module]!!.getModuleDependencies(
                            isTest = isTest,
                            platform = platform,
                            dependencyReason = ResolutionScope.RUNTIME,
                        ).forEach { dependsOn ->
                            add(dependOn(NativeCompileKlibTask.Name(Compilation(dependsOn, platform, isTest = false, buildType))))
                        }
                        if (isTest) {
                            // todo (AB) : Check if this is required for test KLib compilation
                            add(dependOn(NativeCompileKlibTask.Name(Compilation(module, platform, isTest = false, buildType))))
                        }
                    },
                )
            }
            if (needsLinkedExecutable(module, isTest)) {
                val [linkTaskName, compilationType] = getNativeLinkTaskDetails(platform, module, isTest, buildType)
                tasks.registerTask {
                    NativeLinkTask(
                        module = module,
                        moduleDependencies = moduleDependenciesMap[module]!!,
                        platform = platform,
                        userCacheRoot = context.userCacheRoot,
                        taskOutputRoot = context.getTaskOutputPath(linkTaskName),
                        incrementalCache = context.incrementalCache,
                        taskName = linkTaskName,
                        tempRoot = context.projectTempRoot,
                        isTest = isTest,
                        buildType = buildType,
                        compilationType = compilationType,
                        compileKLib = dependOn(compileKLibTaskName),
                        externalDependencies = dependOn(ResolveExternalDependenciesTask.Name(Compilation(module, platform, isTest))),
                        exportedDependencies = buildSet {
                            // Build the exported libraries set for iOS
                            if (compilationType == KotlinCompilationType.IOS_FRAMEWORK) {
                                moduleDependenciesMap[module]!!.getModuleDependencies(
                                    isTest = false,
                                    platform = platform,
                                    dependencyReason = ResolutionScope.COMPILE,
                                ).forEach { dependsOn ->
                                    add(NativeCompileKlibTask.Name(Compilation(dependsOn, platform, false, buildType)))
                                }
                            }
                        }.map { dependOn(it) },
                        processRunner = context.processRunner,
                        compilerPluginsDependency = dependOn(compilerPluginsTaskName),
                        nativeCompilerDependency = dependOn(ProvideKotlinNativeCompilerTask.Name(module.kotlinVersion)),
                        xcodeBuildSettingsDependency = if (compilationType == KotlinCompilationType.IOS_FRAMEWORK) {
                            xcodeBuildSettingsResolution.taskDependency(module)?.let { dependOn(it) }
                        } else null,
                        xcodeBuildSettingsResolution = xcodeBuildSettingsResolution,
                        compileDependencies = buildList {
                            if (isTest) {
                                val dependencyName = NativeCompileKlibTask.Name(Compilation(module, platform, isTest = false, buildType))
                                add(dependOn(dependencyName))
                            }
                            moduleDependenciesMap[module]!!.getModuleDependencies(
                                isTest = isTest,
                                platform = platform,
                                dependencyReason = ResolutionScope.RUNTIME,
                            ).forEach { dependsOn ->
                                val dependencyName = NativeCompileKlibTask.Name(Compilation(dependsOn, platform, isTest = false, buildType))
                                add(dependOn(dependencyName))
                            }
                        },
                    )
                }
            }
        }

    allModules()
        .alsoPlatforms(Platform.NATIVE)
        .filter {
            // Skip running of ios/app modules, since it is handled in taskBuilderIos.kt
            it.module.type.isApplication() && !it.platform.isDescendantOf(Platform.IOS)
        }
        .alsoBuildTypes()
        .withEach {
            tasks.registerTask {
                val linkedBinary = dependOn(NativeLinkTask.Name.Link(Compilation(module, platform, isTest = false, buildType)))
                NativeRunTask(
                    module = module,
                    platform = platform,
                    buildType = buildType,
                    runSettings = runSettings,
                    terminal = context.terminal,
                    processRunner = context.processRunner,
                    linkedBinary = linkedBinary,
                )
            }
        }

    allModules()
        .alsoPlatforms(Platform.NATIVE)
        .filterNot {
            // Skip testing of ios modules, since it is handled in taskBuilderIos.kt
            it.platform.isDescendantOf(Platform.IOS)
        }
        .alsoBuildTypes()
        .withEach {
            tasks.registerTask {
                val linkedBinary = dependOn(NativeLinkTask.Name.Link(Compilation(module, platform, isTest = true, buildType)))
                NativeTestTask(
                    module = module,
                    buildType = buildType,
                    platform = platform,
                    runSettings = runSettings,
                    processRunner = context.processRunner,
                    linkedBinary = linkedBinary,
                )
            }
        }
}

private fun needsLinkedExecutable(module: AmperModule, isTest: Boolean) =
    module.type.isApplication() || isTest

internal fun AmperModule.canHaveCinterop() = fragments.any { it.cinteropPath != null }

private fun getNativeLinkTaskDetails(
    platform: Platform,
    module: AmperModule,
    isTest: Boolean,
    buildType: BuildType,
) = when {
    isIosApp(platform, module) && !isTest ->
        NativeLinkTask.Name.Framework(Compilation(
            module,
            platform,
            false,
            buildType,
        )) to KotlinCompilationType.IOS_FRAMEWORK

    else ->
        NativeLinkTask.Name.Link(Compilation(module, platform, isTest, buildType)) to KotlinCompilationType.BINARY
}
