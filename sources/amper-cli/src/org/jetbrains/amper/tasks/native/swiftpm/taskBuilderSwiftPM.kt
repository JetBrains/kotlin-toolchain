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
            tasks.registerTask {
                ResolveTransitiveSwiftPMDependenciesTask(
                    module = module,
                    transitiveSwiftPMDependenciesResolver = transitiveSwiftPMDependenciesResolver(),
                    taskOutputRoot = context.getTaskOutputPath(ResolveTransitiveSwiftPMDependenciesTask.Name(module))
                )
            }

            tasks.registerTask {
                DumpSwiftPMDependencyResolutionTask(
                    module = module,
                )
            }

            tasks.registerTask {
                InternalGenerateSwiftPMImportPackageTask(
                    module = module,
                    taskOutputRoot = context.getTaskOutputPath(InternalGenerateSwiftPMImportPackageTask.Name(module)),
                    incrementalCache = context.incrementalCache,
                )
            }

            tasks.registerTask {
                ComputeLocalPackageInputsTask(
                    module = module,
                    taskOutputRoot = context.getTaskOutputPath(ComputeLocalPackageInputsTask.Name(module)),
                    incrementalCache = context.incrementalCache,
                )
            }

            tasks.registerTask {
                FetchPackageTask(
                    module = module,
                    userCacheRoot = context.userCacheRoot,
                    taskOutputRoot = context.getTaskOutputPath(FetchPackageTask.Name(module)),
                    incrementalCache = context.incrementalCache,
                    xcodeEnvironmentDependency = dependOn(XcodeEnvironmentTask.Name),
                )
            }

            module.leafAppleFragments().groupBy {
                it.platform.xcodebuildPlatform
            }.forEach { [platform, fragments] ->
                tasks.registerTask {
                    SwiftPMImportTask(
                        module = module,
                        platform = platform,
                        targetFragments = fragments.toSet(),
                        taskOutputRoot = context.getTaskOutputPath(SwiftPMImportTask.Name(module, platform)),
                        incrementalCache = context.incrementalCache,
                        buildOutputRoot = context.buildOutputRoot,
                        userCacheRoot = context.userCacheRoot,
                        terminal = context.terminal,
                        xcodeEnvironmentDependency = dependOn(XcodeEnvironmentTask.Name),
                    )
                }
            }

            if (module.type == ProductType.IOS_APP) {
                tasks.registerTask {
                    XcodeWiredGenerateSwiftPMImportPackageTask(
                        module = module,
                        incrementalCache = context.incrementalCache,
                    )
                }

                tasks.registerTask {
                    IntegrateLinkagePackageIfNeededTask(
                        module = module,
                        terminal = context.terminal,
                        xcodeEnvironmentDependency = dependOn(XcodeEnvironmentTask.Name),
                    )
                }
            }
        }
}