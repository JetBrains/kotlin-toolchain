/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks

import io.opentelemetry.api.GlobalOpenTelemetry
import org.jetbrains.amper.cli.context.ProjectCliContext
import org.jetbrains.amper.engine.TaskGraph
import org.jetbrains.amper.engine.TaskGraphBuilder
import org.jetbrains.amper.engine.TaskName
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Model
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.dr.resolver.AmperResolutionSettings
import org.jetbrains.amper.frontend.dr.resolver.ModuleDependencies
import org.jetbrains.amper.frontend.isParentOf
import org.jetbrains.amper.frontend.project.getTaskOutputRoot
import org.jetbrains.amper.frontend.schema.ProductType
import org.jetbrains.amper.tasks.android.setupAndroidTasks
import org.jetbrains.amper.tasks.compose.setupComposeTasks
import org.jetbrains.amper.tasks.custom.setupTasksFromPlugins
import org.jetbrains.amper.tasks.ios.XcodeBuildSettingsResolution
import org.jetbrains.amper.tasks.ios.setupIosTasks
import org.jetbrains.amper.tasks.java.setupJavaAnnotationProcessingTasks
import org.jetbrains.amper.tasks.js.setupJsTasks
import org.jetbrains.amper.tasks.jvm.ProvideJdkTask
import org.jetbrains.amper.tasks.jvm.ProvideKotlinToolchainsTask
import org.jetbrains.amper.tasks.jvm.setupJvmTasks
import org.jetbrains.amper.tasks.ksp.setupKspTasks
import org.jetbrains.amper.tasks.maven.setupMavenCompatibilityTasks
import org.jetbrains.amper.tasks.native.ProvideKotlinNativeCompilerTask
import org.jetbrains.amper.tasks.native.setupNativeTasks
import org.jetbrains.amper.tasks.native.swiftpm.setupSwiftPMTasks
import org.jetbrains.amper.tasks.wasm.setupWasmJsTasks
import org.jetbrains.amper.tasks.wasm.setupWasmWasiTasks
import org.jetbrains.amper.util.BuildType

data class ModuleSequenceCtx(
    val module: AmperModule,
    val moduleDependencies: ModuleDependencies,
    val platform: Platform = Platform.COMMON,
    val isTest: Boolean = false,
    val buildType: BuildType = BuildType.Debug,
)

class ProjectTasksBuilder(
    val context: ProjectCliContext,
    val model: Model,
    val runSettings: AllRunSettings,
    val cinteropGenSettings: CinteropGenSettings,
    val includePluginTasks: Boolean,
    val xcodeBuildSettingsResolution: XcodeBuildSettingsResolution,
    val packageSettings: PackageSettings = PackageSettings(),
    val publishSettings: PublishSettings = PublishSettings(),
) {
    val tasks = TaskGraphBuilder()

    fun build(): TaskGraph {
        setupJdkTasks()
        setupKotlinCompilerProvisioningTasks()
        setupCommonTasks(moduleDependenciesMap)
        setupJvmTasks(moduleDependenciesMap)
        setupMavenCompatibilityTasks()
        setupAndroidTasks(moduleDependenciesMap)
        setupNativeTasks(moduleDependenciesMap)
        setupSwiftPMTasks()
        setupWasmJsTasks(moduleDependenciesMap)
        setupWasmWasiTasks()
        setupJsTasks()
        setupIosTasks(moduleDependenciesMap)
        setupKspTasks(moduleDependenciesMap)
        setupJavaAnnotationProcessingTasks()
        setupComposeTasks()
        setupAmperPluginTasks()
        setupTasksFromPlugins(moduleDependenciesMap)
        return tasks.build()
    }

    /**
     * Registers project-scoped JDK provisioning tasks: one for each distinct JDK settings used across the project.
     */
    private fun setupJdkTasks() {
        allFragments()
            .map { it.settings.jvm.jdk }
            .distinctBy { ProvideJdkTask.Name(it).id }
            .forEach { jdkSettings ->
                tasks.registerTask {
                    ProvideJdkTask(jdkSettings = jdkSettings, jdkProvider = context.jdkProvider)
                }
            }
    }

    private fun setupKotlinCompilerProvisioningTasks() {
        tasks.registerTask {
            ProvideKotlinCompilerRuntimeTask(context.jdkProvider)
        }
        allFragments()
            .map { it.settings.kotlin.version }
            .distinct()
            .forEach { kotlinVersion ->
                // We don't bother looking at platforms;
                // some tasks may be unused if there is no matching fragment for this version.
                tasks.registerTask {
                    ProvideKotlinNativeCompilerTask(
                        kotlinVersion = kotlinVersion,
                        userCacheRoot = context.userCacheRoot,
                        compilerRuntime = dependOn(ProvideKotlinCompilerRuntimeTask.Name),
                    )
                }
                tasks.registerTask {
                    ProvideKotlinToolchainsTask(kotlinVersion, context.userCacheRoot, context.incrementalCache)
                }
                tasks.registerTask {
                    ProvideEmbeddableKotlinCompilerTask(
                        version = kotlinVersion,
                        userCacheRoot = context.userCacheRoot,
                        incrementalCache = context.incrementalCache,
                        compilerRuntime = dependOn(ProvideKotlinCompilerRuntimeTask.Name),
                    )
                }
            }
    }

    val moduleDependenciesMap by lazy {
        with(ModuleDependencies) {
            val resolutionSettings =
                AmperResolutionSettings(context.userCacheRoot, context.incrementalCache, GlobalOpenTelemetry.get())
            model.moduleDependencies(resolutionSettings).associateBy { it.module }
        }
    }

    fun allFragments() = model.modules.asSequence().flatMap { it.fragments }

    fun allModules() = model.modules.asSequence().map { ModuleSequenceCtx(it, moduleDependenciesMap[it]!!) }

    fun Sequence<ModuleSequenceCtx>.alsoPlatforms(parent: Platform? = null) = flatMap { ctx ->
        ctx.module.leafPlatforms.filter { parent?.isParentOf(it) ?: true }.map { ctx.copy(platform = it) }
    }

    fun Sequence<ModuleSequenceCtx>.alsoTests() = flatMap {
        listOf(it.copy(isTest = false), it.copy(isTest = true))
    }

    fun Sequence<ModuleSequenceCtx>.alsoBuildTypes(buildTypes: List<BuildType> = BuildType.entries) =
        flatMap { ctx -> buildTypes.map { ctx.copy(buildType = it) } }

    fun Sequence<ModuleSequenceCtx>.filterModuleType(type: (ProductType) -> Boolean) =
        filter { type(it.module.type) }

    inline fun <T> Sequence<T>.withEach(block: T.() -> Unit) = forEach(block)

    companion object {

        internal val Boolean.testSuffix: String
            get() = if (this) "Test" else ""

        /**
         * The method is public, but a caveat applies: a task should not know about an output path of other tasks.
         * All interaction between tasks should be around passing typed value in TaskResult inheritor,
         * task properties, or module properties
         */
        fun ProjectCliContext.getTaskOutputPath(taskName: TaskName<TaskResult>): TaskOutputRoot =
            TaskOutputRoot(path = projectContext.getTaskOutputRoot(taskName.id))
    }
}
