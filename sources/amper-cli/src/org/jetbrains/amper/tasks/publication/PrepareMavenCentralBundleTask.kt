/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.publication

import kotlinx.serialization.json.Json
import org.jetbrains.amper.cli.userReadableError
import org.jetbrains.amper.dependency.resolution.MavenCoordinates
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.ModuleTaskName
import org.jetbrains.amper.engine.PackageTask
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.incrementalcache.executeForFiles
import org.jetbrains.amper.jar.ZipConfig
import org.jetbrains.amper.jar.ZipInput
import org.jetbrains.amper.jar.writeZip
import org.jetbrains.amper.tasks.MavenPublishable
import org.jetbrains.amper.tasks.MavenPublishablesResult
import org.jetbrains.amper.tasks.PackageTaskResult
import org.jetbrains.amper.tasks.TaskOutputRoot
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.mavenFileName
import org.jetbrains.amper.util.BuildType
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.createParentDirectories

class PrepareMavenCentralBundleTask(
    override val taskName: Name,
    override val module: AmperModule,
    private val incrementalCache: IncrementalCache,
    private val taskOutputRoot: TaskOutputRoot,
    private val publishablesDependency: TaskDependency<MavenPublishablesResult>,
) : PackageTask<PrepareMavenCentralBundleTask.Result> {
    override val executionPool: ExecutionPool
        get() = ExecutionPool.IoIntensive

    override val format: PackageTask.Format = PackageTask.Format.MavenCentralBundle
    override val platform: Platform? = null // we bundle all platforms together
    override val buildType: BuildType? = null

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(
        dependenciesResult: List<TaskResult>,
    ): Result {
        val allPublishables = publishablesDependency.result.publishables

        val zip = incrementalCache.executeForFiles(
            key = "${taskName.id.value}-zip-bundle",
            inputValues = mapOf("publishables" to Json.encodeToString(allPublishables)),
            inputFiles = allPublishables.map { it.path },
        ) {
            val zipInputs = allPublishables.map { it.toZipInput() }
            val zipOutputPath = taskOutputRoot.path.resolve("${module.userReadableName}-central-bundle.zip").createParentDirectories()
            zipOutputPath.writeZip(zipInputs, ZipConfig())
            listOf(zipOutputPath)
        }.single()

        return Result(zip)
    }

    class Result(val mavenCentralZipBundle: Path) : PackageTaskResult {
        override val packagePaths: List<Path>
            get() = listOf(mavenCentralZipBundle)
    }

    class Name(module: AmperModule) : ModuleTaskName<Result>(
        module = module,
        internalName = "prepareMavenCentralBundle",
        operationMoniker = "preparing the bundle for Maven Central",
    )
}

private fun MavenPublishable.toZipInput(): ZipInput = ZipInput(
    path = path,
    destPathInArchive = coordinates.toMavenCentralZipPath(mavenArtifactExtension),
)

private fun MavenCoordinates.toMavenCentralZipPath(extension: String): Path {
    val nonNullVersion = version ?: error("Missing 'version' in MavenPublishable coordinates: $this")
    if ("SNAPSHOT" in nonNullVersion) {
        userReadableError("SNAPSHOT versions are not supported on Maven Central. Cannot publish $this")
    }
    // No need for SNAPSHOT transformation here (<version>-<timestamp>-<build>) because Maven Central does not
    // support SNAPSHOT versions anyway.
    return Path("${groupId.replace('.', '/')}/$artifactId/$nonNullVersion/${mavenFileName(extension)}")
}
