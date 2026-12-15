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
        tasks.registerTask(
            XcodeEnvironmentTask(
                processRunner = context.processRunner,
            )
        )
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
            tasks.registerTask(
                task = IosKotlinTestTask(
                    taskName = IosKotlinTestTask.Name(Compilation(module, platform, isTest = false, buildType)),
                    module = module,
                    runSettings = runSettings,
                    platform = platform,
                    buildType = buildType,
                    processRunner = context.processRunner,
                ),
                dependsOn = [
                    NativeLinkTask.Name.Link(Compilation(module, platform, isTest = true, buildType)),
                    XcodeEnvironmentTask.Name,
                ]
            )
        }

    allModules()
        .filterModuleType { it == ProductType.IOS_APP }
        .withEach {
            val manageXcodeProjectTaskName = ManageXCodeProjectTask.Name(module)
            tasks.registerTask(
                task = ManageXCodeProjectTask(
                    taskName = manageXcodeProjectTaskName,
                    module = module,
                    terminal = context.terminal,
                ),
                dependsOn = [
                    XcodeEnvironmentTask.Name,
                ]
            )
            tasks.registerTask(
                task = PrepareIOSPlatformTask(
                    taskName = PrepareIOSPlatformTask.Name(module),
                    terminal = context.terminal,
                    module = module,
                ),
                dependsOn = [
                    manageXcodeProjectTaskName,
                    XcodeEnvironmentTask.Name,
                ],
            )
        }

    allModules()
        .alsoPlatforms(Platform.IOS)
        .filterModuleType { it == ProductType.IOS_APP }
        .withEach {
            val taskName = IosComposeResourcesTask.Name(Compilation(module, platform))
            tasks.registerTask(
                task = IosComposeResourcesTask(
                    taskName = taskName,
                    leafFragment = module.leafFragments.single {
                        it.platform == platform && !it.isTest
                    },
                    moduleDependencies = moduleDependenciesMap[module]!!,
                    incrementalCache = context.incrementalCache,
                    taskOutputRoot = context.getTaskOutputPath(taskName),
                    userCacheRoot = context.userCacheRoot,
                ),
                // to get the archives with KMP resources of the external dependencies
                dependsOn = [ResolveExternalDependenciesTask.Name(Compilation(module, platform, isTest = false))],
            )
        }

    allModules()
        .alsoPlatforms(Platform.IOS)
        .alsoBuildTypes()
        .filterModuleType { it == ProductType.IOS_APP }
        .withEach {
            val preBuildTaskName = IosPreBuildTask.Name(Compilation(module, platform, false, buildType))
            tasks.registerTask(
                task = IosPreBuildTask(
                    module = module,
                    taskName = preBuildTaskName,
                ),
                dependsOn = listOf(
                    IosComposeResourcesTask.Name(Compilation(module, platform)),
                    NativeLinkTask.Name.Framework(Compilation(module, platform, isTest = false, buildType)),
                ),
            )

            val buildTaskName = IosBuildTask.Name(Compilation(module, platform, isTest = false, buildType))
            tasks.registerTask(
                task = IosBuildTask(
                    platform = platform,
                    module = module,
                    buildType = buildType,
                    userCacheRoot = context.userCacheRoot,
                    taskOutputPath = context.getTaskOutputPath(buildTaskName),
                    taskName = buildTaskName,
                    processRunner = context.processRunner,
                    terminal = context.terminal,
                    buildSettingsResolution = xcodeBuildSettingsResolution,
                ),
                dependsOn = [
                    preBuildTaskName,
                    // This goes here instead of pre-build because if the build is run from xcode, then managing the
                    // project won't help much anyway.
                    ManageXCodeProjectTask.Name(module),
                    PrepareIOSPlatformTask.Name(module),
                    XcodeEnvironmentTask.Name,
                ],
            )

            if (platform == Platform.IOS_ARM64) {
                val archiveTaskName = IosArchiveTask.Name(Compilation(module, platform, isTest = false, buildType))
                tasks.registerTask(
                    task = IosArchiveTask(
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
                    ),
                    dependsOn = listOfNotNull(
                        preBuildTaskName,
                        xcodeBuildSettingsResolution.taskDependency(module),
                        PrepareIOSPlatformTask.Name(module),
                        XcodeEnvironmentTask.Name,
                    ),
                )

                val packageIpaTaskName = IosPackageIpaTask.Name(Compilation(module, platform, isTest = false, buildType))
                tasks.registerTask(
                    task = IosPackageIpaTask(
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
                    ),
                    // The archive is shared with the publish task; export remains specific to IPA packaging.
                    dependsOn = listOfNotNull(
                        archiveTaskName,
                        xcodeBuildSettingsResolution.taskDependency(module),
                        PrepareIOSPlatformTask.Name(module),
                        XcodeEnvironmentTask.Name,
                    ),
                )
                val publication = publishSettings.ios
                if (buildType == BuildType.Release && publication?.module == module) {
                    val publishTaskName = IosPublishToTestflightTask.Name(Compilation(module, platform, isTest = false, buildType))
                    tasks.registerTask(
                        task = IosPublishToTestflightTask(
                            taskName = publishTaskName,
                            settings = publication,
                            taskOutputPath = context.getTaskOutputPath(publishTaskName),
                            userCacheRoot = context.userCacheRoot,
                            processRunner = context.processRunner,
                            terminal = context.terminal,
                        ),
                        dependsOn = [archiveTaskName, XcodeEnvironmentTask.Name],
                    )
                }
            }

            val prepareDeviceForRunTaskName = IosPrepareDeviceForRunTask.Name(Compilation(module, platform, isTest = false, buildType))
            tasks.registerTask(
                task = IosPrepareDeviceForRunTask(
                    taskName = prepareDeviceForRunTaskName,
                    platform = platform,
                    processRunner = context.processRunner,
                    buildType = buildType,
                    buildSettingsResolution = xcodeBuildSettingsResolution,
                    runSettings = runSettings,
                ),
                dependsOn = listOfNotNull(
                    buildTaskName,
                    xcodeBuildSettingsResolution.taskDependency(module),
                    PrepareIOSPlatformTask.Name(module),
                    XcodeEnvironmentTask.Name,
                )
            )
            tasks.registerTask(
                task = IosRunTask(
                    taskName = IosRunTask.Name(Compilation(module, platform, isTest = false, buildType)),
                    platform = platform,
                    buildType = buildType,
                    module = module,
                    processRunner = context.processRunner,
                    terminal = context.terminal,
                    runSettings = runSettings,
                ),
                dependsOn = [
                    prepareDeviceForRunTaskName,
                    XcodeEnvironmentTask.Name,
                ]
            )
        }
}
