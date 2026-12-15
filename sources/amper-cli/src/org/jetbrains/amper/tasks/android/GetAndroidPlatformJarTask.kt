/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.android

import org.jetbrains.amper.android.sdk.provisioning.AndroidSdkPackageRequest
import org.jetbrains.amper.android.sdk.provisioning.AndroidSdkProvider
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.Task
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.tasks.ClasspathElementType
import org.jetbrains.amper.tasks.ClasspathProvider
import org.jetbrains.amper.tasks.TaskResult
import java.nio.file.Path

internal class GetAndroidPlatformJarTask(
    private val packageRequest: AndroidSdkPackageRequest,
    private val androidSdkProvider: AndroidSdkProvider,
    override val taskName: Name,
) : Task<GetAndroidPlatformJarTask.Result> {
    override val executionPool: ExecutionPool
        get() = ExecutionPool.IoIntensive

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): Result {
        val outputs = provisionAndroidPackage(packageRequest, androidSdkProvider)
        return Result(outputs.map { it.resolve("android.jar") })
    }

    internal class Result(
        override val compileClasspath: List<Path>,
    ) : TaskResult, ClasspathProvider {
        override val classpathElementType: ClasspathElementType
            get() = ClasspathElementType.PlatformJar
    }

    internal class Name(compilation: Compilation) : CompilationTaskName<Result>(
        compilation = compilation,
        internalName = "installPlatform",
        operationMoniker = "installing Android Platform",
    )
}
