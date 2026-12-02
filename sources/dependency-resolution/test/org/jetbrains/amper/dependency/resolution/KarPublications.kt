/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.dependency.resolution

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.amper.test.dr.toMavenNode
import java.nio.file.Path
import kotlin.io.path.copyTo
import kotlin.io.path.createParentDirectories
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.relativeTo
import kotlin.io.path.walk

/**
 * The publications of the KAR test projects, resolved into a local repository in the Maven layout
 * once per test class, so every test copies from it whatever it needs: a test that corrupts a
 * publication gets its own copy, and the tests running in parallel corrupt only their own.
 *
 * The publications are published once into the Amper Maven repository by the Gradle test projects in
 * `testData/kar-gradle`, see the README there for how they are published again and what to update
 * when they are.
 */
internal object KarPublications {

    /**
     * The local repository holding the publications in the Maven layout, resolved from
     * [PUBLICATIONS_REPOSITORY] on the first call. [classTempDir] is the directory shared by the
     * tests of one class.
     */
    suspend fun repository(classTempDir: Path): Path {
        val repository = classTempDir / REPOSITORY
        if (!repository.exists()) {
            mutex.withLock {
                if (!repository.exists()) {
                    resolvePublications(classTempDir)
                }
            }
        }
        return repository
    }

    /**
     * Resolves every publication for every platform it publishes, so all of its files are
     * downloaded, and copies them into the repository of the class.
     */
    private suspend fun resolvePublications(classTempDir: Path) {
        val downloadDir = classTempDir / DOWNLOAD
        val resolver = Resolver()
        for (publication in PUBLICATIONS) {
            for (platform in publication.platforms) {
                resolver.resolvePublication(publication.coordinates, platform, downloadDir)
            }
        }
        copyPublishedFiles(downloadDir / DOWNLOADED_REPOSITORY, classTempDir / REPOSITORY)
    }

    /**
     * Resolves [coordinates] for [platform] into [downloadDir], downloading the files of the
     * publication and its sources.
     */
    private suspend fun Resolver.resolvePublication(
        coordinates: String,
        platform: ResolutionPlatform,
        downloadDir: Path,
    ) {
        val context = Context {
            scope = ResolutionScope.COMPILE
            platforms = setOf(platform)
            repositories = [MavenRepository(PUBLICATIONS_REPOSITORY)]
            cache = {
                amperCache = downloadDir / "cache"
                localRepository = MavenLocalRepository(downloadDir / DOWNLOADED_REPOSITORY)
                readOnlyExternalRepositories = []
            }
        }
        val root = RootDependencyNodeWithContext(
            children = [coordinates.toMavenNode(context)],
            templateContext = context,
        )
        buildGraph(root, ResolutionLevel.NETWORK, transitive = false)
        downloadDependencies(root, downloadSources = true)
    }

    /**
     * Copies the downloaded files into [repository], skipping everything the download stage writes
     * beyond the published files: the decompression cache next to a compressed Kotlin Archive (see
     * [isDecompressionCache]) and the directories of the files extracted from it. A test copying a
     * publication from [repository] gets the files exactly as they are published.
     */
    private fun copyPublishedFiles(downloadedRepository: Path, repository: Path) {
        downloadedRepository.walk()
            .filter { it.isRegularFile() }
            .filterNot { it.isDecompressionCache() }
            .forEach { file ->
                val target = repository.resolve(file.relativeTo(downloadedRepository))
                target.createParentDirectories()
                file.copyTo(target)
            }
    }

    /**
     * Whether the file is part of the decompression cache the download stage writes next to the
     * compressed archive: the decompressed `.kar` itself, or its `.info` bookkeeping, or its `.lock`.
     */
    private fun Path.isDecompressionCache(): Boolean =
        name.endsWith(".kar") || name.endsWith(".kar.info") || name.endsWith(".kar.lock")

    /** One of the published test publications and the platforms it publishes. */
    private class Publication(val coordinates: String, val platforms: Set<ResolutionPlatform>)

    /**
     * The published test publications, resolved for the platforms they publish, so every file a test
     * can read from the repository of the class is downloaded by one of the resolutions.
     */
    private val PUBLICATIONS = [
        Publication("org.jetbrains.amper.test:kar-sample:1.1.0", setOf(ResolutionPlatform.JS)),
        Publication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(
                ResolutionPlatform.JVM,
                ResolutionPlatform.JS,
                ResolutionPlatform.WASM_JS,
                ResolutionPlatform.LINUX_X64,
                ResolutionPlatform.MINGW_X64,
                ResolutionPlatform.IOS_ARM64,
            ),
        ),
        Publication("org.jetbrains.amper.test:kar-sample:1.3.0", setOf(ResolutionPlatform.JS)),
        Publication("org.jetbrains.amper.test:kar-sample-js:1.1.0", setOf(ResolutionPlatform.JS)),
        Publication("org.jetbrains.amper.test:kar-sample-js:1.3.0", setOf(ResolutionPlatform.JS)),
        Publication("org.jetbrains.amper.test:kar-sample-jvm:1.2.0", setOf(ResolutionPlatform.JVM)),
        Publication(
            "org.jetbrains.amper.test:kar-incomplete-sample:1.1.0",
            setOf(ResolutionPlatform.IOS_ARM64, ResolutionPlatform.LINUX_X64),
        ),
    ]

    private val mutex = Mutex()

    /** The name of the repository in the directory of the test class. */
    private const val REPOSITORY = "kar publications"

    /** The name of the directory the publications are downloaded into before they are copied. */
    private const val DOWNLOAD = "kar publications download"

    /** The name of the downloaded repository inside [DOWNLOAD]. */
    private const val DOWNLOADED_REPOSITORY = "repository"

    /** The Maven repository the publications are published into by the Gradle test projects. */
    private const val PUBLICATIONS_REPOSITORY = "https://packages.jetbrains.team/maven/p/amper/amper"
}
