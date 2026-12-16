/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.web

import com.github.ajalt.mordant.terminal.Terminal
import kotlinx.serialization.json.Json
import org.jetbrains.amper.ProcessRunner
import org.jetbrains.amper.cli.context.AmperProjectTempRoot
import org.jetbrains.amper.cli.logging.infoNoConsole
import org.jetbrains.amper.cli.telemetry.setAmperModule
import org.jetbrains.amper.cli.terminal.printCompilationSuccess
import org.jetbrains.amper.cli.userReadableError
import org.jetbrains.amper.compilation.KotlinCompilationType
import org.jetbrains.amper.compilation.KotlinUserSettings
import org.jetbrains.amper.compilation.ResolvedCompilerPlugin
import org.jetbrains.amper.compilation.compiler.KotlinCompiler
import org.jetbrains.amper.compilation.klibUniqueName
import org.jetbrains.amper.compilation.serializableKotlinSettings
import org.jetbrains.amper.compilation.singleLeafFragment
import org.jetbrains.amper.compilation.validSourceFileExtensions
import org.jetbrains.amper.engine.BuildTask
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.TaskName
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Fragment
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.TaskId
import org.jetbrains.amper.frontend.isDescendantOf
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.problems.reporting.ProblemReporter
import org.jetbrains.amper.processes.ArgsMode
import org.jetbrains.amper.stdlib.collections.joinToString
import org.jetbrains.amper.stdlib.io.path.clean
import org.jetbrains.amper.tasks.DownloadCompilerPluginsTask
import org.jetbrains.amper.tasks.ProvideEmbeddableKotlinCompilerTask
import org.jetbrains.amper.tasks.ResolveExternalDependenciesTask
import org.jetbrains.amper.tasks.SourceRoot
import org.jetbrains.amper.tasks.TaskOutputRoot
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.artifacts.ArtifactTaskBase
import org.jetbrains.amper.tasks.artifacts.KotlinJavaSourceDirArtifact
import org.jetbrains.amper.tasks.artifacts.Selectors
import org.jetbrains.amper.tasks.artifacts.api.Quantifier
import org.jetbrains.amper.tasks.identificationPhrase
import org.jetbrains.amper.tasks.native.filterLoadableKLibs
import org.jetbrains.amper.telemetry.setListAttribute
import org.jetbrains.amper.telemetry.spanBuilder
import org.jetbrains.amper.telemetry.use
import org.jetbrains.amper.util.BuildType
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.pathString
import kotlin.io.path.walk

internal abstract class WebCompileKlibTask(
    override val module: AmperModule,
    override val platform: Platform,
    private val taskOutputRoot: TaskOutputRoot,
    private val incrementalCache: IncrementalCache,
    override val taskName: TaskName<Result>,
    private val tempRoot: AmperProjectTempRoot,
    override val isTest: Boolean,
    override val buildType: BuildType? = null,
    private val processRunner: ProcessRunner,
    private val terminal: Terminal,
    private val externalDependencies: TaskDependency<ResolveExternalDependenciesTask.Result>,
    private val compileDependencies: List<TaskDependency<Result>>,
    private val compilerDependency: TaskDependency<ProvideEmbeddableKotlinCompilerTask.Result>,
    private val compilerPluginsDependency: TaskDependency<DownloadCompilerPluginsTask.Result>,
) : ArtifactTaskBase<WebCompileKlibTask.Result>(), BuildTask<WebCompileKlibTask.Result> {

    abstract val expectedPlatform: Platform

    init {
        require(platform.isLeaf)
        require(platform.isDescendantOf(expectedPlatform))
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

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(
        dependenciesResult: List<TaskResult>,
    ): Result {
        val fragments = module.fragments.filter {
            it.platforms.contains(platform) && it.isTest == isTest
        }
        if (fragments.isEmpty()) {
            error("Zero fragments in module ${module.userReadableName} for platform $platform isTest=$isTest")
        }

        // Exported compile transitive dependencies only (aligned with what KGP does for JS/Wasm).
        // JS/Wasm KLIBs record no "depends" in their manifest (unlike Kotlin/Native ones),
        // and the compiler's KLIB loader never resolves transitive dependencies by itself.
        val externalClasspath = externalDependencies.result.compileClasspath
            .distinct()
            .filterLoadableKLibs()
            .toList()

        logger.debug(
            "" +
                    "${expectedPlatform.name} compile ${module.userReadableName} -- collected external dependencies" +
                    if (externalClasspath.isNotEmpty()) "\n" else "" +
                            externalClasspath.sorted().joinToString("\n").prependIndent("  ")
        )

        val compileModuleDependencies = compileDependencies.map { it.result }

        val compiledKlibModuleDependencies = compileModuleDependencies
            .mapNotNull { it.compiledKlib }
            .toList()

        val kotlinUserSettings = fragments.singleLeafFragment().serializableKotlinSettings()

        val compiler = compilerDependency.result.compiler

        val libraryPaths = compiledKlibModuleDependencies + externalClasspath

        val additionalSources = additionalKotlinJavaSourceDirs.map { artifact ->
            SourceRoot(
                fragmentName = artifact.fragmentName,
                path = artifact.path,
            )
        }

        val productionCompileResult = if (isTest) {
            compileModuleDependencies.firstOrNull { it.module == module && !it.isTest }
                ?: error("${expectedPlatform.name} compilation result from production compilation result was not found for module=${module.userReadableName}, task=$taskName")
        } else null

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
                addAll(compiler.compilerJars)
                for ((classpath) in compilerPlugins) addAll(classpath)
            },
        ) {
            taskOutputRoot.path.clean()

            val artifact = taskOutputRoot.path

            // in Kotlin >= 2.2, we need to list all source files (not just dirs)
            val sourceFiles = sources.flatMap { dir ->
                // Kotlin IR compiler only accepts *.kt files, and we need to align with fragment arguments
                dir.walk().filter { it.extension in validSourceFileExtensions }
            }
            if (sourceFiles.isEmpty()) {
                logger.debug("No sources were found for ${fragments.identificationPhrase()}, skipping compilation")
                return@execute IncrementalCache.ExecutionResult(emptyList())
            }

            logger.infoNoConsole("Compiling module '${module.userReadableName}' for platform '${platform.pretty}'...")

            compileSources(
                compiler = compiler,
                kotlinUserSettings = kotlinUserSettings,
                compilerPlugins = compilerPlugins,
                sourceFiles = sourceFiles,
                fragments = fragments,
                additionalSourceRoots = additionalSources,
                librariesPaths = libraryPaths,
                friendPaths = listOfNotNull(productionCompileResult?.compiledKlib),
            )

            terminal.printCompilationSuccess(module, platform, isTest)

            return@execute IncrementalCache.ExecutionResult([artifact])
        }.outputFiles.singleOrNull()

        return Result(
            // outputFilename derives the file name from the same short module name that is passed as
            // '-ir-output-name' in compileSources, so the file we resolve here always matches what the compiler wrote.
            compiledKlib = artifact?.resolve(KotlinCompilationType.LIBRARY.outputFilename(module, platform, isTest)),
            module = module,
            isTest = isTest,
            taskId = taskName.id,
            platform = platform,
        )
    }

    context(_: ProblemReporter)
    private suspend fun compileSources(
        compiler: KotlinCompiler,
        kotlinUserSettings: KotlinUserSettings,
        compilerPlugins: List<ResolvedCompilerPlugin>,
        sourceFiles: List<Path>,
        fragments: List<Fragment>,
        additionalSourceRoots: List<SourceRoot>,
        librariesPaths: List<Path>,
        friendPaths: List<Path>,
    ) {
        val compilationType = KotlinCompilationType.LIBRARY
        val compilerArgs = kotlinCompilerArgs(
            kotlinUserSettings = kotlinUserSettings,
            compilerPlugins = compilerPlugins,
            libraryPaths = librariesPaths,
            outputPath = taskOutputRoot.path,
            friendPaths = friendPaths,
            fragments = fragments,
            sourceFiles = sourceFiles,
            additionalSourceRoots = additionalSourceRoots,
            moduleName = compilationType.moduleName(module, isTest),
            klibUniqueName = module.klibUniqueName(isTest),
            include = null,
            compilationType = compilationType,
        )
        spanBuilder("kotlin-${expectedPlatform.name.lowercase()}-compilation")
            .setAmperModule(module)
            .setListAttribute("source-dirs", sourceFiles.map { it.pathString })
            .setAttribute("compiler-version", kotlinUserSettings.compilerVersion.notation)
            .setListAttribute("compiler-args", compilerArgs)
            .use {
                logger.infoNoConsole("Compiling module '${module.userReadableName}' for platform '${platform.pretty}'...")
                val result = context(processRunner) {
                    compiler.compileWeb(
                        compilerArgs = compilerArgs,
                        argsMode = ArgsMode.ArgFile(tempRoot = tempRoot),
                        webPlatform = expectedPlatform,
                        module = module,
                    )
                }
                if (result.exitCode.value != 0) {
                    userReadableError("Kotlin ${expectedPlatform.name} compilation failed (see errors above)")
                }
            }
    }

    internal abstract fun kotlinCompilerArgs(
        kotlinUserSettings: KotlinUserSettings,
        compilerPlugins: List<ResolvedCompilerPlugin>,
        libraryPaths: List<Path>,
        outputPath: Path,
        friendPaths: List<Path>,
        fragments: List<Fragment>,
        sourceFiles: List<Path>,
        additionalSourceRoots: List<SourceRoot>,
        moduleName: String,
        klibUniqueName: String,
        compilationType: KotlinCompilationType,
        include: Path?,
    ): List<String>

    class Result(
        /**
         * Resulting file path produced by the KLIB compilation stage for JS and Wasm.
         *
         * Null indicates there were no sources for this module (matching the selected fragments),
         * so compilation was skipped and no KLIB was generated.
         */
        val compiledKlib: Path?,
        val module: AmperModule,
        val isTest: Boolean,
        val taskId: TaskId,
        val platform: Platform,
    ) : TaskResult

    private val logger = LoggerFactory.getLogger(javaClass)
}
