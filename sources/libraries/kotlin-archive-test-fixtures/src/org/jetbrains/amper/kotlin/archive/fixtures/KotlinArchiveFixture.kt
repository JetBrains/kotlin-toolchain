/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.kotlin.archive.fixtures

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.gradle.tooling.GradleConnector
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.stdlib.hashing.hash
import java.net.URI
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.absolute
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.pathString
import kotlin.io.path.relativeTo
import kotlin.io.path.walk

/**
 * Generates a fixture of the Kotlin Archive tests: a local Maven repository with the publications of
 * the given Gradle projects.
 *
 * [IncrementalCache] runs the generation only when the tracked inputs change, so a test run executes
 * the Gradle build only after the sources of the fixture change. Every generation is written into its
 * own numbered directory, and the cache records the path of the repository: a test process that
 * already resolved a repository path keeps reading a complete repository, a new generation never
 * rewrites it. The cache also locks the generation, so test processes running in parallel generate
 * the fixture once and share it.
 */
class KotlinArchiveFixture(
    private val outputRoot: Path = KotlinArchiveFixtureCaches.fixturesRoot,
    private val gradleUserHome: Path = KotlinArchiveFixtureCaches.gradleUserHome,
    private val gradleVersion: String,
    private val distributionUrl: String = distributionUrlOf(gradleVersion),
) {

    /**
     * Returns the local Maven repository with the publications of the [projects], generating a new one
     * when the tracked inputs changed since the last generation.
     *
     * The publications are built by the `publishAllPublicationsToFixtureRepository` task of each project,
     * which publishes into the repository given with the `fixtureRepositoryUrl` property.
     *
     * Each entry of [archivesMissingPlatforms] makes the publication in its module directory (the path of
     * the entry inside the repository, e.g., `org/example/test/sample/1.0`) incomplete:
     * the archive of the module misses the klibs of the platform (the value of the entry) on any host the build runs on,
     * while the module metadata of the publication keeps declaring the variants of the platform.
     */
    suspend fun ensureRepository(
        projects: List<Path>,
        archivesMissingPlatforms: Map<String, String> = emptyMap(),
    ): Path {
        // The cache tracks the input files by their absolute paths
        val absoluteProjects = projects.map { it.absolute() }
        val consumerRoot = outputRoot / consumerRootName(absoluteProjects)
        val cache = IncrementalCache(stateRoot = consumerRoot / CACHE_STATE, codeVersion = GENERATOR_VERSION)

        val result = cache.execute(
            key = REPOSITORY,
            inputValues = [
                "gradleVersion" to gradleVersion,
                "distributionUrl" to distributionUrl,
                "archivesMissingPlatforms" to archivesMissingPlatforms.entries
                    .sortedBy { it.key }
                    .joinToString(";") { "${it.key}=${it.value}" },
            ].toMap(),
            inputFiles = fixtureInputFiles(absoluteProjects),
        ) {
            val repository = withContext(Dispatchers.IO) {
                generate(absoluteProjects, archivesMissingPlatforms, consumerRoot)
            }
            IncrementalCache.ExecutionResult(
                outputFiles = repository.walk().filter { it.isRegularFile() }.toList(),
                outputValues = [REPOSITORY to repository.pathString].toMap(),
            )
        }

        return Path(result.outputValues.getValue(REPOSITORY))
    }

    /**
     * Generates the publications into the next numbered directory of [consumerRoot] and returns the
     * repository. A new generation never touches the previous one, so a test process that still reads
     * the previous repository keeps a complete repository.
     */
    private fun generate(
        projects: List<Path>,
        archivesMissingPlatforms: Map<String, String>,
        consumerRoot: Path,
    ): Path {
        val lastGeneration = consumerRoot.listDirectoryEntries()
            .mapNotNull { it.name.toIntOrNull() }
            .maxOrNull() ?: 0
        val repository = consumerRoot / "%04d".format(lastGeneration + 1) / REPOSITORY
        repository.createDirectories()

        for (project in projects) publishPublication(project, repository)
        for (missingPlatform in archivesMissingPlatforms) {
            makePublicationIncomplete(repository / missingPlatform.key, missingPlatform.value)
        }
        return repository
    }

    /**
     * Publishes the publications of the [project] into the [repository] with the Gradle Tooling API.
     * The build runs without the Gradle daemon, so nothing outlives the test run.
     */
    private fun publishPublication(project: Path, repository: Path) {
        try {
            GradleConnector.newConnector()
                .useGradleUserHomeDir(gradleUserHome.toFile())
                .useDistribution(URI(distributionUrl))
                .forProjectDirectory(project.toFile())
                .connect()
                .use { connection ->
                    connection.newBuild()
                        .withArguments(
                            "publishAllPublicationsToFixtureRepository",
                            "--console=plain",
                            "-PfixtureRepositoryUrl=${repository.toUri()}",
                        )
                        .setJvmArguments("-Dorg.gradle.daemon=false")
                        .setStandardOutput(System.out)
                        .setStandardError(System.err)
                        .run()
                }
        } catch (e: Exception) {
            throw IllegalStateException(
                "Generating the fixture failed: the Gradle build of $project didn't succeed. " +
                        "The full output of the build is above.",
                e,
            )
        }
    }

    /**
     * Removes the klibs of the [platform] from the archive of the module publication in [moduleDirectory]
     * and rewrites the size and the checksums of the archive in the module metadata.
     */
    private fun makePublicationIncomplete(moduleDirectory: Path, platform: String) {
        val karXz = moduleDirectory.listDirectoryEntries("*.kar.xz").singleOrNull()
            ?: error("No single Kotlin Archive found in $moduleDirectory to make the publication incomplete")
        val moduleMetadata = moduleDirectory.listDirectoryEntries("*.module").singleOrNull()
            ?: error("No single module metadata found in $moduleDirectory to describe the incomplete publication")

        removePlatformFromKarXz(karXz, platform)
        updateArchiveChecksumsInModuleMetadata(moduleMetadata, karXz)
    }

    /**
     * The name of the directory of this fixture consumer: the names of the fixture projects,
     * made unique by a hash of their paths, so the directories of two consumers
     * never share a generation.
     */
    private fun consumerRootName(projects: List<Path>): String {
        val shortName = projects.map { it.parent?.name ?: it.name }.joinToString("+")
            .replace(Regex("[^a-zA-Z0-9._+-]"), "_")
            .take(50)
        val pathsHash = projects.joinToString(";") { it.pathString }
            .hash("MD5").toHex().take(10)
        return "$shortName-$pathsHash"
    }

    private companion object {
        /** The name of the generated directory, and the key of its path in the cache state. */
        private const val REPOSITORY = "repository"

        private const val CACHE_STATE = "cache-state"

        /**
         * The version of the generation itself: publishing and stripping. The cache
         * discards its state when it changes, so every fixture is generated again.
         */
        private const val GENERATOR_VERSION = "kotlin archive fixture generator 1"
    }
}

/**
 * The regular files of the fixture [directories]: the inputs of the generation, except the files under
 * a directory named `build`, `.gradle` or `.kotlin`, which hold the outputs of local Gradle runs, not
 * the inputs of the fixture.
 */
internal fun fixtureInputFiles(directories: List<Path>): List<Path> = directories.flatMap { directory ->
    directory.walk()
        .filter { it.isRegularFile() }
        .filterNot { file -> file.relativeTo(directory).any { it.name in LOCAL_GRADLE_OUTPUT_DIRECTORIES } }
        .toList()
}

private val LOCAL_GRADLE_OUTPUT_DIRECTORIES = ["build", ".gradle", ".kotlin"]

/**
 * The URL of the [version] Gradle distribution through the JetBrains cache redirector, so the downloads
 * from a build server don't hit the origin of the distributions.
 */
private fun distributionUrlOf(version: String) =
    "https://cache-redirector.jetbrains.com/services.gradle.org/distributions/gradle-$version-bin.zip"
