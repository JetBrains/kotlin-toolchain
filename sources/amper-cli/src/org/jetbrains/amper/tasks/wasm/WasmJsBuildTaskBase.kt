/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.wasm

import org.apache.maven.artifact.versioning.ComparableVersion
import org.jetbrains.amper.BuildPrimitives
import org.jetbrains.amper.CliReportingMavenResolver
import org.jetbrains.amper.cli.context.AmperProjectTempRoot
import org.jetbrains.amper.compilation.KotlinCompilationType
import org.jetbrains.amper.core.AmperUserCacheRoot
import org.jetbrains.amper.core.extract.extractFileToLocation
import org.jetbrains.amper.dependency.resolution.MavenDependencyNode
import org.jetbrains.amper.dependency.resolution.ResolutionPlatform
import org.jetbrains.amper.dependency.resolution.ResolutionScope
import org.jetbrains.amper.dependency.resolution.dependencyPaths
import org.jetbrains.amper.dependency.resolution.distinctBfsSequence
import org.jetbrains.amper.engine.BuildTask
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.TaskName
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.dr.resolver.ModuleDependencies
import org.jetbrains.amper.frontend.dr.resolver.ModuleDependencies.Companion.toRepository
import org.jetbrains.amper.frontend.isDescendantOf
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.incrementalcache.executeForFiles
import org.jetbrains.amper.stdlib.io.path.clean
import org.jetbrains.amper.tasks.ResolveExternalDependenciesTask
import org.jetbrains.amper.tasks.TaskOutputRoot
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.artifacts.ArtifactTaskBase
import org.jetbrains.amper.tasks.artifacts.Selectors
import org.jetbrains.amper.tasks.artifacts.api.Quantifier
import org.jetbrains.amper.tasks.compose.MergedPreparedComposeResourcesDirArtifact
import org.jetbrains.amper.tasks.compose.externalComposeResources
import org.jetbrains.amper.tasks.compose.moduleComposeResources
import org.jetbrains.amper.tasks.compose.packageComposeResources
import org.jetbrains.amper.tasks.web.NpmInstallTask
import org.jetbrains.amper.tasks.web.NpmInstallTask.Companion.json
import org.jetbrains.amper.tasks.web.WebLinkTask
import org.jetbrains.amper.tasks.web.generateImportMap
import org.jetbrains.amper.util.BuildType
import java.nio.file.Path
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.relativeTo
import kotlin.io.path.writeText

internal abstract class WasmJsBuildTaskBase(
    override val platform: Platform,
    override val module: AmperModule,
    override val buildType: BuildType,
    protected val taskOutputPath: TaskOutputRoot,
    override val taskName: TaskName<Result>,
    private val tempRoot: AmperProjectTempRoot,
    private val incrementalCache: IncrementalCache,
    private val userCacheRoot: AmperUserCacheRoot,
    private val moduleDependencies: ModuleDependencies,
    private val externalDependencies: TaskDependency<ResolveExternalDependenciesTask.Result>,
    private val linkedExecutable: TaskDependency<WebLinkTask.Result>,
    private val npmInstall: TaskDependency<NpmInstallTask.Result>,
) : ArtifactTaskBase<WasmJsBuildTaskBase.Result>(), BuildTask<WasmJsBuildTaskBase.Result> {
    override val executionPool: ExecutionPool
        get() = ExecutionPool.IoIntensive

    init {
        require(platform.isLeaf)
        require(platform.isDescendantOf(Platform.WASM_JS))
    }

    /**
     * Compose resources of this module and of all its module dependencies, already laid out under their
     * `composeResources/<package>/` packaging dirs. They have to be served next to `index.html`, because this is
     * where the generated accessors expect to find them at runtime.
     */
    private val composeResources by Selectors.fromModuleWithDependencies(
        type = MergedPreparedComposeResourcesDirArtifact::class,
        module = module,
        moduleDependencies = moduleDependencies,
        platform = platform,
        isTest = false,
        quantifier = Quantifier.AnyOrNone,
    )

    private val mavenResolver by lazy {
        CliReportingMavenResolver(userCacheRoot, incrementalCache)
    }

    abstract val nodeModulesPrefix: String

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(): Result {
        val linkedDir = linkedExecutable.result.linkedBinary
            ?: return Result(appPath = null)

        val fragments = module.fragments.filter {
            it.platforms.contains(platform) && it.isTest == isTest
        }

        val nodeModulesPath = npmInstall.result.nodeModulesPath
        val importMap = nodeModulesPath
            ?.let(::generateImportMap) ?: emptyMap()

        val resourcesPaths = fragments
            .map { it.resourcesPath }
            .filter { it.exists() }

        val composeResourcesMergedDirs = composeResources.filter { it.path.isDirectory() }
        val composeResourcesOrigins = composeResourcesMergedDirs.moduleComposeResources()
        val externalComposeResourcesArchives = externalDependencies.result.kmpResourcesArchives

        val skikoRuntimeArchives = resolveSkikoRuntimeArchives()

        incrementalCache.executeForFiles(
            taskName.id.value,
            inputValues = importMap.mapValues { it.value.invariantSeparatorsPathString },
            inputFiles = [linkedDir] + skikoRuntimeArchives +
                    resourcesPaths + composeResourcesMergedDirs.map { it.path } +
                    externalComposeResourcesArchives,
        ) {
            taskOutputPath.path.clean()

            // The `resources` of the fragments are not a part of this packaging (they are plain source set
            // resources in KGP), they are copied last below and override everything else.
            packageComposeResources(
                origins = externalComposeResourcesArchives.externalComposeResources(userCacheRoot) +
                        composeResourcesOrigins,
                outputDir = taskOutputPath.path,
            )

            BuildPrimitives.copy(
                from = linkedDir,
                to = taskOutputPath.path,
                overwrite = true,
            )

            resourcesPaths
                .forEach { resource ->
                    BuildPrimitives.copy(
                        from = resource,
                        to = taskOutputPath.path,
                        overwrite = true,
                    )
                }

            processHtmlFile()

            processNodeModulesWithImportMap(importMap, nodeModulesPath)

            skikoRuntimeArchives.forEach { copySkikoRuntime(it) }

            listOf(taskOutputPath.path)
        }

        return Result(taskOutputPath.path)
    }

    /**
     * Returns the archives with the runtime files (`.mjs` and `.wasm`) of all the Skiko modules this module depends on.
     *
     * Skiko consists of the core module and extension modules (e.g., Skottie), and each of them publishes its own archive.
     * The set of extension modules differs between Skiko versions, so they are discovered in the dependency graph.
     */
    context(executionContext: TaskGraphExecutionContext)
    private suspend fun resolveSkikoRuntimeArchives(): List<Path> {
        val resolvedGraph =
            mavenResolver.resolve(moduleDependencies = moduleDependencies, isTest = isTest, leafPlatformsOnly = true)

        val skikoArtifacts = resolvedGraph.root.distinctBfsSequence()
            .filterIsInstance<MavenDependencyNode>()
            .filter { it.dependency.coordinates.groupId == SKIKO_GROUP }
            .distinctBy { it.dependency.coordinates.artifactId }
            .toList()

        val skikoModules = skikoArtifacts
            .map { it.dependency.coordinates }
            .filter { it.artifactId.endsWith(SKIKO_WASM_JS_ARTIFACT_SUFFIX) }
            .takeIf { it.isNotEmpty() }
            ?: return []

        val modulesWithRuntimeClassifier = skikoModules
            .filter { ComparableVersion(it.version) >= SKIKO_CLASSIFIER_LAYOUT_VERSION }

        return if (modulesWithRuntimeClassifier.isEmpty()) {
            skikoArtifacts
                .single { it.dependency.coordinates.artifactId == SKIKO_LEGACY_RUNTIME_ARTIFACT }
                .dependencyPaths()
        } else {
            mavenResolver.resolve(
                coordinates = modulesWithRuntimeClassifier.map { it.copy(classifier = SKIKO_RUNTIME_CLASSIFIER) },
                repositories = module.mavenResolveRepositories.map { it.toRepository() },
                scope = ResolutionScope.RUNTIME,
                platform = ResolutionPlatform.WASM_JS,
                resolveSourceMoniker = "Skiko runtime: ${modulesWithRuntimeClassifier.joinToString()}",
                transitive = false,
            ).root.dependencyPaths()
        }
    }

    internal open suspend fun processNodeModulesWithImportMap(
        importMap: Map<String, Path>,
        nodeModulesPath: Path?,
    ) {
        val relativeImportMap = importMap.mapValues { [_, path] ->
            // if importMap is not empty, nodeModulesPath is not null
            val nodeModulesDir = nodeModulesPath!!
            val relativeFile = path.relativeTo(nodeModulesDir)

            "$nodeModulesPrefix/${relativeFile.invariantSeparatorsPathString}"
        }

        val result = mapOf("imports" to relativeImportMap)

        val resultImportMapLoader = taskOutputPath.path.resolve("import-map-loader.js")

        val importMapString = json.encodeToString(result)
        resultImportMapLoader.writeText(
            """
                |const script = document.createElement('script');
                |script.type = 'importmap';
                |script.textContent = JSON.stringify($importMapString);
                |document.currentScript.after(script);
                """.trimMargin()
        )
    }

    private suspend fun copySkikoRuntime(skikoRuntimeArchive: Path) {
        // The extraction cleans the target directory, so each archive needs its own one
        val extractedRuntime = tempRoot.path / "skiko-runtime" / skikoRuntimeArchive.nameWithoutExtension

        extractFileToLocation(skikoRuntimeArchive, extractedRuntime)

        extractedRuntime
            .listDirectoryEntries()
            .filterNot { isUnusedSkikoRuntimeEntry(it.name) }
            .forEach {
                BuildPrimitives.copy(
                    from = it,
                    to = taskOutputPath.path.resolve(it.fileName),
                    overwrite = true,
                )
            }
    }

    abstract fun processHtmlFile()

    internal fun indexHtmlDefaultTemplateValues(): IndexHtmlDefaults {
        // The .mjs file referenced here is produced by the WebLinkTask BINARY link, so the same module name is used.
        val moduleName = KotlinCompilationType.BINARY.moduleName(module, isTest)
        val moduleFile = "$moduleName.mjs"
        val scriptLines = scriptLines(moduleFile)
        return IndexHtmlDefaults(
            moduleName,
            moduleFile,
            scriptLines
        )
    }

    internal fun scriptLines(moduleFile: String): String {
        return """
                <script src="import-map-loader.js"></script>
                <script src="$moduleFile" type="module"></script>
            """.trimIndent()
    }

    internal class IndexHtmlDefaults(
        val moduleName: String,
        val moduleFile: String,
        val scriptLines: String,
    )

    class Result(
        val appPath: Path?,
    ) : TaskResult
}

private const val SKIKO_GROUP = "org.jetbrains.skiko"
private const val SKIKO_WASM_JS_ARTIFACT_SUFFIX = "-wasm-js"
private const val SKIKO_RUNTIME_CLASSIFIER = "skiko-runtime"

/**
 * The separate artifact with the Skiko runtime files, published before [SKIKO_CLASSIFIER_LAYOUT_VERSION].
 */
private const val SKIKO_LEGACY_RUNTIME_ARTIFACT = "skiko-js-wasm-runtime"

/**
 * The first Skiko version where each module publishes its runtime files under the [SKIKO_RUNTIME_CLASSIFIER] classifier.
 */
private val SKIKO_CLASSIFIER_LAYOUT_VERSION = ComparableVersion("0.151.0")

/**
 * Whether the top-level entry [name] of a Skiko runtime archive is useless for a Wasm app running in a browser.
 *
 * Only known entries are excluded, so that the files added in future Skiko versions are not lost.
 */
private fun isUnusedSkikoRuntimeEntry(name: String): Boolean =
    name == "META-INF" ||
            // the loader for the D8 shell
            name == "skikod8.mjs" ||
            // Kotlin/JS accesses Skiko via global symbols, while Kotlin/Wasm imports the .mjs files directly.
            // These are `js-reexport-symbols.mjs` before Skiko 0.151.0, and `js-<module>-reexport-symbols.mjs` after.
            (name.startsWith("js-") && name.endsWith("reexport-symbols.mjs"))
