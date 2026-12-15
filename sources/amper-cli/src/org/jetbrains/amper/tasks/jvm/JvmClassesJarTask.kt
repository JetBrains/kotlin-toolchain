/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.jvm

import org.jetbrains.amper.engine.BuildTask
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.FileContentProvider
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.findEffectiveJvmMainClass
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.jar.JarConfig
import org.jetbrains.amper.jar.ZipInput
import org.jetbrains.amper.problems.reporting.ProblemReporter
import org.jetbrains.amper.tasks.AbstractJarTask
import org.jetbrains.amper.tasks.ClasspathElementType
import org.jetbrains.amper.tasks.ClasspathProvider
import org.jetbrains.amper.tasks.TaskOutputRoot
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.util.BuildType
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.div

/**
 * Creates a jar file containing all the JVM classes produced by task dependencies of type [JvmCompileTask].
 */
internal class JvmClassesJarTask(
    taskName: Name,
    override val module: AmperModule,
    override val buildType: BuildType? = null,
    override val platform: Platform = Platform.JVM,
    private val taskOutputRoot: TaskOutputRoot,
    incrementalCache: IncrementalCache,
) : AbstractJarTask<JvmClassesJarTask.Result>(taskName, incrementalCache), BuildTask<JvmClassesJarTask.Result> {

    override val isTest: Boolean
        get() = false

    init {
        require(platform == Platform.JVM || platform == Platform.ANDROID) {
            "Illegal platform for JvmClassesJarTask: $platform"
        }
    }

    context(_: ProblemReporter)
    override suspend fun assembleInputDirs(dependenciesResult: List<TaskResult>): List<ZipInput> {
        val compileTaskResults = dependenciesResult.filterIsInstance<JvmCompileTask.Result>()
        require(compileTaskResults.isNotEmpty()) {
            "Call Jar task without any compilation dependency"
        }
        return compileTaskResults.flatMap { taskResult ->
            taskResult.classesOutputRoots.map { outputRoot ->
                // we merge classes from all output roots together,
                // it is not possible to have Java and Kotlin class files with equal names:
                // the Kotlin compiler would fail to generate these.
                ZipInput(path = outputRoot, destPathInArchive = Path("."))
            }
        }
    }

    // TODO add version here?
    override fun outputJarPath(): Path {
        return taskOutputRoot.path / "${module.userReadableName}-jvm.jar"
    }

    override fun jarConfig(): JarConfig = JarConfig(mainClassFqn = findMainClass())

    private fun findMainClass(): String? {
        if (!module.type.isApplication()) {
            return null
        }
        // We don't want to fail here, because Android applications don't have a main function and that's normal
        return context(FileContentProvider.FromDisk) {
            module.fragments.filter { it.isTest == isTest }.findEffectiveJvmMainClass()
        }
    }

    override fun createResult(jarPath: Path): Result = Result(jarPath, platform, module)

    class Result(
        jarPath: Path,
        val platform: Platform,
        val module: AmperModule,
    ) : AbstractJarTask.Result(jarPath), ClasspathProvider {
        override val runtimeClasspath: List<Path>
            get() = [ jarPath ]
        override val classpathElementType: ClasspathElementType
            get() = ClasspathElementType.LocallyCompiledClasses
    }

    class Name(compilation: Compilation) : CompilationTaskName<Result>(
        compilation = compilation,
        internalName = "jar",
        operationMoniker = "writing JAR",
    )
}
