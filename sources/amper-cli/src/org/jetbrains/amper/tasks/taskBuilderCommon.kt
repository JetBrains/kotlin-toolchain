/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks

import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskName
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.dr.resolver.ModuleDependencies
import org.jetbrains.amper.frontend.dr.resolver.flow.toResolutionPlatform
import org.jetbrains.amper.frontend.isArtifactSigningEnabled
import org.jetbrains.amper.frontend.isMavenLocal
import org.jetbrains.amper.frontend.isPublishingEnabled
import org.jetbrains.amper.frontend.publishingSettings
import org.jetbrains.amper.frontend.shouldPublishSourcesJars
import org.jetbrains.amper.maven.publish.isMultiplatformPublication
import org.jetbrains.amper.tasks.ProjectTasksBuilder.Companion.getTaskOutputPath
import org.jetbrains.amper.tasks.android.AndroidAarTask
import org.jetbrains.amper.tasks.compose.composeResourcesArchiveTaskName
import org.jetbrains.amper.tasks.js.JsCompileKlibTask
import org.jetbrains.amper.tasks.jvm.JvmClassesJarTask
import org.jetbrains.amper.tasks.metadata.AssembleAllMetadataTask
import org.jetbrains.amper.tasks.metadata.allMetadataFragments
import org.jetbrains.amper.tasks.native.CommonizeCInteropKlibsTask
import org.jetbrains.amper.tasks.native.CommonizeNativeDistributionTask
import org.jetbrains.amper.tasks.native.NativeCInteropGenerateKlibTask
import org.jetbrains.amper.tasks.native.NativeCompileKlibTask
import org.jetbrains.amper.tasks.native.ProvideKotlinNativeCompilerTask
import org.jetbrains.amper.tasks.native.canHaveCinterop
import org.jetbrains.amper.tasks.publication.MavenCentralPublishTask
import org.jetbrains.amper.tasks.publication.MavenPublishTask
import org.jetbrains.amper.tasks.publication.PrepareMavenCentralBundleTask
import org.jetbrains.amper.tasks.publication.SignMavenPublishablesTask
import org.jetbrains.amper.tasks.wasm.WasmJsCompileKlibTask
import org.jetbrains.amper.tasks.wasm.WasmWasiCompileKlibTask
import org.jetbrains.amper.util.BuildType

fun ProjectTasksBuilder.setupCommonTasks(moduleDependenciesMap: Map<AmperModule, ModuleDependencies>) {
    allFragments().forEach { fragment ->
        tasks.registerTask {
            DownloadCompilerPluginsTask(
                fragment = fragment,
                userCacheRoot = context.userCacheRoot,
                incrementalCache = context.incrementalCache,
            )
        }
    }
    allModules()
        .alsoPlatforms()
        .alsoTests()
        .withEach {
            val taskName = ResolveExternalDependenciesTask.Name(Compilation(module, platform, isTest))
            tasks.registerTask {
                ResolveExternalDependenciesTask(
                    module = module,
                    userCacheRoot = context.userCacheRoot,
                    incrementalCache = context.incrementalCache,
                    platform = platform,
                    isTest = isTest,
                    moduleDependencies = moduleDependenciesMap[module]!!,
                    taskName = taskName,
                )
            }
        }

    allFragments()
        // Metadata compilation is done for multi-platform main fragments (with some exceptions).
        // Metadata compilation is skipped for { jvm + android } and { wasmjs + wasmwasi } modules.
        .allMetadataFragments()
        .forEach {
            val taskName = MetadataCompileTask.Name(it)
            tasks.registerTask {
                val _ = dependOn(CommonizeNativeDistributionTask.Name)
                val allFragmentDependencies = with(ModuleDependencies) {
                    // todo (AB) : [AMPER-721] Check that native-only and mixed metadata-compilation
                    //  works with this compile dependencies classpath. Perhaps, all true native compile dependencies
                    //  should be used instead (including all transitive dependencies).
                    it.getSymbolsVisibilityFragmentsDependencies(moduleDependenciesMap[it.module]!!)
                }
                MetadataCompileTask(
                    taskName = taskName,
                    module = it.module,
                    moduleDependencies = moduleDependenciesMap[it.module]!!,
                    fragment = it,
                    userCacheRoot = context.userCacheRoot,
                    taskOutputRoot = context.getTaskOutputPath(taskName),
                    incrementalCache = context.incrementalCache,
                    tempRoot = context.projectTempRoot,
                    processRunner = context.processRunner,
                    compilerPluginsDependency = dependOn(DownloadCompilerPluginsTask.Name(it)),
                    nativeCompilerDependency = dependOn(ProvideKotlinNativeCompilerTask.Name(it.settings.kotlin.version)),
                    embeddableCompilerDependency = if (it.platforms.mapNotNull { platform -> platform.toResolutionPlatform() }
                            .any { platform -> platform.nativeTarget == null }
                    ) {
                        dependOn(ProvideEmbeddableKotlinCompilerTask.Name(it.settings.kotlin.version))
                    } else null,
                    metadataDependencies = allFragmentDependencies.map { dependency ->
                        dependOn(MetadataCompileTask.Name(dependency))
                    }.toList(),
                    cinteropDependencies = ([it] + allFragmentDependencies)
                        .map { fragment -> fragment.module }
                        .distinct()
                        .filter { module -> module.canHaveCinterop() }
                        .map { module -> dependOn(CommonizeCInteropKlibsTask.Name(module)) },
                )
            }
        }

    allModules()
        // Any KMP module containing common main fragment is subject of the KMP publication
        .filter { !it.isTest && it.module.isMultiplatformPublication() }
        .withEach {
            val taskName = AssembleAllMetadataTask.Name(module)
            tasks.registerTask {
                AssembleAllMetadataTask(
                    taskName = taskName,
                    module = module,
                    moduleDependencies = moduleDependenciesMap[module]!!,
                    userCacheRoot = context.userCacheRoot,
                    tempRoot = context.projectTempRoot,
                    taskOutputRoot = context.getTaskOutputPath(taskName),
                    incrementalCache = context.incrementalCache,
                    metadataDependencies = module.fragments
                        .asSequence()
                        .allMetadataFragments()
                        .map { dependOn(MetadataCompileTask.Name(it)) }
                        .toList(),
                    commonizedCinteropDependency = if (module.canHaveCinterop()) {
                        dependOn(CommonizeCInteropKlibsTask.Name(module))
                    } else null,
                )
            }
        }

    allModules()
        .alsoPlatforms()
        .withEach {
            val sourcesJarTaskName = SourcesJarTask.Name(Compilation(module, platform))
            tasks.registerTask {
                SourcesJarTask(
                    taskName = sourcesJarTaskName,
                    module = module,
                    platform = platform,
                    taskOutputRoot = context.getTaskOutputPath(sourcesJarTaskName),
                    incrementalCache = context.incrementalCache,
                )
            }
            val javadocJarTaskName = JavadocJarTask.Name(Compilation(module, platform))
            tasks.registerTask {
                JavadocJarTask(
                    taskName = javadocJarTaskName,
                    module = module,
                    platform = platform,
                    taskOutputRoot = context.getTaskOutputPath(javadocJarTaskName),
                    incrementalCache = context.incrementalCache,
                )
            }
        }

    allModules()
        .withEach {
            if (module.isPublishingEnabled()) {
                val prepareMavenPublishablesTaskName = PrepareMavenPublishablesTask.Name(module)
                tasks.registerTask {
                    val externalDependencies: MutableList<TaskDependency<ResolveExternalDependenciesTask.Result>> = []
                    // TODO: Make a sealed task result for this.
                    val publishableDependencies: MutableList<TaskDependency<TaskResult>> = []
                    module.leafPlatforms.forEach { platform ->
                        tasksWithPlatformSpecificPublishablesFor(platform).forEach { publishableTaskName ->
                            publishableDependencies += dependOn(publishableTaskName)
                        }
                        module.composeResourcesArchiveTaskName(platform)?.let { publishableTaskName ->
                            publishableDependencies += dependOn(publishableTaskName)
                        }
                        if (module.shouldPublishSourcesJars()) {
                            publishableDependencies += dependOn(SourcesJarTask.Name(Compilation(module, platform)))
                        }
                        publishableDependencies += dependOn(JavadocJarTask.Name(Compilation(module, platform)))
                        // we need dependencies to get publication coordinate overrides (e.g. -jvm variant)
                        externalDependencies += dependOn(
                            ResolveExternalDependenciesTask.Name(Compilation(module, platform, isTest = false))
                        )
                    }
                    if (module.isMultiplatformPublication()) {
                        publishableDependencies += dependOn(AssembleAllMetadataTask.Name(module))
                    }
                    PrepareMavenPublishablesTask(
                        taskName = prepareMavenPublishablesTaskName,
                        module = module,
                        taskOutputRoot = context.getTaskOutputPath(prepareMavenPublishablesTaskName),
                        incrementalCache = context.incrementalCache,
                        externalDependencies = externalDependencies,
                        publishableDependencies = publishableDependencies,
                    )
                }
                val signingEnabled = module.isArtifactSigningEnabled()
                val signMavenPublishablesTaskName = SignMavenPublishablesTask.Name(module)
                if (signingEnabled) {
                    tasks.registerTask {
                        SignMavenPublishablesTask(
                            taskName = signMavenPublishablesTaskName,
                            taskOutputRoot = context.getTaskOutputPath(signMavenPublishablesTaskName),
                            incrementalCache = context.incrementalCache,
                            publishablesDependency = dependOn(prepareMavenPublishablesTaskName),
                        )
                    }
                }

                if (module.publishingSettings.mavenCentral.enabled) {
                    val packageTaskName = PrepareMavenCentralBundleTask.Name(module)
                    tasks.registerTask {
                        PrepareMavenCentralBundleTask(
                            taskName = packageTaskName,
                            module = module,
                            incrementalCache = context.incrementalCache,
                            taskOutputRoot = context.getTaskOutputPath(packageTaskName),
                            publishablesDependency = dependOn(
                                if (signingEnabled) signMavenPublishablesTaskName else prepareMavenPublishablesTaskName
                            ),
                        )
                    }
                    tasks.registerTask {
                        MavenCentralPublishTask(
                            taskName = MavenCentralPublishTask.Name(module),
                            module = module,
                            bundleDependency = dependOn(packageTaskName),
                        )
                    }
                }

                val publishRepositories = module.mavenPublishRepositories
                for (repository in publishRepositories) {
                    tasks.registerTask {
                        MavenPublishTask(
                            taskName = MavenPublishTask.Name(module, repository.id),
                            module = module,
                            targetRepository = repository,
                            incrementalCache = context.incrementalCache,
                            terminal = context.terminal,
                            // Signatures are not needed in maven local, and requiring a signing key there is inconvenient
                            publishablesDependency = dependOn(
                                if (signingEnabled && !repository.isMavenLocal) {
                                    signMavenPublishablesTaskName
                                } else {
                                    prepareMavenPublishablesTaskName
                                }
                            ),
                        )
                    }
                }
            }
        }
}

// TODO We should probably use some task artifact type to represent publishables and avoid having to list them here
private fun ModuleSequenceCtx.tasksWithPlatformSpecificPublishablesFor(platform: Platform): List<TaskName<TaskResult>> = buildList {
    when (platform) {
        Platform.JVM -> add(JvmClassesJarTask.Name(Compilation(module, platform, isTest = false)))
        Platform.ANDROID -> add(AndroidAarTask.Name(Compilation(module, platform, isTest = false, BuildType.Release)))
        Platform.JS -> add(JsCompileKlibTask.Name(Compilation(module, platform, isTest = false)))
        Platform.WASM_JS -> add(WasmJsCompileKlibTask.Name(Compilation(module, platform, isTest = false)))
        Platform.WASM_WASI -> add(WasmWasiCompileKlibTask.Name(Compilation(module, platform, isTest = false)))
        Platform.LINUX_X64,
        Platform.LINUX_ARM64,
        Platform.TVOS_ARM64,
        Platform.TVOS_X64,
        Platform.TVOS_SIMULATOR_ARM64,
        Platform.MACOS_X64,
        Platform.MACOS_ARM64,
        Platform.IOS_ARM64,
        Platform.IOS_SIMULATOR_ARM64,
        Platform.IOS_X64,
        Platform.WATCHOS_ARM64,
        Platform.WATCHOS_ARM32,
        Platform.WATCHOS_DEVICE_ARM64,
        Platform.WATCHOS_SIMULATOR_ARM64,
        Platform.MINGW_X64,
        Platform.ANDROID_NATIVE_ARM32,
        Platform.ANDROID_NATIVE_ARM64,
        Platform.ANDROID_NATIVE_X64,
        Platform.ANDROID_NATIVE_X86 -> {
            add(NativeCompileKlibTask.Name(Compilation(module, platform, isTest = false, BuildType.Release)))
            add(NativeCInteropGenerateKlibTask.Name(Compilation(module, platform)))
        }
        Platform.COMMON,
        Platform.WEB,
        Platform.NATIVE,
        Platform.LINUX,
        Platform.APPLE,
        Platform.TVOS,
        Platform.MACOS,
        Platform.IOS,
        Platform.WATCHOS,
        Platform.MINGW,
        Platform.ANDROID_NATIVE,
            -> error("Platform $platform is not a leaf, yet appeared in leafPlatforms")
    }
}