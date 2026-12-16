/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.android

import org.jetbrains.amper.android.AndroidBuildRequest
import org.jetbrains.amper.cli.context.AmperBuildLogsRoot
import org.jetbrains.amper.cli.context.AmperProjectRoot
import org.jetbrains.amper.core.AmperUserCacheRoot
import org.jetbrains.amper.engine.BuildTask
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Fragment
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.tasks.TaskOutputRoot
import org.jetbrains.amper.tasks.jvm.JvmRuntimeClasspathTask
import org.jetbrains.amper.tasks.jvm.ProvideJdkTask
import org.jetbrains.amper.util.BuildType
import java.nio.file.Path

internal class AndroidBuildTask(
    override val module: AmperModule,
    override val buildType: BuildType,
    override val isTest: Boolean,
    incrementalCache: IncrementalCache,
    androidSdkPath: Path,
    fragments: List<Fragment>,
    projectRoot: AmperProjectRoot,
    userCacheRoot: AmperUserCacheRoot,
    taskOutputPath: TaskOutputRoot,
    buildLogsRoot: AmperBuildLogsRoot,
    override val taskName: Name,
    runtimeClasspathDependency: TaskDependency<JvmRuntimeClasspathTask.Result>,
    jdkDependency: TaskDependency<ProvideJdkTask.Result>,
    gradleDistributionDependency: TaskDependency<InstallGradleDistributionTask.Result>,
) : AndroidDelegatedGradleTask<AndroidDelegatedGradleTask.Result>(
    module,
    buildType,
    incrementalCache,
    androidSdkPath,
    fragments,
    projectRoot,
    userCacheRoot,
    taskOutputPath,
    buildLogsRoot,
    taskName,
    jdkDependency = jdkDependency,
    gradleDistributionDependency = gradleDistributionDependency,
    classpath = Classpath.ViaRuntimeClasspath(runtimeClasspathDependency),
), BuildTask<AndroidDelegatedGradleTask.Result> {
    override val platform: Platform
        get() = Platform.ANDROID

    override val phase: AndroidBuildRequest.Phase
        get() = AndroidBuildRequest.Phase.Build

    override fun validateArtifacts(artifacts: List<Path>) {
        checkNativeLibAbiConsistency(module = module, artifacts = artifacts)
    }

    override val additionalInputFiles: List<Path> = androidFilesForPackaging(module, buildType, fragments)

    override fun result(artifacts: List<Path>): Result = Result(artifacts)

    class Name(compilation: Compilation) : CompilationTaskName<Result>(
        compilation = compilation,
        internalName = "build",
        operationMoniker = "building Android app",
    )
}
