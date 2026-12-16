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
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Fragment
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.tasks.ClasspathElementType
import org.jetbrains.amper.tasks.ClasspathProvider
import org.jetbrains.amper.tasks.TaskOutputRoot
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.jvm.ProvideJdkTask
import org.jetbrains.amper.util.BuildType
import java.nio.file.Path
import kotlin.io.path.extension

internal class AndroidPrepareTask(
    override val taskName: Name,
    module: AmperModule,
    buildType: BuildType,
    incrementalCache: IncrementalCache,
    androidSdkPath: Path,
    private val fragments: List<Fragment>,
    projectRoot: AmperProjectRoot,
    userCacheRoot: AmperUserCacheRoot,
    taskOutputRoot: TaskOutputRoot,
    buildLogsRoot: AmperBuildLogsRoot,
    classpathElements: List<TaskDependency<ClasspathProvider>>,
    jdkDependency: TaskDependency<ProvideJdkTask.Result>,
    gradleDistributionDependency: TaskDependency<InstallGradleDistributionTask.Result>,
) : AndroidDelegatedGradleTask<AndroidPrepareTask.Result>(
    module,
    buildType,
    incrementalCache,
    androidSdkPath,
    fragments,
    projectRoot,
    userCacheRoot,
    taskOutputRoot,
    buildLogsRoot,
    taskName,
    jdkDependency = jdkDependency,
    gradleDistributionDependency = gradleDistributionDependency,
    classpath = Classpath.ViaProviders(classpathElements),
) {
    override val phase: AndroidBuildRequest.Phase
        get() = AndroidBuildRequest.Phase.Prepare

    override val additionalInputFiles: List<Path>
        get() = fragments.mapNotNull { it.sourceAndroidConventionPaths?.resourcesPath }.distinct()

    override fun outputFilterPredicate(path: Path): Boolean = path.extension == "jar"
    override fun result(artifacts: List<Path>): Result = Result(compileClasspath = artifacts)


    class Result(
        override val compileClasspath: List<Path>,
    ) : TaskResult, ClasspathProvider {
        override val classpathElementType: ClasspathElementType
            // the artifacts we put in compileClasspath are taken from the output classes dir of the Android build
            get() = ClasspathElementType.LocallyCompiledClasses
    }

    class Name(compilation: Compilation) : CompilationTaskName<Result>(
        compilation = compilation,
        internalName = "prepare",
        operationMoniker = "preparing Android build",
    )
}
