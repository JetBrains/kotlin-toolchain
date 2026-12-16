/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.metadata

import org.jetbrains.amper.cli.context.AmperProjectTempRoot
import org.jetbrains.amper.cli.logging.infoNoConsole
import org.jetbrains.amper.core.AmperUserCacheRoot
import org.jetbrains.amper.engine.BuildTask
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.ModuleTaskName
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.dr.resolver.ModuleDependencies
import org.jetbrains.amper.frontend.publishingSettings
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.jar.JarConfig
import org.jetbrains.amper.jar.ZipInput
import org.jetbrains.amper.jar.writeJar
import org.jetbrains.amper.kotlin.native.asCommonizerTarget
import org.jetbrains.amper.maven.publish.isMultiplatformPublication
import org.jetbrains.amper.maven.publish.publicationCoordinates
import org.jetbrains.amper.stdlib.io.path.isEmptyDirectory
import org.jetbrains.amper.stdlib.io.path.listDirectoryEntriesIfExistsOrEmpty
import org.jetbrains.amper.tasks.MetadataCompileTask
import org.jetbrains.amper.tasks.TaskOutputRoot
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.artifacts.ArtifactTaskBase
import org.jetbrains.amper.tasks.native.CommonizeCInteropKlibsTask
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.div
import kotlin.io.path.exists

typealias GradleVariant = org.jetbrains.gradle.module.metadata.format.Variant
typealias KotlinProjectStructureVariant = org.jetbrains.kotlin.metadata.format.projectStructure.Variant

internal class AssembleAllMetadataTask (
    override val taskName: Name,
    override val module: AmperModule,
    private val moduleDependencies: ModuleDependencies,
    private val userCacheRoot: AmperUserCacheRoot,
    private val tempRoot: AmperProjectTempRoot,
    private val taskOutputRoot: TaskOutputRoot,
    private val incrementalCache: IncrementalCache,
    private val metadataDependencies: List<TaskDependency<MetadataCompileTask.Result>>,
    private val commonizedCinteropDependency: TaskDependency<CommonizeCInteropKlibsTask.Result>?,
): ArtifactTaskBase<AssembleAllMetadataTask.Result>(), BuildTask<AssembleAllMetadataTask.Result> {
    override val executionPool: ExecutionPool
        get() = ExecutionPool.IoIntensive

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(
        dependenciesResult: List<TaskResult>,
    ): Result {
        check(module.isMultiplatformPublication()) {
            "Running the task ${taskName.id} for the module ${module.userReadableName} is not allowed"
        }

        logger.infoNoConsole("Assembling all metadata artifact for module ${module.userReadableName}")

        taskOutputRoot.path.deleteRecursively()
        taskOutputRoot.path.createDirectories()

        // todo (AB): [AMPER-719] Add a test for the case where cinterop is declared for the fragment,
        //  but there is no actual sources are attached to the fragment except cinterop defs.
        //  (metadata compilation result is empty directory,
        //  but cinterop sourceSet is there and should be mentioned in the module descriptor)

        // todo (AB): [AMPER-719] Wrap into incremental cache

        val metadataCompilations = metadataDependencies.map { it.result }
        val commonizedCinteropResult = commonizedCinteropDependency?.result

        val projectStructureFilePath = generateKotlinProjectDescriptor(module, taskOutputRoot.path, metadataCompilations)

        val allMetadataJarPath = assembleAllMetadataJar(
            module, taskOutputRoot.path, metadataCompilations, projectStructureFilePath, commonizedCinteropResult)

        val allMetadataSourcesJarPath = if (module.publishingSettings.publishSources) {
            assembleAllMetadataSourcesJar(module, taskOutputRoot.path, metadataCompilations)
        } else null

        return Result(
            allMetadataJarPath = allMetadataJarPath,
            allMetadataSourcesJarPath = allMetadataSourcesJarPath,
            module = module,
        )
    }

    private fun assembleAllMetadataJar(
        module: AmperModule,
        outputDirectory: Path,
        metadataCompilations: List<MetadataCompileTask.Result>,
        projectStructureFilePath: Path,
        commonizedCinteropResult: CommonizeCInteropKlibsTask.Result?,
    ): Path? {
        // todo (AB): [AMPER-719] Wrap into incremental cache
        val moduleCoordinates = module.publicationCoordinates(Platform.COMMON)
        val artifactId = moduleCoordinates.artifactId
        val version = moduleCoordinates.version
            ?: error("Missing 'version' in publishing settings of module '${module.userReadableName}'")

        // Creating all-metadata JAR
        val inputDirs = buildList {
            // multiplatform sourceSets
            metadataCompilations.forEach {
                if (!it.metadataOutputRoot.isEmptyDirectory()) {
                    add(ZipInput(path = it.metadataOutputRoot, destPathInArchive = Path(it.fragment.sourceSetName())))
                }
            }

            // commonized cinterop sourceSets
            if (commonizedCinteropResult != null) {
                val commonizedCInterops = commonizedCinteropResult.path
                    .listDirectoryEntriesIfExistsOrEmpty().associateBy { it.fileName.toString() }
                if (commonizedCInterops.isNotEmpty()) {
                    module.fragments.filter { it.cinteropPath != null }.forEach { fragment ->
                        val commonizerTarget = fragment.platforms.asCommonizerTarget()
                        val commonizedCinteropsDir = commonizedCInterops[commonizerTarget.dirName]
                        // The commonized directory is added as a whole (instead of one input per klib), so that
                        // the '<sourceSet>-cinterop' directory itself gets an entry in the archive.
                        // Consumers look this entry up by name to detect the cinterop source set declared in
                        // 'sourceSetCInteropMetadataDirectory' of the project structure metadata,
                        // and KGP-published libraries have such an entry too.
                        if (commonizedCinteropsDir != null && !commonizedCinteropsDir.isEmptyDirectory()) {
                            add(
                                ZipInput(
                                    path = commonizedCinteropsDir,
                                    destPathInArchive = Path(cinteropMetadataDirectoryName(fragment)),
                                )
                            )
                        }
                    }
                }
            }

            add(ZipInput(projectStructureFilePath, Path("META-INF") / projectStructureFilePath.fileName))
        }

        if (inputDirs.isNotEmpty()) {
            val allMetadataJarPath = outputDirectory.resolve("$artifactId-metadata-$version.jar")
            allMetadataJarPath.createParentDirectories().writeJar(inputDirs, JarConfig())
            return allMetadataJarPath
        }

        return null
    }

    private fun assembleAllMetadataSourcesJar(
        module: AmperModule,
        outputDirectory: Path,
        metadataCompilations: List<MetadataCompileTask.Result>,
    ): Path? {
        // todo (AB): [AMPER-719] Wrap into incremental cache
        val moduleCoordinates = module.publicationCoordinates(Platform.COMMON)
        val artifactId = moduleCoordinates.artifactId
        val version = moduleCoordinates.version
            ?: error("Missing 'version' in publishing settings of module '${module.userReadableName}'")

        // Creating all-metadata sources JAR
        val inputDirs = buildList {
            metadataCompilations.forEach {
                val fragment = it.fragment
                addAll(
                    fragment.sourceRoots
                    .filter { it.exists() }
                    .map { ZipInput(path = it, destPathInArchive = Path(fragment.sourceSetName())) }
                )
            }
        }

        val allMetadataSourcesJarPath = outputDirectory.resolve("$artifactId-kotlin-$version-sources.jar")
        allMetadataSourcesJarPath.createParentDirectories().writeJar(inputDirs, JarConfig())
        return allMetadataSourcesJarPath
    }

    override val isTest = false
    override val platform = Platform.COMMON
    override val buildType = null

    class Result(
        val allMetadataJarPath: Path?,
        val allMetadataSourcesJarPath: Path?,
        val module: AmperModule,
    ) : TaskResult

    private val logger = LoggerFactory.getLogger(javaClass)

    class Name(module: AmperModule) : ModuleTaskName<Result>(
        module = module,
        internalName = "assembleMetadata",
        operationMoniker = "assembling all metadata",
    )
}