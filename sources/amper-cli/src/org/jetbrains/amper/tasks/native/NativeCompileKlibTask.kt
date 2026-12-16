/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.native

import com.github.ajalt.mordant.terminal.Terminal
import kotlinx.serialization.json.Json
import org.jetbrains.amper.ProcessRunner
import org.jetbrains.amper.cli.context.AmperProjectTempRoot
import org.jetbrains.amper.cli.logging.infoNoConsole
import org.jetbrains.amper.cli.terminal.printCompilationSuccess
import org.jetbrains.amper.compilation.KotlinCompilationType
import org.jetbrains.amper.compilation.kotlinNativeCompilerArgs
import org.jetbrains.amper.compilation.serializableKotlinSettings
import org.jetbrains.amper.compilation.singleLeafFragment
import org.jetbrains.amper.compilation.validSourceFileExtensions
import org.jetbrains.amper.engine.BuildTask
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Fragment
import org.jetbrains.amper.frontend.LeafFragment
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.TaskId
import org.jetbrains.amper.frontend.dr.resolver.ModuleDependencies
import org.jetbrains.amper.frontend.friends
import org.jetbrains.amper.frontend.isDescendantOf
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.stdlib.collections.joinToString
import org.jetbrains.amper.stdlib.io.path.clean
import org.jetbrains.amper.tasks.DownloadCompilerPluginsTask
import org.jetbrains.amper.tasks.ResolveExternalDependenciesTask
import org.jetbrains.amper.tasks.SourceRoot
import org.jetbrains.amper.tasks.TaskOutputRoot
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.artifacts.ArtifactTaskBase
import org.jetbrains.amper.tasks.artifacts.CinteropKlibsArtifact
import org.jetbrains.amper.tasks.artifacts.KotlinJavaSourceDirArtifact
import org.jetbrains.amper.tasks.artifacts.Selectors
import org.jetbrains.amper.tasks.artifacts.api.Quantifier
import org.jetbrains.amper.tasks.identificationPhrase
import org.jetbrains.amper.util.BuildType
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.pathString
import kotlin.io.path.walk

internal class NativeCompileKlibTask(
    override val module: AmperModule,
    private val moduleDependencies: ModuleDependencies,
    override val platform: Platform,
    private val taskOutputRoot: TaskOutputRoot,
    private val incrementalCache: IncrementalCache,
    override val taskName: Name,
    private val tempRoot: AmperProjectTempRoot,
    override val isTest: Boolean,
    override val buildType: BuildType,
    private val processRunner: ProcessRunner,
    private val terminal: Terminal,
    private val compilerPluginsDependency: TaskDependency<DownloadCompilerPluginsTask.Result>,
    private val nativeCompilerDependency: TaskDependency<ProvideKotlinNativeCompilerTask.Result>,
    private val externalDependencies: TaskDependency<ResolveExternalDependenciesTask.Result>,
    private val compileDependencies: List<TaskDependency<Result>>,
): ArtifactTaskBase<NativeCompileKlibTask.Result>(), BuildTask<NativeCompileKlibTask.Result> {
    init {
        require(platform.isLeaf)
        require(platform.isDescendantOf(Platform.NATIVE))
    }

    override val executionPool: ExecutionPool
        get() = ExecutionPool.CpuIntensive

    private val additionalKotlinJavaSourceDirs by Selectors.fromMatchingFragments(
        type = KotlinJavaSourceDirArtifact::class,
        module = module,
        isTest = isTest,
        hasPlatforms = setOf(platform),
        quantifier = Quantifier.AnyOrNone,
    )

    private val cinteropKlibs by Selectors.fromModuleWithDependencies(
        type = CinteropKlibsArtifact::class,
        module = module,
        moduleDependencies = moduleDependencies,
        isTest = isTest,
        platform = platform,
        quantifier = Quantifier.AnyOrNone,
    )

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): Result {
        val leafFragment = module.leafFragments.single { it.platform == platform && it.isTest == isTest }
        val fragments = module.fragments.filter {
            it.platforms.contains(platform) && it.isTest == isTest
        }
        if (fragments.isEmpty()) {
            error("Zero fragments in module ${module.userReadableName} for platform $platform isTest=$isTest")
        }

        val externalClasspath = externalDependencies.result.compileClasspath // compiler dependencies including transitive
            .distinct()
            .filterKLibs()
            .toList()

        logger.debug("" +
                "native compile ${module.userReadableName} -- collected external dependencies" +
                if (externalClasspath.isNotEmpty()) "\n" else "" +
                externalClasspath.sorted().joinToString("\n").prependIndent("  ")
        )

        val compileResults = compileDependencies.map { it.result }

        val friendCompileResults = leafFragment.friends.map { friendFragment ->
            compileResults.findResultForFragment(friendFragment)
        }

        val compiledModuleDependencies = compileResults
            .mapNotNull { it.compiledKlib }
            .toList()

        // todo native resources are what exactly?

        val kotlinUserSettings = fragments.singleLeafFragment().serializableKotlinSettings()

        logger.debug("native compile klib '${module.userReadableName}' -- ${fragments.joinToString(" ") { it.name }}")

        val libraryPaths = buildList {
            addAll(compiledModuleDependencies)
            addAll(externalClasspath)
            cinteropKlibs.flatMapTo(this) { it.allKlibs() }
        }

        val additionalSources = additionalKotlinJavaSourceDirs.map { artifact ->
            SourceRoot(
                fragmentName = artifact.fragmentName,
                path = artifact.path,
            )
        }

        val sources = fragments.flatMap { it.sourceRoots } + additionalSources.map { it.path }
        val compilerPlugins = compilerPluginsDependency.result.plugins

        val artifact = incrementalCache.execute(
            key = taskName.id.value,
            inputValues = mapOf(
                "kotlin.settings" to Json.encodeToString(kotlinUserSettings),
                "task.output.root" to taskOutputRoot.path.pathString,
                "plugins.config" to Json.encodeToString(compilerPlugins.map { it.config }),
            ),
            inputFiles = buildList {
                addAll(sources)
                addAll(libraryPaths)
                for ((classpath) in compilerPlugins) addAll(classpath)
            },
        ) {
            taskOutputRoot.path.clean()

            // in Kotlin >= 2.2, we need to list all source files (not just dirs)
            val sourceFiles = sources.flatMap { dir ->
                // konanc only accepts *.kt files, and we need to align with fragment arguments
                dir.walk().filter { it.extension in validSourceFileExtensions }
            }
            if (sourceFiles.isEmpty()) {
                logger.debug("No sources were found for ${fragments.identificationPhrase()}, skipping compilation")
                return@execute IncrementalCache.ExecutionResult(emptyList())
            }

            val artifact = taskOutputRoot.path.resolve(KotlinCompilationType.LIBRARY.outputFilename(module, platform, isTest))

            val nativeCompiler = nativeCompilerDependency.result.compiler
            val args = kotlinNativeCompilerArgs(
                buildType = buildType,
                kotlinUserSettings = kotlinUserSettings,
                compilerPlugins = compilerPlugins,
                entryPoint = null,
                libraryPaths = libraryPaths,
                exportedLibraryPaths = [],
                friendPaths = friendCompileResults.mapNotNull { it.compiledKlib },
                fragments = fragments,
                fragmentPlatforms = setOf(platform),
                sourceFiles = sourceFiles,
                additionalSourceRoots = additionalSources,
                binaryOptions = emptyMap(),
                outputPath = artifact,
                compilationType = KotlinCompilationType.LIBRARY,
                include = null,
            )

            // only for the log file, because animations take care of this
            logger.infoNoConsole("Compiling module '${module.userReadableName}' for platform '${platform.pretty}'...")
            nativeCompiler.compile(processRunner, args, tempRoot, module)

            terminal.printCompilationSuccess(module, platform, isTest)
            return@execute IncrementalCache.ExecutionResult([artifact])
        }.outputFiles.singleOrNull()

        return Result(
            compiledKlib = artifact,
            dependencyKlibs = libraryPaths,
            fragment = leafFragment,
            taskId = taskName.id,
            platform = platform,
        )
    }

    private fun List<Result>.findResultForFragment(f: Fragment) =
        firstOrNull { it.fragment == f }
            ?: error("Compilation result not found for dependency fragment ${f.module.userReadableName}/${f.name}")

    class Result(
        val compiledKlib: Path?,
        val dependencyKlibs: List<Path>,
        val fragment: LeafFragment,
        val taskId: TaskId,
        val platform: Platform,
    ) : TaskResult

    private val logger = LoggerFactory.getLogger(javaClass)

    class Name(compilation: Compilation) : CompilationTaskName<Result>(
        compilation = compilation,
        internalName = "compile",
        operationMoniker = "compiling",
    )
}
