/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.android

import org.jetbrains.amper.android.AndroidBuildRequest
import org.jetbrains.amper.cli.context.AmperBuildLogsRoot
import org.jetbrains.amper.cli.context.AmperProjectRoot
import org.jetbrains.amper.core.AmperUserCacheRoot
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.engine.PackageTask
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Fragment
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.tasks.PackageTaskResult
import org.jetbrains.amper.tasks.TaskOutputRoot
import org.jetbrains.amper.tasks.jvm.JvmRuntimeClasspathTask
import org.jetbrains.amper.tasks.jvm.ProvideJdkTask
import org.jetbrains.amper.util.BuildType
import java.nio.file.Path

internal class AndroidBundleTask(
    override val module: AmperModule,
    override val buildType: BuildType,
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
) : AndroidDelegatedGradleTask<AndroidBundleTask.Result>(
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
), PackageTask<AndroidBundleTask.Result> {
    override val phase: AndroidBuildRequest.Phase
        get() = AndroidBuildRequest.Phase.Bundle

    override val platform: Platform
        get() = Platform.ANDROID

    override val format: PackageTask.Format
        get() = PackageTask.Format.Aab

    override fun validateArtifacts(artifacts: List<Path>) {
        checkNativeLibAbiConsistency(module = module, artifacts = artifacts)
    }

    override val additionalInputFiles: List<Path> = androidFilesForPackaging(module, buildType, fragments)

    override fun result(artifacts: List<Path>): Result = Result(artifacts)

    class Result(val artifacts: List<Path>) : PackageTaskResult {
        override val packagePaths: List<Path>
            get() = artifacts
    }

    class Name(compilation: Compilation) : CompilationTaskName<Result>(
        compilation = compilation,
        internalName = "bundle",
        operationMoniker = "bundling Android app",
    )
}
