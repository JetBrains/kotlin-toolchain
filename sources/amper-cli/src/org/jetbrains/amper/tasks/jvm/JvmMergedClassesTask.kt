/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.jvm

import org.jetbrains.amper.BuildPrimitives
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.Task
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.stdlib.io.path.clean
import org.jetbrains.amper.tasks.TaskOutputRoot
import org.jetbrains.amper.tasks.TaskResult
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.pathString

/**
 * Merges multiple output directories from [JvmClassesTask] into a single directory.
 * This is needed for Amper Plugin API which expects a single path for classes.
 */
class JvmMergedClassesTask(
    override val taskName: Name,
    val module: AmperModule,
    private val taskOutputRoot: TaskOutputRoot,
    private val incrementalCache: IncrementalCache,
) : Task<JvmMergedClassesTask.Result> {
    override val executionPool: ExecutionPool
        get() = ExecutionPool.IoIntensive

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): Result {
        val classesResults = dependenciesResult.filterIsInstance<JvmClassesTask.Result>()
        val inputDirs = classesResults.flatMap { it.runtimeClasspath }.filter { it.exists() }
        val outputDir = taskOutputRoot.path

        incrementalCache.execute(
            key = taskName.id.value,
            inputValues = mapOf("outputDir" to outputDir.pathString),
            inputFiles = inputDirs,
        ) {
            // TODO: Do it incrementally?
            outputDir.clean()
            inputDirs.forEach { inputDir ->
                BuildPrimitives.copy(from = inputDir, to = outputDir)
            }
            IncrementalCache.ExecutionResult(outputFiles = listOf(outputDir))
        }

        return Result(outputDir.toAbsolutePath(), module)
    }

    class Result(
        val path: Path,
        val module: AmperModule,
    ) : TaskResult

    class Name(compilation: Compilation) : CompilationTaskName<Result>(
        compilation = compilation,
        internalName = "mergedClasses",
        operationMoniker = "merging compiled classes",
    )
}
