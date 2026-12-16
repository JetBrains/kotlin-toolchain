/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.engine

import org.jetbrains.amper.tasks.TaskResult

/**
 * An opaque typed dependency handle of a task on another task.
 *
 * It is created with [TaskDependencyBuilder.dependOn] while the dependent task is registered with
 * [TaskGraphBuilder.registerTask].
 *
 * A dependency whose [result] is never read is an ordering-only dependency.
 */
interface TaskDependency<out R : TaskResult>

/**
 * The result of the task described via the given [TaskDependency] instance.
 * Valid under the [TaskGraphExecutionContext] of the dependent task.
 *
 * @throws IllegalStateException if read in the [TaskGraphExecutionContext] of another task
 */
context(context: TaskGraphExecutionContext)
val <R : TaskResult> TaskDependency<R>.result: R
    get() = context.dependencyResultProvider.resultOf(this)

/**
 * Provides the results of the typed dependencies of the running task.
 */
interface DependencyResultProvider {
    /**
     * @throws IllegalStateException if [dependency] isn't a dependency of the running task
     */
    fun <R : TaskResult> resultOf(dependency: TaskDependency<R>): R
}

/**
 * Creates the [TaskDependency]s of the task that is being registered with [TaskGraphBuilder.registerTask].
 */
interface TaskDependencyBuilder {
    /**
     * Creates a dependency of the task that is being registered on the task with the given [name].
     * The returned [TaskDependency] must only be used by the task that is being registered.
     *
     * Calling this repeatedly with the same [name] is allowed; returned dependency handles are equivalent.
     *
     * @throws IllegalStateException if called after the registration has completed
     */
    fun <R : TaskResult> dependOn(name: TaskName<R>): TaskDependency<R>
}
