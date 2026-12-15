/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.engine

import org.jetbrains.amper.frontend.TaskId
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.artifacts.api.Artifact
import org.jetbrains.amper.tasks.artifacts.api.ArtifactSelector
import org.jetbrains.amper.tasks.artifacts.api.ArtifactTask
import org.jetbrains.amper.tasks.artifacts.api.Quantifier

class TaskGraphBuilder {
    // do not give access to the graph while it's being built
    private val taskRegistry = mutableMapOf<TaskId, Task<*>>()
    private val dependencies = mutableMapOf<TaskId, MutableSet<TaskId>>()
    private val builtinArtifacts = mutableListOf<Artifact>()

    /**
     * Registers the task that [create] returns, and returns its name.
     *
     * The task gets the results of its dependencies through the [TaskDependency]s that [create] obtains with
     * [TaskDependencyBuilder.dependOn]. Each of them adds a dependency edge.
     *
     * @throws IllegalStateException if a task with the same name is already registered.
     */
    internal fun <R : TaskResult> registerTask(create: TaskDependencyBuilder.() -> Task<R>): TaskName<R> {
        val dependencyBuilder = DependencyBuilderImpl()
        val task = dependencyBuilder.use {
            create(it)
        }
        registerTaskImpl(task, dependencyBuilder.createdDependencies)
        return task.taskName
    }

    fun registerTask(task: Task<*>, dependsOn: List<TaskName<*>> = []) =
        registerTaskImpl(task, dependsOn.mapTo(mutableSetOf()) { it.id })

    private fun registerTaskImpl(task: Task<*>, dependsOn: MutableSet<TaskId>) {
        if (taskRegistry.contains(task.id)) {
            error("Task '${task.id.value}' already exists")
        }
        taskRegistry[task.id] = task
        dependencies[task.id] = dependsOn
    }

    fun registerTask(task: Task<*>, dependsOn: TaskName<*>) = registerTask(task = task, dependsOn = [dependsOn])

    /**
     * Registers a "builtin" artifact that is not built by any task but is expected to be already present
     * in the filesystem, e.g., a Kotlin source directory for the user-provided sources.
     */
    fun registerBuiltinArtifact(artifact: Artifact) {
        builtinArtifacts += artifact
    }

    fun build(): TaskGraph {
        autoWireTaskDependencies()
        return TaskGraph(nameToTask = taskRegistry.toMap(), dependencies = dependencies.toMap())
    }

    private fun autoWireTaskDependencies() {
        val artifactTasks = taskRegistry.values.filterIsInstance<ArtifactTask<*>>()
        val builtBy = artifactTasks.flatMap { artifactTask ->
            artifactTask.produces.map { it to artifactTask }
        }

        builtBy.groupBy(
            keySelector = { [artifact, _] -> artifact.path.normalize() },
            valueTransform = { [_, task] -> task },
        ).forEach { [path, tasks] ->
            if (tasks.size > 1) {
                error("Artifact with $path is built by multiple tasks: ${tasks.map { it.taskName }}")
            }
        }

        artifactTasks.forEach { artifactTask ->
            val taskDependencies = mutableSetOf<ArtifactTask<*>>()
            val resolvedConsumes = mutableMapOf<ArtifactSelector<*, *>, List<Artifact>>()

            artifactTask.consumes.forEach { query ->
                val matchedArtifacts = mutableListOf<Artifact>()
                for ([artifact, task] in builtBy) if (query.matches(artifact)) {
                    taskDependencies += task
                    matchedArtifacts += artifact
                }
                for (artifact in builtinArtifacts) if (query.matches(artifact)) {
                    matchedArtifacts += artifact
                }
                resolvedConsumes[query] = matchedArtifacts
            }
            resolvedConsumes.forEach { [selector, resolved] ->
                when (selector.quantifier) {
                    Quantifier.Single -> check(resolved.size == 1) { "Expected $selector, got ${resolved.size} artifacts" }
                    Quantifier.SingleOrNone -> check(resolved.size == 1 || resolved.isEmpty()) { "Expected $selector, got ${resolved.size} artifacts" }
                    Quantifier.AtLeastOne -> check(resolved.isNotEmpty()) { "Expected $selector, got ${resolved.size} artifacts" }
                    Quantifier.AnyOrNone -> Unit // always okay
                }
            }
            artifactTask.injectConsumes(resolvedConsumes)
            taskDependencies.mapTo(
                destination = dependencies.getOrPut(artifactTask.id, ::mutableSetOf),
                transform = ArtifactTask<*>::id,
            )
        }
    }
}

/**
 * The [DependencyResultProvider] of the running task, which provides the [results] of its typed dependencies.
 */
class MapDependencyResultProvider(
    private val results: Map<TaskId, TaskResult>,
) : DependencyResultProvider {
    override fun <R : TaskResult> resultOf(dependency: TaskDependency<R>): R {
        require(dependency is TaskDependencyImpl<R>) { "Unknown dependency type" }
        val result = results[dependency.name.id] ?: error("Unknown dependency ${dependency.name}")
        @Suppress("UNCHECKED_CAST")
        return result as R
    }
}

private class DependencyBuilderImpl : TaskDependencyBuilder, AutoCloseable {
    private var closed = false
    val createdDependencies: MutableSet<TaskId> = []

    override fun <R : TaskResult> dependOn(name: TaskName<R>): TaskDependency<R> {
        check(!closed) {
            "Dependencies can only be created while a task is being registered"
        }
        createdDependencies += name.id
        return TaskDependencyImpl(name)
    }

    override fun close() {
        closed = true
    }
}

private class TaskDependencyImpl<R : TaskResult>(val name: TaskName<R>) : TaskDependency<R>
