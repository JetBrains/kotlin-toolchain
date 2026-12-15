/*
 * Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.java

import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.Task
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.tasks.AbstractResolveJvmExternalDependenciesTask
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.jvm.JvmRuntimeClasspathTask
import java.nio.file.Path

internal class JavaAnnotationProcessorClasspathTask(
    override val taskName: Name,
) : Task<JavaAnnotationProcessorClasspathTask.Result> {
    override val executionPool: ExecutionPool
        get() = ExecutionPool.IoIntensive

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(
        dependenciesResult: List<TaskResult>
    ): Result = Result(
        processorClasspath = buildRuntimeClasspath(dependenciesResult),
    )

    private fun buildRuntimeClasspath(dependenciesResult: List<TaskResult>): List<Path> {
        val localProcessorsRuntimeClasspath = dependenciesResult.filterIsInstance<JvmRuntimeClasspathTask.Result>()
            .flatMap { it.jvmRuntimeClasspath }
        val externalProcessorDependencies =
            dependenciesResult.filterIsInstance<AbstractResolveJvmExternalDependenciesTask.Result>()
                .singleOrNull()
                ?.externalJars
                ?: error(
                    "${ResolveJavaAnnotationProcessorDependenciesTask::class.simpleName} result is not found in " +
                            "dependencies of ${JavaAnnotationProcessorClasspathTask::class.simpleName}"
                )

        return (localProcessorsRuntimeClasspath + externalProcessorDependencies).distinct()
    }

    class Result(
        val processorClasspath: List<Path>,
    ) : TaskResult

    class Name(compilation: Compilation) : CompilationTaskName<Result>(
        compilation = compilation,
        internalName = "javaAnnotationProcessorClasspath",
        operationMoniker = "assembling Java annotation processors classpath",
    )
}