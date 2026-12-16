/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.jvm

import com.github.ajalt.mordant.terminal.Terminal
import org.jetbrains.amper.ProcessRunner
import org.jetbrains.amper.cli.context.AmperProjectRoot
import org.jetbrains.amper.cli.context.AmperProjectTempRoot
import org.jetbrains.amper.cli.userReadableError
import org.jetbrains.amper.core.AmperUserCacheRoot
import org.jetbrains.amper.engine.RunTask
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.TaskName
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.jdk.provisioning.Jdk
import org.jetbrains.amper.jdk.provisioning.JdkProvider
import org.jetbrains.amper.jvm.getEffectiveJvmMainClass
import org.jetbrains.amper.problems.reporting.ProblemReporter
import org.jetbrains.amper.processes.ArgsMode
import org.jetbrains.amper.processes.ProcessInput
import org.jetbrains.amper.processes.output.ProcessOutputMode
import org.jetbrains.amper.processes.runJava
import org.jetbrains.amper.tasks.EmptyTaskResult
import org.jetbrains.amper.tasks.JvmMainRunSettings
import org.jetbrains.amper.tasks.TaskResult
import java.nio.file.Path

internal abstract class AbstractJvmRunTask(
    override val taskName: TaskName<EmptyTaskResult>,
    override val module: AmperModule,
    protected val userCacheRoot: AmperUserCacheRoot,
    protected val projectRoot: AmperProjectRoot,
    protected val tempRoot: AmperProjectTempRoot,
    protected val terminal: Terminal,
    protected val runSettings: JvmMainRunSettings,
    protected val incrementalCache: IncrementalCache?,
    protected val jdkProvider: JdkProvider,
    private val processRunner: ProcessRunner,
    private val runtimeClasspathDependency: TaskDependency<JvmRuntimeClasspathTask.Result>?,
    // TODO: For hot reload, extract the JBR provisioning into the task as well; this becomes non-null.
    private val jdkDependency: TaskDependency<ProvideJdkTask.Result>?,
) : RunTask<EmptyTaskResult> {
    override val platform = Platform.JVM
    protected val fragments = module.fragments.filter { !it.isTest && it.platforms.contains(Platform.JVM) }

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): EmptyTaskResult {
        val result = processRunner.runJava(
            jdk = getJdk(),
            workingDir = runSettings.workingDir,
            mainClass = getMainClass(),
            classpath = getClasspath(),
            programArgs = runSettings.programArgs,
            argsMode = ArgsMode.ArgFile(tempRoot = tempRoot),
            jvmArgs = getJvmArgs(),
            outputMode = ProcessOutputMode.Inherit, // safe because the progress widget is hidden for run tasks
            input = ProcessInput.Inherit,
        )

        if (result.exitCode.value != 0) {
            userReadableError(
                message = "Process failed with exit code ${result.exitCode}",
                exitCode = result.exitCode.value,
            )
        }

        return EmptyTaskResult
    }

    context(executionContext: TaskGraphExecutionContext)
    protected open suspend fun getJdk(): Jdk = jdkDependency?.result?.jdk
        ?: error("Could not find a single ${ProvideJdkTask.Result::class.simpleName} in dependencies of ${taskName.id.value}")

    context(_: ProblemReporter, executionContext: TaskGraphExecutionContext)
    protected open suspend fun getJvmArgs(): List<String> = buildList {
        if (fragments.any { it.settings.ktor.enabled }) {
            add("-Dio.ktor.development=true")
        }
        add("-ea")
        addAll(runSettings.userJvmArgs)
    }

    context(executionContext: TaskGraphExecutionContext)
    protected open suspend fun getClasspath(): List<Path> = runtimeClasspathDependency?.result?.jvmRuntimeClasspath
        ?: error("Could not find a single ${JvmRuntimeClasspathTask.Result::class.simpleName} in dependencies of ${taskName.id.value}")

    protected open suspend fun getMainClass(): String =
        runSettings.userJvmMainClass ?: fragments.getEffectiveJvmMainClass()
}
