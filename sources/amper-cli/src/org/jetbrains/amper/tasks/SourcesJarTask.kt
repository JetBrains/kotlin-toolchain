/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks

import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.jar.JarConfig
import org.jetbrains.amper.jar.ZipInput
import org.jetbrains.amper.tasks.artifacts.KotlinJavaSourceDirArtifact
import org.jetbrains.amper.tasks.artifacts.Selectors
import org.jetbrains.amper.tasks.artifacts.api.Quantifier
import org.jetbrains.amper.tasks.metadata.sourceSetName
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.div
import kotlin.io.path.exists

/**
 * Creates a jar file containing all the main sources of the given [module] that are relevant to the given [platform].
 */
class SourcesJarTask(
    taskName: Name,
    private val module: AmperModule,
    private val platform: Platform,
    private val taskOutputRoot: TaskOutputRoot,
    incrementalCache: IncrementalCache,
) : AbstractJarTask<SourcesJarTask.Result>(taskName, incrementalCache) {

    private val generatedSourceDirs by Selectors.fromMatchingFragments(
        type = KotlinJavaSourceDirArtifact::class,
        module = module,
        isTest = false,
        hasPlatforms = setOf(platform),
        quantifier = Quantifier.AnyOrNone,
    )

    context(_: TaskGraphExecutionContext)
    override suspend fun assembleInputDirs(dependenciesResult: List<TaskResult>): List<ZipInput> {
        val generatedRootsByFragment = generatedSourceDirs.groupBy { it.fragment }
        return module.fragments
            .asSequence()
            .filter { !it.isTest && platform in it.platforms }
            .sortedBy { it.name }
            // To match current KMP publications, sources for common should be in "/commonMain", jvm in "/jvmMain" etc.
            // TODO check whether this is necessary, or if using the src directory name would be understood by IDEs
            // TODO: Migrate to KotlinJavaSourcesDirArtifact
            .flatMap { f ->
                val generatedRoots = generatedRootsByFragment[f].orEmpty().map { it.path }
                (f.sourceRoots + generatedRoots).distinct().map { ZipInput(path = it, destPathInArchive = Path(f.sourceSetName())) }
            }
            .filter { it.path.exists() }
            .toList()
    }

    // Matches the current format of KMP jar publications from the KMP Gradle plugin (except for the version)
    // TODO add version here?
    override fun outputJarPath(): Path = taskOutputRoot.path / "${module.userReadableName}-${platform.schemaValue.lowercase()}-sources.jar"

    override fun jarConfig(): JarConfig = JarConfig()

    override fun createResult(jarPath: Path): Result = Result(jarPath, platform)

    class Result(jarPath: Path, val platform: Platform) : AbstractJarTask.Result(jarPath)

    class Name(compilation: Compilation) : CompilationTaskName<Result>(
        compilation = compilation,
        internalName = "sourcesJar",
        operationMoniker = "writing source JAR",
    )
}
