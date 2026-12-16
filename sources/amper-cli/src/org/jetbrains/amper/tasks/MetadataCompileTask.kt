/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks

import kotlinx.serialization.json.Json
import org.jetbrains.amper.CliReportingMavenResolver
import org.jetbrains.amper.ProcessRunner
import org.jetbrains.amper.cli.context.AmperProjectTempRoot
import org.jetbrains.amper.cli.logging.infoNoConsole
import org.jetbrains.amper.cli.telemetry.setAmperModule
import org.jetbrains.amper.cli.userReadableError
import org.jetbrains.amper.compilation.KotlinCompilationType
import org.jetbrains.amper.compilation.KotlinNativeCompiler
import org.jetbrains.amper.compilation.KotlinUserSettings
import org.jetbrains.amper.compilation.ResolvedCompilerPlugin
import org.jetbrains.amper.compilation.compiler.KotlinCompiler
import org.jetbrains.amper.compilation.kotlinMetadataCompilerArgs
import org.jetbrains.amper.compilation.kotlinNativeCompilerArgs
import org.jetbrains.amper.compilation.metadataKlibUniqueName
import org.jetbrains.amper.compilation.serializableKotlinSettings
import org.jetbrains.amper.core.AmperUserCacheRoot
import org.jetbrains.amper.dependency.resolution.ResolutionPlatform
import org.jetbrains.amper.dependency.resolution.ResolutionScope
import org.jetbrains.amper.dependency.resolution.dependencyPaths
import org.jetbrains.amper.engine.BuildTask
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.FragmentTaskName
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Fragment
import org.jetbrains.amper.frontend.FragmentDependencyType
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.allFragmentDependencies
import org.jetbrains.amper.frontend.dr.resolver.ModuleDependencies
import org.jetbrains.amper.frontend.dr.resolver.ModuleDependencyNode
import org.jetbrains.amper.frontend.dr.resolver.flow.toPlatform
import org.jetbrains.amper.frontend.dr.resolver.flow.toResolutionPlatform
import org.jetbrains.amper.frontend.friends
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.kotlin.native.KonanDistribution
import org.jetbrains.amper.kotlin.native.asCommonizerTarget
import org.jetbrains.amper.kotlin.native.librariesForMetadataCompilation
import org.jetbrains.amper.processes.ArgsMode
import org.jetbrains.amper.stdlib.io.path.clean
import org.jetbrains.amper.stdlib.io.path.isEmptyDirectory
import org.jetbrains.amper.stdlib.io.path.listDirectoryEntriesIfExistsOrEmpty
import org.jetbrains.amper.tasks.artifacts.ArtifactTaskBase
import org.jetbrains.amper.tasks.artifacts.KotlinJavaSourceDirArtifact
import org.jetbrains.amper.tasks.artifacts.Selectors
import org.jetbrains.amper.tasks.artifacts.api.Quantifier
import org.jetbrains.amper.tasks.native.CommonizeCInteropKlibsTask
import org.jetbrains.amper.tasks.native.ProvideKotlinNativeCompilerTask
import org.jetbrains.amper.tasks.native.filterKLibs
import org.jetbrains.amper.telemetry.setListAttribute
import org.jetbrains.amper.telemetry.spanBuilder
import org.jetbrains.amper.telemetry.use
import org.jetbrains.amper.util.BuildType
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.pathString
import kotlin.io.path.walk
import kotlin.io.path.writeText

internal class MetadataCompileTask(
    override val taskName: Name,
    override val module: AmperModule,
    private val moduleDependencies: ModuleDependencies,
    private val fragment: Fragment,
    private val userCacheRoot: AmperUserCacheRoot,
    private val tempRoot: AmperProjectTempRoot,
    private val taskOutputRoot: TaskOutputRoot,
    private val incrementalCache: IncrementalCache,
    private val processRunner: ProcessRunner,
    private val compilerPluginsDependency: TaskDependency<DownloadCompilerPluginsTask.Result>,
    private val nativeCompilerDependency: TaskDependency<ProvideKotlinNativeCompilerTask.Result>,
    private val embeddableCompilerDependency: TaskDependency<ProvideEmbeddableKotlinCompilerTask.Result>?,
    private val metadataDependencies: List<TaskDependency<Result>>,
    private val cinteropDependencies: List<TaskDependency<CommonizeCInteropKlibsTask.Result>>,
): ArtifactTaskBase<MetadataCompileTask.Result>(), BuildTask<MetadataCompileTask.Result> {
    override val buildType: BuildType get() = BuildType.Debug
    override val platform: Platform = Platform.COMMON
    override val isTest: Boolean = fragment.isTest

    override val executionPool: ExecutionPool
        get() = ExecutionPool.CpuIntensive

    private val additionalKotlinJavaSourceDirs by Selectors.fromFragment(
        type = KotlinJavaSourceDirArtifact::class,
        fragment = fragment,
        quantifier = Quantifier.AnyOrNone,
    )

    private val mavenResolver by lazy {
        CliReportingMavenResolver(userCacheRoot, incrementalCache)
    }

    /**
     * Metadata compilation of shared fragment accepts the following input:
     * - fragment sources (cinterop sources are not included)
     * - fragment external compile dependencies
     *   -- all suitable source sets from a dependency's common KLib, including commonized cinterop source sets
     *   -- compile dependencies of a shared fragment that targets native platforms ONLY, include transitive local module dependencies as well.
     * - metadata compilation result of all same-module fragments refining this one (dependsOn closure)
     * - commonized cinterop sources of all target platforms
     */
    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): Result {
        checkFragment()

        val kotlinSettings = fragment.serializableKotlinSettings()
        val fragmentPlatforms = fragment.platforms.mapNotNull { it.toResolutionPlatform() }.toSet()

        // todo (AB) : [AMPER-721] Wrap the classpath into incremental cache to avoid deserializing module-graph.
        val resolvedGraph = mavenResolver.resolve(moduleDependencies = moduleDependencies, isTest = isTest, leafPlatformsOnly = false)
        val mavenClasspath = resolvedGraph.root.children.filter {
            it is ModuleDependencyNode
                    && it.isForTests == isTest
                    && it.resolutionConfig.platforms == fragmentPlatforms
                    && it.resolutionConfig.scope == ResolutionScope.COMPILE
        }.let {
            it.singleOrNull() as? ModuleDependencyNode
                ?: error("Expected single ${ModuleDependencyNode::class.simpleName}, found ${it.size}")
        }

        val localDependencies = metadataDependencies.map { it.result }

        // includes this module's fragment dependencies and other source fragment deps from other local modules
        val localClasspath = localDependencies
            // The fragments of this module go first, so that its own declarations take precedence over the ones of
            // its dependencies, and the fragments of every dependency module stay grouped together in the order the
            // modules come from the dependency graph. Only fragments of the same module are related to each other,
            // and those are the ones that must be ordered from the most specific one to the most general one.
            .groupBy { it.module }
            .entries
            .sortedByDescending { it.key == module }
            .flatMap { entry -> entry.value.sortedFromMostSpecificFragment { it.fragment } }
            .mapNotNull { it.metadataOutputRoot.takeIf { !it.isEmptyDirectory() } }

        val cinteropClasspath = cinteropDependencies.map { it.result }
            .mapNotNull {
                val commonizedCInterops = it.path.listDirectoryEntriesIfExistsOrEmpty().associateBy { it.fileName.toString() }
                val commonizerTarget = fragment.platforms.asCommonizerTarget()
                val commonizedCinteropsDir = commonizedCInterops[commonizerTarget.dirName]
                commonizedCinteropsDir?.listDirectoryEntries()
            }.flatten()

        val fragmentClasspath = localClasspath + cinteropClasspath + mavenClasspath.dependencyPaths().filterKLibs()

        val refinesPaths = fragment
            .allFragmentDependencies(dependencyType = FragmentDependencyType.REFINE)
            // a fragment refined via several paths at once (a diamond in the hierarchy) is reported once per path
            .distinct()
            .asIterable()
            .sortedFromMostSpecificFragment { it }
            .map { localDependencies.findMetadataResultForFragment(it).metadataOutputRoot }

        // todo (AB) : [AMPER-721] This is a closed party, friends are not invited I am afraid.
        //  Test fragments are also not invited, neither are single-platform fragments (check if friends parameter is needed here)
        val friendPaths =
            fragment.friends.map { localDependencies.findMetadataResultForFragment(it).metadataOutputRoot }

        val nativeCompiler = nativeCompilerDependency.result.compiler
        val compilerPlugins = compilerPluginsDependency.result.plugins

        return if (fragmentPlatforms.all { it.nativeTarget != null })   {
            compileNativeMetadata(fragmentClasspath, refinesPaths, friendPaths, kotlinSettings, fragmentPlatforms, nativeCompiler, compilerPlugins)
        } else {
            val compiler = checkNotNull(embeddableCompilerDependency).result.compiler
            compileCommonMetadata(fragmentClasspath, refinesPaths, friendPaths, kotlinSettings, fragmentPlatforms, nativeCompiler, compilerPlugins, compiler)
        }
    }

    context(_: TaskGraphExecutionContext)
    private suspend fun compileCommonMetadata(
        fragmentClasspath: List<Path>,
        refinesPaths: List<Path>,
        friendPaths: List<Path>,
        kotlinSettings: KotlinUserSettings,
        fragmentPlatforms: Set<ResolutionPlatform>,
        nativeCompiler: KotlinNativeCompiler,
        compilerPlugins: List<ResolvedCompilerPlugin>,
        compiler: KotlinCompiler,
    ): Result {
        val inputValues = mapOf(
            "jdk.version" to compiler.jdk.version,
            "jdk.home" to compiler.jdk.homeDir.pathString,
            "user.settings" to Json.encodeToString(kotlinSettings),
            "task.output.root" to taskOutputRoot.path.pathString,
            "plugins.config" to Json.encodeToString(compilerPlugins.map { it.config }),
        )

        val sourceDirs =
            fragment.sourceRoots.map { it.toAbsolutePath() } + additionalKotlinJavaSourceDirs.map { it.path }
        val inputFiles = buildList {
            addAll(sourceDirs)
            addAll(fragmentClasspath)
            addAll(refinesPaths)
            addAll(friendPaths)
            addAll(compiler.compilerJars)
            for ((classpath) in compilerPlugins) addAll(classpath)
        }

        incrementalCache.execute(taskName.id.value, inputValues, inputFiles) {
            taskOutputRoot.path.clean()

            val existingSourceDirs = sourceDirs.filter { it.exists() }
            if (existingSourceDirs.isNotEmpty()) {
                existingSourceDirs.forEach {
                    if (!it.isDirectory()) {
                        userReadableError("Source directory '$it' exists, but it's not a directory, this is currently unsupported")
                    }
                }
                compileCommonSources(
                    kotlinCompiler = compiler,
                    nativeCompiler = nativeCompiler,
                    kotlinUserSettings = kotlinSettings,
                    compilerPlugins = compilerPlugins,
                    sourceDirectories = sourceDirs,
                    additionalSourceRoots = additionalKotlinJavaSourceDirs.map { SourceRoot(it.fragmentName, it.path) },
                    classpath = fragmentClasspath,
                    friendPaths = friendPaths,
                    refinesPaths = refinesPaths,
                    fragmentPlatforms = fragmentPlatforms,
                )
            } else {
                logger.debug("No sources were found for ${fragment.identificationPhrase()}, skipping compilation")
            }

            return@execute IncrementalCache.ExecutionResult([taskOutputRoot.path.toAbsolutePath()])
        }

        return Result(
            metadataOutputRoot = taskOutputRoot.path.toAbsolutePath(),
            module = module,
            fragment = fragment,
        )
    }

    private fun List<Result>.findMetadataResultForFragment(f: Fragment) =
        // can't use identity check because some fragments are wrapped, and [equals] is not overridden
        firstOrNull { it.module.userReadableName == f.module.userReadableName && it.fragment.name == f.name }
            ?: error("Metadata compilation result not found for dependency fragment ${f.module.userReadableName}:" +
                    "${f.name} of this fragment ${module.userReadableName}:${fragment.name}. Actual results: " +
                    map { "${it.module.userReadableName}:${it.fragment.name}" })

    context(_: TaskGraphExecutionContext)
    private suspend fun compileNativeSharedSources(
        kotlinUserSettings: KotlinUserSettings,
        compilerPlugins: List<ResolvedCompilerPlugin>,
        sourceDirectories: List<Path>,
        additionalSourceRoots: List<SourceRoot>,
        classpath: List<Path>,
        friendPaths: List<Path>,
        refinesPaths: List<Path>,
        fragmentPlatforms: Set<ResolutionPlatform>,
        nativeCompiler: KotlinNativeCompiler,
    ) {
        // In Kotlin >= 2.2, we need to list all source files (not just dirs), and konanc only accepts *.kt entries.
        // Any other file lying around in the source directories (.DS_Store, .gitkeep, notes...) would be rejected
        // with "source entry is not a Kotlin file", so we must filter them out.
        val kotlinSourceFiles = sourceDirectories.flatMap { it.walk() }.filter { it.extension == "kt" }.toList()
        if (kotlinSourceFiles.isEmpty()) {
            return
        }

        val commonizedKlibs = nativeCompiler.konanDistribution.librariesForMetadataCompilation(fragmentPlatforms)


        // This manifest file clears 'native_targets' in the resulting klib manifest (see kotlinNativeCompilerArgs).
        // It must not live under taskOutputRoot: with '-nopack', that directory *is* the resulting klib.
        val manifest = tempRoot.path.createDirectories()
            .resolve("${module.userReadableName}-${fragment.name}-inputManifest")
            .also { it.writeText("native_targets=\n") }

        val compilerArgs = kotlinNativeCompilerArgs(
            buildType = buildType,
            kotlinUserSettings = kotlinUserSettings,
            compilerPlugins = compilerPlugins,
            entryPoint = null,
            libraryPaths = commonizedKlibs + classpath,
            exportedLibraryPaths = [],
            fragments = [fragment],
            sourceFiles = kotlinSourceFiles,
            additionalSourceRoots = additionalSourceRoots,
            binaryOptions = emptyMap(),
            outputPath = taskOutputRoot.path,
            compilationType = KotlinCompilationType.LIBRARY,
            include = null,
            fragmentPlatforms = fragmentPlatforms.map { it.toPlatform() }.toSet(),
            refinesPaths = refinesPaths,
            metadataManifestFile = manifest,
        )

        spanBuilder("kotlin-native-metadata-compilation")
            .setAmperModule(module)
            .setListAttribute("source-dirs", sourceDirectories.map { it.pathString })
            .setAttribute("compiler-version", kotlinUserSettings.compilerVersion.notation)
            .setListAttribute("compiler-args", compilerArgs)
            .use {
                logger.infoNoConsole("Compiling Native Kotlin metadata for '${fragment.identificationPhrase()})'...")
                nativeCompiler.compile(processRunner, compilerArgs, tempRoot, module)
            }
    }

    private fun KonanDistribution.librariesForMetadataCompilation(
        fragmentPlatforms: Set<ResolutionPlatform>,
    ): List<Path> = librariesForMetadataCompilation(fragmentPlatforms.map { it.toPlatform() }.asCommonizerTarget())

    context(_: TaskGraphExecutionContext)
    private suspend fun compileCommonSources(
        kotlinCompiler: KotlinCompiler,
        nativeCompiler: KotlinNativeCompiler,
        kotlinUserSettings: KotlinUserSettings,
        compilerPlugins: List<ResolvedCompilerPlugin>,
        sourceDirectories: List<Path>,
        additionalSourceRoots: List<SourceRoot>,
        classpath: List<Path>,
        friendPaths: List<Path>,
        refinesPaths: List<Path>,
        fragmentPlatforms: Set<ResolutionPlatform>,
    ) {
        // In Kotlin >= 2.2, we need to list all source files (not just dirs), and the metadata compiler only accepts
        // *.kt entries. Any other file lying around in the source directories (.DS_Store, .gitkeep, notes...) would be
        // rejected with "source entry is not a Kotlin file", so we must filter them out.
        val kotlinSourceFiles = sourceDirectories.flatMap { it.walk() }.filter { it.extension == "kt" }.toList()
        if (kotlinSourceFiles.isEmpty()) {
            return
        }

        val commonizedKlibs = nativeCompiler.konanDistribution.librariesForMetadataCompilation(fragmentPlatforms)

        val compilerArgs = kotlinMetadataCompilerArgs(
            kotlinUserSettings = kotlinUserSettings,
            moduleName = module.metadataKlibUniqueName(fragment, isTest),
            classpath = commonizedKlibs + classpath,
            compilerPlugins = compilerPlugins,
            outputPath = taskOutputRoot.path,
            friendPaths = friendPaths,
            refinesPaths = refinesPaths,
            fragments = listOf(fragment),
            sourceFiles = kotlinSourceFiles,
            additionalSourceRoots = additionalSourceRoots,
            fragmentPlatforms = fragmentPlatforms,
        )
        spanBuilder("kotlin-common-metadata-compilation")
            .setAmperModule(module)
            .setListAttribute("source-dirs", sourceDirectories.map { it.pathString })
            .setAttribute("compiler-version", kotlinUserSettings.compilerVersion.notation)
            .setListAttribute("compiler-args", compilerArgs)
            .use {
                logger.infoNoConsole("Compiling Kotlin metadata for module '${module.userReadableName}'...")
                val result = context(processRunner) {
                    kotlinCompiler.compileMetadata(
                        compilerArgs = compilerArgs,
                        argsMode = ArgsMode.ArgFile(tempRoot = tempRoot),
                        module = module,
                    )
                }
                if (result.exitCode.value != 0) {
                    userReadableError("Kotlin metadata compilation failed (see errors above)")
                }
            }
    }

    context(_: TaskGraphExecutionContext)
    private suspend fun compileNativeMetadata(
        fragmentClasspath: List<Path>,
        refinesPaths: List<Path>,
        friendPaths: List<Path>,
        kotlinSettings: KotlinUserSettings,
        fragmentPlatforms: Set<ResolutionPlatform>,
        nativeCompiler: KotlinNativeCompiler,
        compilerPlugins: List<ResolvedCompilerPlugin>,
    ): Result {
        val inputValues = mapOf(
            "jdk.version" to nativeCompiler.jdk.version,
            "jdk.home" to nativeCompiler.jdk.homeDir.pathString,
            "user.settings" to Json.encodeToString(kotlinSettings),
            "task.output.root" to taskOutputRoot.path.pathString,
            "plugins.config" to Json.encodeToString(compilerPlugins.map { it.config }),
        )

        val sourceDirs =
            fragment.sourceRoots.map { it.toAbsolutePath() } + additionalKotlinJavaSourceDirs.map { it.path }
        val inputFiles = buildList {
            addAll(sourceDirs)
            addAll(fragmentClasspath)
            addAll(refinesPaths)
            addAll(friendPaths)
            for ((classpath) in compilerPlugins) addAll(classpath)
        }

        incrementalCache.execute(taskName.id.value, inputValues, inputFiles) {
            taskOutputRoot.path.clean()

            val existingSourceDirs = sourceDirs.filter { it.exists() }
            if (existingSourceDirs.isNotEmpty()) {
                existingSourceDirs.forEach {
                    if (!it.isDirectory()) {
                        userReadableError("Source directory '$it' exists, but it's not a directory, this is currently unsupported")
                    }
                }
                compileNativeSharedSources(
                    kotlinUserSettings = kotlinSettings,
                    compilerPlugins = compilerPlugins,
                    sourceDirectories = sourceDirs,
                    additionalSourceRoots = additionalKotlinJavaSourceDirs.map { SourceRoot(it.fragmentName, it.path) },
                    classpath = fragmentClasspath,
                    friendPaths = friendPaths,
                    refinesPaths = refinesPaths,
                    fragmentPlatforms = fragmentPlatforms,
                    nativeCompiler = nativeCompiler,
                )
            } else {
                logger.debug("No sources were found for ${fragment.identificationPhrase()}, skipping compilation")
            }

            return@execute IncrementalCache.ExecutionResult([taskOutputRoot.path.toAbsolutePath()])
        }

        return Result(
            metadataOutputRoot = taskOutputRoot.path.toAbsolutePath(),
            module = module,
            fragment = fragment,
        )
    }

    private fun checkFragment() {
        check(!fragment.isTest) { "Metadata compilation is not supported for test fragments: ${fragment.module.userReadableName}#${fragment.name}" }
        check (fragment.platforms.size > 1) { "Metadata compilation is not supported for single-platform fragments: ${fragment.module.userReadableName}#${fragment.name}" }
    }

    class Result(
        val metadataOutputRoot: Path,
        val module: AmperModule,
        val fragment: Fragment,
    ) : TaskResult

    private val logger = LoggerFactory.getLogger(javaClass)

    class Name(fragment: Fragment) : FragmentTaskName<Result>(
        fragment = fragment,
        internalName = "compileMetadata",
        operationMoniker = "compiling Kotlin metadata",
    )
}

/**
 * Returns these elements ordered from the most specific fragment to the most general one, so that a root fragment
 * (`common`) comes last. The fragment of each element is taken with [fragmentOf].
 *
 * This is only meaningful for fragments of a single module: fragments of different modules never refine each other,
 * so there is nothing to order between them.
 *
 * Specificity is defined by the position of a fragment in the refinement hierarchy: the more fragments a fragment
 * refines (transitively), the more specific it is. Since a fragment always refines strictly more fragments than any
 * fragment it refines, this puts every fragment before the ones it refines, even when the hierarchy is not a plain
 * chain. That's what makes the compiler pick an `actual` declaration from a refining fragment over the `expect` one
 * it actualizes, instead of the other way around.
 *
 * Equally specific fragments are unrelated, they are ordered by name so that the result is deterministic.
 *
 * See a similar function for sorting sourceSets of external dependencies
 * [MavenDependencyImpl.sortFromMostSpecificSourceSet]
 */
private fun <T> Iterable<T>.sortedFromMostSpecificFragment(fragmentOf: (T) -> Fragment): List<T> {
    val refinedFragmentsCounts = mutableMapOf<Fragment, Int>()
    // the refinement hierarchy of a fragment is walked once, and not on every comparison
    fun refinedFragmentsCount(fragment: Fragment) = refinedFragmentsCounts.getOrPut(fragment) {
        fragment.allFragmentDependencies(dependencyType = FragmentDependencyType.REFINE).count()
    }
    return sortedWith(
        compareByDescending<T> { refinedFragmentsCount(fragmentOf(it)) }
            .thenBy { fragmentOf(it).name }
    )
}
