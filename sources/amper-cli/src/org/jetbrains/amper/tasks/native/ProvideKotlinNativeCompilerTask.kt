/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.native

import org.jetbrains.amper.compilation.KotlinNativeCompiler
import org.jetbrains.amper.core.AmperUserCacheRoot
import org.jetbrains.amper.core.downloader.Downloader
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.ProjectTaskName
import org.jetbrains.amper.engine.Task
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.frontend.schema.KotlinVersion
import org.jetbrains.amper.kotlin.native.downloadAndExtractKotlinNative
import org.jetbrains.amper.tasks.ProvideKotlinCompilerRuntimeTask
import org.jetbrains.amper.tasks.TaskResult

internal class ProvideKotlinNativeCompilerTask(
    private val kotlinVersion: KotlinVersion,
    private val userCacheRoot: AmperUserCacheRoot,
    private val compilerRuntime: TaskDependency<ProvideKotlinCompilerRuntimeTask.Result>,
) : Task<ProvideKotlinNativeCompilerTask.Result> {
    override val executionPool: ExecutionPool
        get() = ExecutionPool.IoIntensive

    override val taskName: Name = Name(kotlinVersion)

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): Result {
        val jdk = compilerRuntime.result.jdk
        // TODO: Should we use KONAN_DATA_DIR here instead of Amper user cache folder? See AMPER-5319.
        val konanDistribution = context(executionContext.eventSink) {
            Downloader.downloadAndExtractKotlinNative(kotlinVersion.notation, userCacheRoot)
                ?: error("kotlin native compiler is not available for the current platform")
        }
        return Result(
            kotlinVersion = kotlinVersion,
            compiler = KotlinNativeCompiler(konanDistribution, jdk),
        )
    }

    class Result(
        val kotlinVersion: KotlinVersion,
        val compiler: KotlinNativeCompiler,
    ) : TaskResult

    class Name(kotlinVersion: KotlinVersion) : ProjectTaskName<Result>(
        internalName = "provideKotlinNativeCompiler${kotlinVersion.notation}",
        operationMoniker = "provisioning Kotlin/Native compiler ${kotlinVersion.notation}",
    )
}

internal fun List<TaskResult>.requireKotlinNativeCompiler(kotlinVersion: KotlinVersion): KotlinNativeCompiler =
    filterIsInstance<ProvideKotlinNativeCompilerTask.Result>()
        .singleOrNull { it.kotlinVersion == kotlinVersion }
        ?.compiler
        ?: error("Kotlin/Native compiler task result for version ${kotlinVersion.notation} is missing")
