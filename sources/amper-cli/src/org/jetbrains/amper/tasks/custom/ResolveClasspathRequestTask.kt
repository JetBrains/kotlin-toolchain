/*
 * Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.custom

import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.ModuleTaskName
import org.jetbrains.amper.engine.Task
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.plugins.TaskFromPluginDescription
import org.jetbrains.amper.stdlib.collections.joinToString
import org.jetbrains.amper.tasks.EmptyTaskResult
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.jvm.JvmClassesJarTask

/**
 * Resolves [TaskFromPluginDescription.ClasspathRequest].
 */
internal class ResolveClasspathRequestTask(
    override val taskName: Name,
    private val classpathRequest: TaskFromPluginDescription.ClasspathRequest,
) : Task<EmptyTaskResult> {
    override val executionPool: ExecutionPool
        get() = ExecutionPool.IoIntensive

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(
        dependenciesResult: List<TaskResult>,
    ): EmptyTaskResult {
        val resolvedFiles = buildList {
            dependenciesResult.forEach { result ->
                when(result) {
                    is JvmClassesJarTask.Result -> add(result.jarPath)
                    is ResolveCustomExternalDependenciesTask.Result -> addAll(result.resolvedFiles)
                    else -> error("Unexpected dependency: $result")
                }
            }
        }

        // Complete resolution
        classpathRequest.node.resolvedFiles = resolvedFiles

        return EmptyTaskResult
    }

    class Name(
        module: AmperModule,
        description: TaskFromPluginDescription,
        request: TaskFromPluginDescription.ClasspathRequest,
    ) : ModuleTaskName<EmptyTaskResult>(
        module = module,
        internalName = description.backendTaskId.value + "*resolve-${request.propertyLocation}",
        operationMoniker = "assembling classpath for `${request.propertyLocation.joinToString(".")}`",
    )
}