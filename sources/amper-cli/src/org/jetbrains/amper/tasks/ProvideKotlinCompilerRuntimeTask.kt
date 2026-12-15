/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks

import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.ProjectTaskName
import org.jetbrains.amper.engine.Task
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.jdk.provisioning.Jdk
import org.jetbrains.amper.jdk.provisioning.JdkProvider
import org.jetbrains.amper.jvm.FreestandingJdkProvisioning
import org.jetbrains.amper.jvm.getDefaultJdk

internal class ProvideKotlinCompilerRuntimeTask(private val jdkProvider: JdkProvider) : Task<ProvideKotlinCompilerRuntimeTask.Result> {
    override val executionPool: ExecutionPool
        get() = ExecutionPool.IoIntensive

    override val taskName: Name = Name

    @OptIn(FreestandingJdkProvisioning::class)
    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): Result = Result(
        context(executionContext.problemReporter, executionContext.eventSink) {
            jdkProvider.getDefaultJdk()
        }
    )

    class Result(val jdk: Jdk) : TaskResult

    object Name : ProjectTaskName<Result>(
        internalName = "provideKotlinCompilerRuntime",
        operationMoniker = "provisioning runtime for Kotlin compiler",
    )
}