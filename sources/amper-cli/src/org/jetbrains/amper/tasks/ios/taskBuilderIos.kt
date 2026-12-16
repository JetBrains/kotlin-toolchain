/*
 * Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.ios

import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.dr.resolver.ModuleDependencies
import org.jetbrains.amper.frontend.isDescendantOf
import org.jetbrains.amper.frontend.schema.ProductType
import org.jetbrains.amper.tasks.ProjectTasksBuilder
import org.jetbrains.amper.tasks.ProjectTasksBuilder.Companion.getTaskOutputPath
import org.jetbrains.amper.tasks.ResolveExternalDependenciesTask
import org.jetbrains.amper.tasks.native.NativeLinkTask
import org.jetbrains.amper.util.BuildType

/**
 * Set up apple-related tasks.
 */
fun ProjectTasksBuilder.setupIosTasks(moduleDependenciesMap: Map<AmperModule, ModuleDependencies>) {
    if (model.modules.any { module -> module.leafPlatforms.any { it.isDescendantOf(Platform.APPLE) } }) {
        tasks.registerTask {
            XcodeEnvironmentTask(
                processRunner = context.processRunner,
            )
        }
    }

    allModules()
        .alsoPlatforms(Platform.IOS)
        .alsoBuildTypes()
        .filter {
            // Tests only make sense for simulator targets
            it.platform.isIosSimulator
        }
        .withEach {
            // TODO: compose resources for iOS tests?
            val taskName = IosKotlinTestTask.Name(Compilation(module, platform, isTest = false, buildType))
            tasks.registerTask {
                IosKotlinTestTask(
                    taskName = taskName,
                    module = module,
                    runSettings = runSettings,
                    platform = platform,
                    buildType = buildType,
                    processRunner = context.processRunner,
                    linkedTestBinaryDependency = dependOn(NativeLinkTask.Name.Link(Compilation(module, platform, isTest = true, buildType))),
                    xcodeEnvironmentDependency = dependOn(XcodeEnvironmentTask.Name),
                )
            }
        }

    allModules()
        .filterModuleType { it == ProductType.IOS_APP }
        .withEach {
            val manageXcodeProjectTaskName = ManageXCodeProjectTask.Name(module)
            tasks.registerTask {
                val _ = dependOn(XcodeEnvironmentTask.Name)
                ManageXCodeProjectTask(
                    taskName = manageXcodeProjectTaskName,
                    module = module,
                    terminal = context.terminal,
                )
            }
            tasks.registerTask {
                val _ = dependOn(manageXcodeProjectTaskName)
                PrepareIOSPlatformTask(
                    taskName = PrepareIOSPlatformTask.Name(module),
                    terminal = context.terminal,
                    module = module,
                    xcodeEnvironmentDependency = dependOn(XcodeEnvironmentTask.Name),
                )
            }
        }

    allModules()
        .alsoPlatforms(Platform.IOS)
        .filterModuleType { it == ProductType.IOS_APP }
        .withEach {
            val taskName = IosComposeResourcesTask.Name(Compilation(module, platform))
            tasks.registerTask {
                IosComposeResourcesTask(
                    taskName = taskName,
                    leafFragment = module.leafFragments.single {
                        it.platform == platform && !it.isTest
                    },
                    moduleDependencies = moduleDependenciesMap[module]!!,
                    incrementalCache = context.incrementalCache,
                    taskOutputRoot = context.getTaskOutputPath(taskName),
                    userCacheRoot = context.userCacheRoot,
                    externalDependencies = dependOn(ResolveExternalDependenciesTask.Name(Compilation(module, platform, isTest = false))),
                )
            }
        }

    allModules()
        .alsoPlatforms(Platform.IOS)
        .alsoBuildTypes()
        .filterModuleType { it == ProductType.IOS_APP }
        .withEach {
            val preBuildTaskName = IosPreBuildTask.Name(Compilation(module, platform, false, buildType))
            tasks.registerTask {
                IosPreBuildTask(
                    module = module,
                    taskName = preBuildTaskName,
                    composeResourcesDependency = dependOn(IosComposeResourcesTask.Name(Compilation(module, platform))),
                    frameworkDependency = dependOn(NativeLinkTask.Name.Framework(Compilation(module, platform, isTest = false, buildType))),
                )
            }

            val buildTaskName = IosBuildTask.Name(Compilation(module, platform, isTest = false, buildType))
            tasks.registerTask {
                val _ = dependOn(PrepareIOSPlatformTask.Name(module))
                IosBuildTask(
                    platform = platform,
                    module = module,
                    buildType = buildType,
                    userCacheRoot = context.userCacheRoot,
                    taskOutputPath = context.getTaskOutputPath(buildTaskName),
                    taskName = buildTaskName,
                    processRunner = context.processRunner,
                    terminal = context.terminal,
                    buildSettingsResolution = xcodeBuildSettingsResolution,
                    preBuildDependency = dependOn(preBuildTaskName),
                    buildSettingsDependency = xcodeBuildSettingsResolution.taskDependency(module)?.let { dependOn(it) },
                    xcodeEnvironmentDependency = dependOn(XcodeEnvironmentTask.Name),
                )
            }

            if (platform == Platform.IOS_ARM64) {
                val archiveTaskName = IosArchiveTask.Name(Compilation(module, platform, isTest = false, buildType))
                tasks.registerTask {
                    val _ = dependOn(PrepareIOSPlatformTask.Name(module))
                    IosArchiveTask(
                        module = module,
                        platform = platform,
                        buildType = buildType,
                        taskName = archiveTaskName,
                        taskOutputPath = context.getTaskOutputPath(archiveTaskName),
                        userCacheRoot = context.userCacheRoot,
                        processRunner = context.processRunner,
                        terminal = context.terminal,
                        buildSettingsResolution = xcodeBuildSettingsResolution,
                        settings = packageSettings.ipa,
                        preBuildDependency = dependOn(preBuildTaskName),
                        buildSettingsDependency = xcodeBuildSettingsResolution.taskDependency(module)?.let { dependOn(it) },
                        xcodeEnvironmentDependency = dependOn(XcodeEnvironmentTask.Name),
                    )
                }

                val packageIpaTaskName = IosPackageIpaTask.Name(Compilation(module, platform, isTest = false, buildType))
                tasks.registerTask {
                    IosPackageIpaTask(
                        module = module,
                        platform = platform,
                        buildType = buildType,
                        taskName = packageIpaTaskName,
                        taskOutputPath = context.getTaskOutputPath(packageIpaTaskName),
                        buildOutputRoot = context.buildOutputRoot,
                        userCacheRoot = context.userCacheRoot,
                        processRunner = context.processRunner,
                        terminal = context.terminal,
                        buildSettingsResolution = xcodeBuildSettingsResolution,
                        settings = packageSettings.ipa,
                        archiveDependency = dependOn(archiveTaskName),
                        buildSettingsDependency = xcodeBuildSettingsResolution.taskDependency(module)?.let { dependOn(it) },
                        xcodeEnvironmentDependency = run {
                            val _ = dependOn(PrepareIOSPlatformTask.Name(module))
                            dependOn(XcodeEnvironmentTask.Name)
                        },
                    )
                }
                val publication = publishSettings.ios
                if (buildType == BuildType.Release && publication?.module == module) {
                    val publishTaskName = IosPublishToTestflightTask.Name(Compilation(module, platform, isTest = false, buildType))
                    tasks.registerTask {
                        IosPublishToTestflightTask(
                            taskName = publishTaskName,
                            settings = publication,
                            taskOutputPath = context.getTaskOutputPath(publishTaskName),
                            userCacheRoot = context.userCacheRoot,
                            processRunner = context.processRunner,
                            terminal = context.terminal,
                            archiveDependency = dependOn(archiveTaskName),
                            xcodeEnvironmentDependency = dependOn(XcodeEnvironmentTask.Name),
                        )
                    }
                }
            }

            val prepareDeviceForRunTaskName = IosPrepareDeviceForRunTask.Name(Compilation(module, platform, isTest = false, buildType))
            tasks.registerTask {
                IosPrepareDeviceForRunTask(
                    taskName = prepareDeviceForRunTaskName,
                    platform = platform,
                    processRunner = context.processRunner,
                    buildType = buildType,
                    buildSettingsResolution = xcodeBuildSettingsResolution,
                    runSettings = runSettings,
                    builtAppDependency = dependOn(buildTaskName),
                    buildSettingsDependency = xcodeBuildSettingsResolution.taskDependency(module)?.let { dependOn(it) },
                    platformDependency = dependOn(PrepareIOSPlatformTask.Name(module)),
                    xcodeEnvironmentDependency = dependOn(XcodeEnvironmentTask.Name),
                )
            }
            tasks.registerTask {
                IosRunTask(
                    taskName = IosRunTask.Name(Compilation(module, platform, isTest = false, buildType)),
                    platform = platform,
                    buildType = buildType,
                    module = module,
                    processRunner = context.processRunner,
                    terminal = context.terminal,
                    runSettings = runSettings,
                    preparedRunDependency = dependOn(prepareDeviceForRunTaskName),
                    xcodeEnvironmentDependency = dependOn(XcodeEnvironmentTask.Name),
                )
            }
        }
}
