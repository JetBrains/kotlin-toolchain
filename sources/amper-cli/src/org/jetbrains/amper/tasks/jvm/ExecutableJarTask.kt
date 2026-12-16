/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.jvm

import nl.adaptivity.xmlutil.core.impl.multiplatform.name
import org.jetbrains.amper.core.AmperUserCacheRoot
import org.jetbrains.amper.core.extract.extractFileToCacheLocation
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.PackageTask
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.executablejar.writeExecutableJar
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.FileContentProvider
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.findEffectiveJvmMainClass
import org.jetbrains.amper.frontend.jvmSettings
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.incrementalcache.executeForFiles
import org.jetbrains.amper.run.ToolingArtifactsDownloader
import org.jetbrains.amper.tasks.PackageTaskResult
import org.jetbrains.amper.tasks.TaskOutputRoot
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.util.BuildType
import java.nio.file.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.div

/**
 * Task that creates an executable jar.
 */
class ExecutableJarTask internal constructor(
    override val taskName: Name,
    override val module: AmperModule,
    val incrementalCache: IncrementalCache,
    val userCacheRoot: AmperUserCacheRoot,
    private val taskOutputRoot: TaskOutputRoot,
    private val compile: TaskDependency<JvmCompileTask.Result>,
    private val runtimeClasspath: TaskDependency<JvmRuntimeClasspathTask.Result>,
) : PackageTask<ExecutableJarTask.Result> {
    override val executionPool: ExecutionPool
        get() = ExecutionPool.IoIntensive

    private val artifactsDownloader = ToolingArtifactsDownloader(userCacheRoot, incrementalCache)

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): Result {
        check(module.type.isApplication()) { "Illegal module type for ${ExecutableJarTask::class.name}: ${module.type}" }
        val mainClass = context(FileContentProvider.FromDisk) {
            module.fragments.filter { !it.isTest }.findEffectiveJvmMainClass()
        }

        val compiledClasses = compile.result.classesOutputRoots
        val runtimeDependencies = runtimeClasspath.result.jvmRuntimeClasspath

        val jvmRelease = module.jvmSettings.let { it.release ?: it.jdk.version }
        val springBootLoaderJar = artifactsDownloader.downloadSpringBootLoader(jvmRelease)
        val springBootLoaderJarUnpacked = extractFileToCacheLocation(springBootLoaderJar, userCacheRoot)

        val outputJarPath = taskOutputRoot.path / "${module.userReadableName}-jvm-executable.jar"

        incrementalCache.executeForFiles(
            key = taskName.id.value,
            inputValues = mapOf("mainClass" to mainClass.toString()),
            inputFiles = buildList {
                addAll(compiledClasses)
                addAll(runtimeDependencies)
                add(springBootLoaderJarUnpacked)
            },
        ) {
            outputJarPath.createParentDirectories().writeExecutableJar(
                compiledClasses = compiledClasses,
                runtimeDependencies = runtimeDependencies,
                springBootLoaderJarUnpacked = springBootLoaderJarUnpacked,
                mainClass = mainClass,
            )
            [outputJarPath]
        }
        return Result(outputJarPath)
    }

    override val platform: Platform
        get() = Platform.JVM

    override val buildType: BuildType
        get() = BuildType.Release

    override val format: PackageTask.Format
        get() = PackageTask.Format.ExecutableJar

    class Result(val jarPath: Path) : PackageTaskResult {
        override val packagePaths: List<Path>
            get() = listOf(jarPath)
    }

    class Name(compilation: Compilation) : CompilationTaskName<Result>(
        compilation = compilation,
        internalName = "executableJar",
        operationMoniker = "writing executable JAR",
    )
}
