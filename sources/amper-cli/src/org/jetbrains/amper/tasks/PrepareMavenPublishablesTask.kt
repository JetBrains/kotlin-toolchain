/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.amper.concurrency.flatMapConcurrently
import org.jetbrains.amper.concurrency.mapConcurrently
import org.jetbrains.amper.dependency.resolution.MavenCoordinates
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.ModuleTaskName
import org.jetbrains.amper.engine.Task
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.isDescendantOf
import org.jetbrains.amper.frontend.publishingSettings
import org.jetbrains.amper.frontend.schema.Checksum
import org.jetbrains.amper.frontend.schema.effectiveArtifactId
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.incrementalcache.executeForSerializable
import org.jetbrains.amper.maven.publish.PublicationCoordinatesOverrides
import org.jetbrains.amper.maven.publish.isMultiplatformPublication
import org.jetbrains.amper.maven.publish.merge
import org.jetbrains.amper.maven.publish.publicationCoordinates
import org.jetbrains.amper.maven.publish.writePomFor
import org.jetbrains.amper.serialization.paths.SerializablePath
import org.jetbrains.amper.stdlib.collections.joinToString
import org.jetbrains.amper.stdlib.hashing.hash
import org.jetbrains.amper.swiftpm.SwiftPMImportMetadata
import org.jetbrains.amper.swiftpm.swiftPMJson
import org.jetbrains.amper.tasks.android.AndroidAarTask
import org.jetbrains.amper.tasks.compose.ComposeResourcesArchiveTask
import org.jetbrains.amper.tasks.jvm.JvmClassesJarTask
import org.jetbrains.amper.tasks.metadata.AssembleAllMetadataTask
import org.jetbrains.amper.tasks.metadata.KMP_RESOURCES_CLASSIFIER
import org.jetbrains.amper.tasks.metadata.KMP_RESOURCES_EXTENSION
import org.jetbrains.amper.tasks.metadata.cinteropClassifier
import org.jetbrains.amper.tasks.metadata.generateCommonGradleModuleMetadata
import org.jetbrains.amper.tasks.metadata.generateGradleMetadataForLeafPlatform
import org.jetbrains.amper.tasks.metadata.isCinteropClassifier
import org.jetbrains.amper.tasks.metadata.kotlinToolingMetadataFor
import org.jetbrains.amper.tasks.metadata.readKlibAbiVersion
import org.jetbrains.amper.tasks.native.NativeCInteropGenerateKlibTask
import org.jetbrains.amper.tasks.native.NativeCompileKlibTask
import org.jetbrains.amper.tasks.native.swiftpm.SWIFTPM_METADATA_CLASSIFIER
import org.jetbrains.amper.tasks.native.swiftpm.SWIFTPM_METADATA_EXTENSION
import org.jetbrains.amper.tasks.native.swiftpm.swiftPMImportMetadataForPublication
import org.jetbrains.amper.tasks.web.WebCompileKlibTask
import org.jetbrains.kotlin.tooling.metadata.KOTLIN_TOOLING_METADATA_CLASSIFIER
import org.jetbrains.kotlin.tooling.metadata.KotlinToolingMetadata
import org.jetbrains.kotlin.tooling.metadata.writeTo
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readBytes
import kotlin.io.path.writeText

class PrepareMavenPublishablesTask(
    override val taskName: Name,
    private val module: AmperModule,
    private val taskOutputRoot: TaskOutputRoot,
    private val incrementalCache: IncrementalCache,
    private val externalDependencies: List<TaskDependency<ResolveExternalDependenciesTask.Result>>,
    private val publishableDependencies: List<TaskDependency<TaskResult>>,
) : Task<PrepareMavenPublishablesTask.Result> {
    override val executionPool: ExecutionPool
        get() = ExecutionPool.CpuIntensive

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): Result {
        val depsCoordinatesOverrides = externalDependencies
            .map { it.result.coordinateOverridesForPublishing }
            .merge()

        val platforms = if (module.isMultiplatformPublication()) module.leafPlatforms + Platform.COMMON else module.leafPlatforms
        val coordsPerPlatform = platforms.associateWith { module.publicationCoordinates(platform = it) }
        val modulePublishablesFromOtherTasks = publishableDependencies
            .flatMap { it.result.toMavenPublishables(coordsPerPlatform) }

        // Only multiplatform libraries describe themselves with tooling metadata, just like in Gradle builds.
        val toolingMetadata = if (module.isMultiplatformPublication()) {
            kotlinToolingMetadataFor(
                module = module,
                konanAbiVersion = findKonanAbiVersion(coordsPerPlatform, modulePublishablesFromOtherTasks),
            )
        } else null

        val swiftPMMetadata = module.swiftPMImportMetadataForPublication()

        val publishables = incrementalCache.executeForSerializable<List<MavenPublishable>>(
            key = taskName.id.value,
            inputValues = mapOf(
                "platforms" to platforms.joinToString(),
                "depsCoordinatesOverrides" to Json.encodeToString(depsCoordinatesOverrides),
                "coordsPerPlatform" to Json.encodeToString(coordsPerPlatform),
                "modulePublishablesFromOtherTasks" to Json.encodeToString(modulePublishablesFromOtherTasks),
                "moduleInfo" to Json.encodeToString(listOf(module.userReadableName, module.description)),
                "checksums" to module.publishingSettings.checksums.joinToString(),
                "publishSources" to module.publishingSettings.publishSources.toString(),
                "toolingMetadata" to toolingMetadata?.let { Json.encodeToString(it) }.orEmpty(),
                "swiftPMMetadata" to swiftPMMetadata?.let { swiftPMJson.encodeToString(it) }.orEmpty(),
            ),
            inputFiles = modulePublishablesFromOtherTasks.map { it.path },
        ) {
            taskOutputRoot.path.deleteRecursively()
            taskOutputRoot.path.createDirectories()

            assertNoDirectories(modulePublishablesFromOtherTasks)

            val poms = coordsPerPlatform.map { [platform, coords] ->
                generatePomFile(
                    module = module,
                    platform = platform,
                    overrides = depsCoordinatesOverrides,
                    hasMainArtifact = modulePublishablesFromOtherTasks.singleWithCoordinatesOrNull(coords) != null,
                ).toMavenPublishable(coords)
            }
            val meaningfulPublishables = mutableListOf<MavenPublishable>()
            meaningfulPublishables.addAll(poms)
            meaningfulPublishables.addAll(modulePublishablesFromOtherTasks)
            toolingMetadata?.let { meaningfulPublishables.add(generateToolingMetadataPublishable(it, coordsPerPlatform)) }
            val swiftPMMetadataPublishable = swiftPMMetadata
                ?.let { generateSwiftPMMetadataPublishable(it, coordsPerPlatform) }
                ?.also { meaningfulPublishables.add(it) }

            val checksumsToPublish = module.publishingSettings.checksums
            val checksumPublishables = mutableMapOf<String, List<MavenPublishable>>()

            // Checksums are required for Gradle metadata generation, we have to calculate them at this point.
            checksumPublishables.putAll(meaningfulPublishables
                .flatMapConcurrently { listOf(it.path.toAbsolutePath().toString() to generateChecksums(it, checksumsToPublish)) }
                .toMap()
            )

            generateGradleMetadata(checksumPublishables, coordsPerPlatform, modulePublishablesFromOtherTasks, depsCoordinatesOverrides, swiftPMMetadataPublishable)
                .also {
                    meaningfulPublishables.addAll(it)
                    checksumPublishables.putAll(
                        it.flatMapConcurrently {
                            listOf(it.path.toAbsolutePath().toString() to generateChecksums(it, checksumsToPublish))
                        }.toMap()
                    )
                }

            meaningfulPublishables + checksumPublishables.values.flatten()
        }

        return Result(publishables)
    }

    /**
     * Reads the ABI version of the Kotlin/Native compiler from one of the klibs published for the native platforms of
     * this module, or returns null if this module publishes no native klib (a native module without sources, for
     * instance).
     *
     * All native platforms are compiled by the same compiler, so any of their klibs reports the same version.
     */
    private suspend fun findKonanAbiVersion(
        coordsPerPlatform: Map<Platform, MavenCoordinates>,
        modulePublishablesFromOtherTasks: List<MavenPublishable>,
    ): String? = coordsPerPlatform
        .filterKeys { it.isDescendantOf(Platform.NATIVE) }
        .values
        .firstNotNullOfOrNull { coords ->
            modulePublishablesFromOtherTasks
                .firstOrNull { it.coordinates == coords && it.mavenArtifactExtension == "klib" }
                ?.let { readKlibAbiVersion(it.path) }
        }

    /**
     * Writes the tooling metadata of this multiplatform library, and returns it as an artifact of the root
     * publication, with the classifier and extension that its consumers expect.
     *
     * Note: this artifact is not part of any Gradle metadata variant, exactly like in Gradle publications.
     */
    private suspend fun generateToolingMetadataPublishable(
        toolingMetadata: KotlinToolingMetadata,
        coordsPerPlatform: Map<Platform, MavenCoordinates>,
    ): MavenPublishable {
        val toolingMetadataFile = withContext(Dispatchers.IO) {
            toolingMetadata.writeTo(taskOutputRoot.path)
        }
        val coords = coordsPerPlatform.getValue(Platform.COMMON).copy(classifier = KOTLIN_TOOLING_METADATA_CLASSIFIER)
        return toolingMetadataFile.toMavenPublishable(coords)
    }

    /**
     * Writes the SwiftPM metadata of this library and returns it as an artifact of the root publication, with the
     * classifier and extension that its consumers expect.
     *
     * Contrary to the tooling metadata, this artifact is also exposed in a dedicated Gradle metadata variant, exactly
     * like in Gradle publications, which is how consumers discover it.
     */
    private suspend fun generateSwiftPMMetadataPublishable(
        swiftPMMetadata: SwiftPMImportMetadata,
        coordsPerPlatform: Map<Platform, MavenCoordinates>,
    ): MavenPublishable {
        val coords = coordsPerPlatform.getValue(Platform.COMMON).copy(classifier = SWIFTPM_METADATA_CLASSIFIER)
        val metadataFile = taskOutputRoot.path.resolve(coords.mavenFileName(SWIFTPM_METADATA_EXTENSION))
        withContext(Dispatchers.IO) {
            metadataFile.writeText(swiftPMJson.encodeToString(swiftPMMetadata))
        }
        return metadataFile.toMavenPublishable(coords, extension = SWIFTPM_METADATA_EXTENSION)
    }

    private suspend fun generateGradleMetadata(
        checksumPublishables: Map<String, List<MavenPublishable>>,
        coordsPerPlatform: Map<Platform, MavenCoordinates>,
        modulePublishablesFromOtherTasks: List<MavenPublishable>,
        overrides: PublicationCoordinatesOverrides,
        swiftPMMetadata: MavenPublishable?,
    ): List<MavenPublishable> = buildList {
        addAll(
            generateGradleMetadataForLeafPlatforms(
                checksumPublishables, coordsPerPlatform, modulePublishablesFromOtherTasks, overrides
            )
        )
        generateCommonGradleMetadata(checksumPublishables, coordsPerPlatform, modulePublishablesFromOtherTasks, swiftPMMetadata)
            ?.also { add(it) }
    }

    suspend fun generateGradleMetadataForLeafPlatforms(
        checksumPublishables: Map<String, List<MavenPublishable>>,
        coordsPerPlatform: Map<Platform, MavenCoordinates>,
        modulePublishablesFromOtherTasks: List<MavenPublishable>,
        overrides: PublicationCoordinatesOverrides,
    ): List<MavenPublishable> =
        coordsPerPlatform.filterNot { it.key == Platform.COMMON }
            .entries
            .mapConcurrently { [platform, coords] ->
                // Modules without sources don't produce any main artifact for the platform (no klib, for instance),
                // and that's OK: the publication then only contains the POM, the metadata, and the sources jar.
                val platformSpecificArtifact = modulePublishablesFromOtherTasks.singleWithCoordinatesOrNull(coords)
                val platformSpecificCinteropArtifacts = modulePublishablesFromOtherTasks.filter {
                    it.coordinates.isCinteropClassifier && it.coordinates.copy(classifier = null) == coords
                }

                val sourcesJar = findSourcesArtifactFor(coords, modulePublishablesFromOtherTasks)
                val kmpResourcesArchive = modulePublishablesFromOtherTasks.findKmpResourcesArchiveFor(coords)
                generateGradleMetadataForLeafPlatform(
                    module,
                    platform,
                    taskOutputRoot.path,
                    checksumPublishables,
                    platformSpecificArtifact,
                    platformSpecificCinteropArtifacts,
                    sourcesJar,
                    kmpResourcesArchive,
                    overrides
                ).toMavenPublishable(coords)
            }

    private suspend fun generateCommonGradleMetadata(
        checksumPublishables: Map<String, List<MavenPublishable>>,
        coordsPerPlatform: Map<Platform, MavenCoordinates>,
        modulePublishablesFromOtherTasks: List<MavenPublishable>,
        swiftPMMetadata: MavenPublishable?,
    ): MavenPublishable? {
        if (!module.isMultiplatformPublication()) return null

        val commonCoordinates = module.publicationCoordinates(Platform.COMMON)

        val allMetadataArtifact = modulePublishablesFromOtherTasks.singleWithCoordinatesOrNull(commonCoordinates)
        val allMetadataSourcesArtifact = findSourcesArtifactFor(commonCoordinates, modulePublishablesFromOtherTasks)

        val allMetadataGradleModuleFile = generateCommonGradleModuleMetadata(
            module, taskOutputRoot.path,
            allMetadataJarPath = allMetadataArtifact?.path,
            allMetadataSourcesJarPath = allMetadataSourcesArtifact?.path,
            checksumPublishables,
            platformsWithKmpResources = coordsPerPlatform
                .filterValues { modulePublishablesFromOtherTasks.findKmpResourcesArchiveFor(it) != null }
                .keys,
            swiftPMMetadata = swiftPMMetadata,
        )
        val allMetadataGradleModulePublishable =
            allMetadataGradleModuleFile.toMavenPublishable(coordsPerPlatform[Platform.COMMON]!!)
        return allMetadataGradleModulePublishable
    }

    private fun findSourcesArtifactFor(
        coords: MavenCoordinates,
        modulePublishablesFromOtherTasks: List<MavenPublishable>,
    ): MavenPublishable? = if (module.publishingSettings.publishSources) {
        val sourceCoordinates = coords.copy(classifier = "sources")
        modulePublishablesFromOtherTasks.singleWithCoordinatesOrNull(sourceCoordinates)
    } else null

    /**
     * Returns the KMP resources archive published for the platform with the given [coords], or null if this module
     * publishes no resources for that platform.
     */
    private fun List<MavenPublishable>.findKmpResourcesArchiveFor(coords: MavenCoordinates): MavenPublishable? =
        singleWithCoordinatesOrNull(coords.copy(classifier = KMP_RESOURCES_CLASSIFIER))

    private fun assertNoDirectories(publishables: List<MavenPublishable>) {
        val directoryPublishables = publishables.filter { it.path.isDirectory() }
        if (directoryPublishables.isNotEmpty()) {
            error("The following publishables point to a directory, but Maven publishing only accepts files " +
                    "as artifacts:\n${directoryPublishables.joinToString("\n") { " - $it" }}")
        }
    }

    private fun generatePomFile(
        module: AmperModule,
        platform: Platform,
        overrides: PublicationCoordinatesOverrides,
        hasMainArtifact: Boolean,
    ): Path {
        val artifactId = module.publishingSettings.effectiveArtifactId(module)
        val tempPath = taskOutputRoot.path.resolve("$artifactId-${platform.pretty}.pom")
        tempPath.writePomFor(module, platform, overrides, gradleMetadataComment = true, hasMainArtifact = hasMainArtifact)
        return tempPath
    }

    private suspend fun generateChecksums(
        publishable: MavenPublishable,
        checksumsToPublish: List<Checksum>,
    ): List<MavenPublishable> = checksumsToPublish.mapConcurrently { algorithm ->
        generateChecksum(publishable, algorithm)
    }

    private suspend fun generateChecksum(publishable: MavenPublishable, algorithm: Checksum): MavenPublishable =
        withContext(Dispatchers.IO) {
            val algorithmExtension = algorithm.mavenArtifactExtensionSuffix
            val checksum = publishable.path.readBytes().hash(algorithm.algorithmName).toHexString()
            val checksumFileName = publishable.coordinates.mavenFileName(publishable.mavenArtifactExtension)
            val checksumFile = taskOutputRoot.path.resolve("checksums/$checksumFileName.$algorithmExtension")
            checksumFile.createParentDirectories().writeText(checksum)
            publishable.copy(
                mavenArtifactExtension = "${publishable.mavenArtifactExtension}.$algorithmExtension",
                path = checksumFile,
            )
        }

    class Result(override val publishables: List<MavenPublishable>) : MavenPublishablesResult

    class Name(module: AmperModule) : ModuleTaskName<Result>(
        module = module,
        internalName = "prepareMavenPublishables",
        operationMoniker = "preparing maven publishing",
    )
}

/**
 * The result of a task producing all the files of a Maven publication.
 */
interface MavenPublishablesResult : TaskResult {
    val publishables: List<MavenPublishable>
}

@Serializable
data class MavenPublishable(
    /**
     * The Maven coordinates to use when publishing.
     */
    val coordinates: MavenCoordinates,
    /**
     * The file extension of the artifact as it should appear in the Maven publication, without the leading dot.
     */
    val mavenArtifactExtension: String,
    /**
     * The path to the publishable file.
     */
    val path: SerializablePath,
) {
    /**
     * Whether this publishable is a signature file. This matters because we don't want to generate checksums for those.
     */
    val isSignature: Boolean
        get() = mavenArtifactExtension.endsWith("asc")

    val isChecksum: Boolean
        get() = Checksum.entries.any { mavenArtifactExtension.endsWith(it.mavenArtifactExtensionSuffix) }
}

private val Checksum.mavenArtifactExtensionSuffix get() = algorithmName.lowercase().replace("-", "")

/**
 * The name this artifact must have in the Maven repository layout: `<artifactId>-<version>[-<classifier>].<extension>`.
 *
 * Files derived from an artifact (checksums, signatures) must be named after this, and *not* after the name of the
 * file they are derived from: the same file name can be produced for several platforms (all klibs are named
 * `<moduleName>.klib`, for instance), so deriving from it makes the outputs of different platforms overwrite each
 * other, and each artifact then gets published with some other platform's checksum or signature.
 */
internal fun MavenCoordinates.mavenFileName(extension: String): String {
    val nonNullVersion = version ?: error("Missing 'version' in Maven coordinates: ${toPrettyString()}")
    val classifierSuffix = classifier?.let { "-$it" } ?: ""
    return "$artifactId-$nonNullVersion$classifierSuffix.$extension"
}

/**
 * Returns the publishable with the given [coordinates], or null if no task produced such an artifact.
 *
 * A missing artifact is not an error: modules without sources are valid (only the `module.yaml` file is required),
 * and they don't produce any artifact for some platforms (a klib for native platforms, for instance).
 */
private fun List<MavenPublishable>.singleWithCoordinatesOrNull(coordinates: MavenCoordinates): MavenPublishable? {
    val matches = filter { it.coordinates == coordinates }
    if (matches.size > 1) {
        error("Multiple publishable artifacts with the same coordinates $coordinates:\n" +
                matches.joinToString("\n") { " - ${it.path}" })
    }
    return matches.singleOrNull()
}

// TODO: Make a sealed task result for this.
private fun TaskResult.toMavenPublishables(coordsPerPlatform: Map<Platform, MavenCoordinates>) = when (this) {
    is JvmClassesJarTask.Result -> listOf(toMavenPublishable(coordsPerPlatform))
    is SourcesJarTask.Result -> listOf(toMavenPublishable(coordsPerPlatform))
    is JavadocJarTask.Result -> listOf(toMavenPublishable(coordsPerPlatform))
    is NativeCompileKlibTask.Result -> toMavenPublishables(coordsPerPlatform)
    is NativeCInteropGenerateKlibTask.Result -> toMavenPublishables(coordsPerPlatform)
    is WebCompileKlibTask.Result -> toMavenPublishables(coordsPerPlatform)
    is ResolveExternalDependenciesTask.Result -> emptyList() // this is just for coords overrides, not extra artifacts
    is AssembleAllMetadataTask.Result -> toMavenPublishables(coordsPerPlatform)
    is AndroidAarTask.Result -> toMavenPublishables(coordsPerPlatform)
    is ComposeResourcesArchiveTask.Result -> toMavenPublishables(coordsPerPlatform)
    is EmptyTaskResult -> emptyList() // task ia noop and has not produced a result
    else -> error("Unsupported dependency result: ${javaClass.name}")
}

private fun JvmClassesJarTask.Result.toMavenPublishable(coordsPerPlatform: Map<Platform, MavenCoordinates>): MavenPublishable =
    jarPath.toMavenPublishable(coordsPerPlatform.getValue(platform))

private fun SourcesJarTask.Result.toMavenPublishable(coordsPerPlatform: Map<Platform, MavenCoordinates>): MavenPublishable =
    jarPath.toMavenPublishable(coordsPerPlatform.getValue(platform).copy(classifier = "sources"))

private fun JavadocJarTask.Result.toMavenPublishable(coordsPerPlatform: Map<Platform, MavenCoordinates>): MavenPublishable =
    jarPath.toMavenPublishable(coordsPerPlatform.getValue(platform).copy(classifier = "javadoc"))

private fun NativeCompileKlibTask.Result.toMavenPublishables(
    coordsPerPlatform: Map<Platform, MavenCoordinates>
): List<MavenPublishable> = listOfNotNull(compiledKlib?.toMavenPublishable(coordsPerPlatform.getValue(platform)))

private fun NativeCInteropGenerateKlibTask.Result.toMavenPublishables(
    coordsPerPlatform: Map<Platform, MavenCoordinates>
): List<MavenPublishable> = path.listDirectoryEntries()
    .filter { it.extension == "klib" }
    // sorted, so that the order of cinterop artifacts in the Gradle module metadata is reproducible
    .sorted()
    .map {
        val cinteropKLibCoordinates = coordsPerPlatform.getValue(platform).copy(classifier = it.cinteropClassifier())
        it.toMavenPublishable(cinteropKLibCoordinates)
    }

private fun WebCompileKlibTask.Result.toMavenPublishables(
    coordsPerPlatform: Map<Platform, MavenCoordinates>
): List<MavenPublishable> = listOfNotNull(compiledKlib?.toMavenPublishable(coordsPerPlatform.getValue(platform)))

private fun AssembleAllMetadataTask.Result.toMavenPublishables(
    coordsPerPlatform: Map<Platform, MavenCoordinates>
): List<MavenPublishable> = listOfNotNull(
    allMetadataJarPath?.toMavenPublishable(coordsPerPlatform.getValue(Platform.COMMON)),
    allMetadataSourcesJarPath?.toMavenPublishable(coordsPerPlatform.getValue(Platform.COMMON).copy(classifier = "sources")  ),
)

private fun AndroidAarTask.Result.toMavenPublishables(
    coordsPerPlatform: Map<Platform, MavenCoordinates>
): List<MavenPublishable> = [ aarPath.toMavenPublishable(coordsPerPlatform.getValue(Platform.ANDROID)) ]

private fun ComposeResourcesArchiveTask.Result.toMavenPublishables(
    coordsPerPlatform: Map<Platform, MavenCoordinates>
): List<MavenPublishable> = if (archivePath == null) [] else [
    archivePath.toMavenPublishable(
        coords = coordsPerPlatform.getValue(platform).copy(classifier = KMP_RESOURCES_CLASSIFIER),
        extension = KMP_RESOURCES_EXTENSION,
    )
]

private fun Path.toMavenPublishable(
    coords: MavenCoordinates,
    extension: String = this.extension,
): MavenPublishable = MavenPublishable(
    coordinates = coords,
    mavenArtifactExtension = extension,
    path = this,
)