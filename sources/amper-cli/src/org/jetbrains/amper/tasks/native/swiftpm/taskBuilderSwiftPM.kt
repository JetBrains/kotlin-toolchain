/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.native.swiftpm

import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.isDescendantOf
import org.jetbrains.amper.frontend.schema.ProductType
import org.jetbrains.amper.tasks.ProjectTasksBuilder
import org.jetbrains.amper.tasks.ProjectTasksBuilder.Companion.getTaskOutputPath
import org.jetbrains.amper.tasks.ios.XcodeEnvironmentTask

fun ProjectTasksBuilder.setupSwiftPMTasks() {
    /**
     * FIXME: Discuss what's should be the host handling
     * if (SystemInfo.CurrentHost... == macos) {
     */
    allModules()
        .filter { (module) -> module.leafPlatforms.any { it.isDescendantOf(Platform.APPLE) }  }
        .withEach {
            val resolveTaskName = ResolveTransitiveSwiftPMDependenciesTask.Name(module)
            tasks.registerTask(
                task = ResolveTransitiveSwiftPMDependenciesTask(
                    module = module,
                    transitiveSwiftPMDependenciesResolver = transitiveSwiftPMDependenciesResolver(),
                    taskOutputRoot = context.getTaskOutputPath(resolveTaskName)
                )
            )

            tasks.registerTask(
                task = DumpSwiftPMDependencyResolutionTask(
                    module = module,
                )
            )

            val internalPackageGenTaskName = InternalGenerateSwiftPMImportPackageTask.Name(module)
            tasks.registerTask(
                task = InternalGenerateSwiftPMImportPackageTask(
                    module = module,
                    taskOutputRoot = context.getTaskOutputPath(internalPackageGenTaskName),
                    incrementalCache = context.incrementalCache,
                )
            )

            val computeLocalPackageDependenciesTaskName = ComputeLocalPackageInputsTask.Name(module)
            tasks.registerTask(
                task = ComputeLocalPackageInputsTask(
                    module = module,
                    taskOutputRoot = context.getTaskOutputPath(computeLocalPackageDependenciesTaskName),
                    incrementalCache = context.incrementalCache,
                )
            )

            val fetchPackageTaskName = FetchPackageTask.Name(module)
            tasks.registerTask(
                task = FetchPackageTask(
                    module = module,
                    userCacheRoot = context.userCacheRoot,
                    taskOutputRoot = context.getTaskOutputPath(fetchPackageTaskName),
                    incrementalCache = context.incrementalCache,
                ),
                dependsOn = XcodeEnvironmentTask.Name,
            )

            module.leafAppleFragments().groupBy {
                it.platform.xcodebuildPlatform
            }.forEach { [platform, fragments] ->
                val importTaskName = SwiftPMImportTask.Name(module, platform)
                tasks.registerTask(
                    task = SwiftPMImportTask(
                        module = module,
                        platform = platform,
                        targetFragments = fragments.toSet(),
                        taskOutputRoot = context.getTaskOutputPath(importTaskName),
                        incrementalCache = context.incrementalCache,
                        buildOutputRoot = context.buildOutputRoot,
                        userCacheRoot = context.userCacheRoot,
                        terminal = context.terminal,
                    ),
                    dependsOn = XcodeEnvironmentTask.Name,
                )
            }

            if (module.type == ProductType.IOS_APP) {
                tasks.registerTask(
                    task = XcodeWiredGenerateSwiftPMImportPackageTask(
                        module = module,
                        incrementalCache = context.incrementalCache,
                    )
                )

                tasks.registerTask(
                    task = IntegrateLinkagePackageIfNeededTask(
                        module = module,
                        terminal = context.terminal,
                    ),
                    dependsOn = XcodeEnvironmentTask.Name,
                )
            }
        }
}