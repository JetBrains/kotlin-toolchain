/*
 * Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.dependency.resolution

import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.HashesMismatch
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.SuccessfulDownload
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.UnableToReachURL
import org.jetbrains.amper.dependency.resolution.diagnostics.Message
import org.jetbrains.amper.dependency.resolution.diagnostics.Severity
import org.jetbrains.amper.dependency.resolution.diagnostics.SimpleMessage
import org.jetbrains.amper.dependency.resolution.diagnostics.UnableToDownloadFile
import org.jetbrains.amper.dependency.resolution.diagnostics.UnableToResolveDependency
import org.jetbrains.amper.dependency.resolution.diagnostics.WithChildMessages
import org.jetbrains.amper.test.dr.toMavenCoordinates
import org.junit.jupiter.api.TestInfo
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * todo (AB) : What if downloaded checksum file is corrupted?
 *  would that lead to stable hash verification issue that is not resolvable automatically?
 */
class DownloadTest: BaseDRTest() {

    override val testDataPath: Path = super.testDataPath / "download" / "goldenFiles"

    @TempDir
    lateinit var tmpDir: Path

    private fun uniqueCacheRoot() = (tmpDir / UUID.randomUUID().toString().substring(0, 8)).createDirectories()

    /**
     * This test checks that an artifact is successfully re-downloaded after the first attempt failed due
     * to hashes mismatch.
     */
    @Test
    fun `redownloading on hash mismatch succeed after it failed one`(testInfo: TestInfo) = runSlowDrTest {
        // Call resolve dependencies, configuring [TestHttpClient] to return incorrect content instead of actual
        // artifact for the first time only. All later requests download the correct artifact.
        // This way, the first attempt to download fails with the 'hash mismatch' error.
        // The second attempt is successful, and the entire artifact downloading succeeds.
        val resolvedGraph = resolveDependencyHashMismatchAttempts(1)
        resolvedGraph.verifyMessages()

        // Check that there is a suppressed diagnostic about the first (failed) download attempt
        val suppressedHashesMismatchDiagnostics = resolvedGraph.children.single().messages
            .filterIsInstance<SimpleMessage>()
            .single { it.id == SuccessfulDownload.id && it.childMessages.isNotEmpty() }
            .childMessages
            .filter { it.severity == Severity.ERROR && it.id == HashesMismatch.id }
        assertEquals(1, suppressedHashesMismatchDiagnostics.size,
            "The first attempt to download the artifact should have failed due to hashes mismatch")

        assertFiles(testInfo, resolvedGraph)
    }

    /**
     * This test checks that ann entire artifact downloading fails after 3 consecutive attempts to download it failed due
     * to hashes mismatch.
     */
    @Test
    fun `redownloading on hash mismatch fails after 3 failed attempts`(testInfo: TestInfo) = runSlowDrTest {
        // Call resolve dependencies, configuring [TestHttpClient] to return incorrect content instead of actual
        // artifact 3 times in a row.
        // This way, each of those 3 times hash verification fails.
        // But the artifact is tried to be redownloaded no more than 3 times
        // in case checksum doesn't match (the number of attempts is hardcoded in [download]).
        // Hence, the entire downloading of the artifact fails with the 'hash mismatch' error.
        val unresolvedGraph = resolveDependencyHashMismatchAttempts(3)
        assertTheOnlyNonInfoMessage<UnableToResolveDependency>(unresolvedGraph, Severity.ERROR)

        val failedDownloadDiagnostics = unresolvedGraph.children.single().messages
            .filterIsInstance<UnableToResolveDependency>().single().childMessages
            .filterIsInstance<UnableToDownloadFile>().single().childMessages
            .filterIsInstance<SimpleMessage>().filter { it.id == HashesMismatch.id }
        assertEquals(3, failedDownloadDiagnostics.size,
            "3 attempts to download the artifact should have failed due to hashes mismatch")

        assertFiles(testInfo, unresolvedGraph)
    }

    /**
     * Some proxies answer 404 to a HEAD request for a file they haven't cached yet, while a GET request makes them
     * fetch and serve it. Such a repository must not be taken for one that doesn't have the artifact.
     */
    @Test
    fun `artifact is resolved from a repository that answers 404 to HEAD requests`() = runDrTest {
        val pom = """
            <project>
              <modelVersion>4.0.0</modelVersion>
              <groupId>org.example</groupId>
              <artifactId>lib</artifactId>
              <version>1.0</version>
              <packaging>pom</packaging>
            </project>
        """.trimIndent().toByteArray()
        val files = mapOf(
            "/org/example/lib/1.0/lib-1.0.pom" to pom,
            "/org/example/lib/1.0/lib-1.0.pom.sha1" to pom.sha1().toByteArray(),
        )
        val graph = withRepository({ exchange ->
            val content = files[exchange.requestURI.path]
            when {
                exchange.requestMethod == "HEAD" || content == null -> exchange.sendResponseHeaders(404, -1)
                else -> {
                    // A proxy fetching the file from upstream answers slower than it answers a HEAD request
                    Thread.sleep(300)
                    exchange.sendResponseHeaders(200, content.size.toLong())
                    exchange.responseBody.write(content)
                }
            }
        }) { repository ->
            resolve("org.example:lib:1.0", repository)
        }
        val errors = graph.distinctBfsSequence()
            .flatMap { node -> node.messages.filter { it.severity >= Severity.ERROR } }
            .map { it.message }
            .toList()
        assertEquals([], errors)
    }

    @Test
    fun `missing maven-metadata of a snapshot is requested from a repository only once`() = runDrTest {
        val metadataRequests = AtomicInteger()
        withRepository({ exchange ->
            if (exchange.requestURI.path.endsWith("/maven-metadata.xml")) {
                metadataRequests.incrementAndGet()
            }
            exchange.sendResponseHeaders(404, -1)
        }) { repository ->
            resolve("org.example:lib:1.0-SNAPSHOT", repository)
        }
        assertEquals(1, metadataRequests.get())
    }

    /**
     * A repository (e.g., Maven Central) answers 429 when it throttles a client. The user must be told about the rate limit,
     * and the requests must not be repeated right away, because that only prolongs the throttling.
     */
    @Test
    fun `rate limit of a repository is reported and declined requests are not retried`() = runDrTest {
        val requestCounts = ConcurrentHashMap<String, AtomicInteger>()
        val graph = withRepository({ exchange ->
            val request = "${exchange.requestMethod} ${exchange.requestURI.path}"
            requestCounts.computeIfAbsent(request) { AtomicInteger() }.incrementAndGet()
            exchange.sendResponseHeaders(429, -1)
        }) { repository ->
            resolve("org.example:lib:1.0", repository)
        }

        val error = assertTheOnlyNonInfoMessage<UnableToResolveDependency>(graph, Severity.ERROR)
        val unreachableUrlMessages = error.withNestedMessages()
            .filterIsInstance<SimpleMessage>()
            .filter { it.id == UnableToReachURL.id }
            .toList()
        assertTrue(unreachableUrlMessages.isNotEmpty(), "Declined requests should be reported")
        assertEquals(
            ["Request was declined due to rate limit reached, response code is 429"],
            unreachableUrlMessages.map { it.extra }.distinct(),
        )

        assertTrue(requestCounts.isNotEmpty(), "The local server should have received requests")
        val repeatedRequests = requestCounts.mapValues { it.value.get() }.filterValues { it > 1 }
        assertEquals(emptyMap(), repeatedRequests, "Requests declined with 429 should not be retried")
    }

    private fun Message.withNestedMessages(): Sequence<Message> = sequence {
        yield(this@withNestedMessages)
        if (this@withNestedMessages is WithChildMessages) {
            childMessages.forEach { yieldAll(it.withNestedMessages()) }
        }
    }
    
    /**
     * A LOCAL resolution of a fresh graph picks up the artifacts of a previous full resolution from the
     * local storage: the file paths are resolved to the downloaded artifacts, and no repository is contacted.
     */
    @Test
    fun `local resolution picks up artifacts downloaded before`() = runDrTest {
        val pom = """
            <project>
              <modelVersion>4.0.0</modelVersion>
              <groupId>org.example</groupId>
              <artifactId>lib</artifactId>
              <version>1.0</version>
            </project>
        """.trimIndent().toByteArray()
        val jar = "stub jar".toByteArray()
        val files = mapOf(
            "/org/example/lib/1.0/lib-1.0.pom" to pom,
            "/org/example/lib/1.0/lib-1.0.pom.sha1" to pom.sha1().toByteArray(),
            "/org/example/lib/1.0/lib-1.0.jar" to jar,
            "/org/example/lib/1.0/lib-1.0.jar.sha1" to jar.sha1().toByteArray(),
        )
        val requests = AtomicInteger()
        withRepository({ exchange ->
            requests.incrementAndGet()
            val content = files[exchange.requestURI.path]
            when {
                exchange.requestMethod == "HEAD" || content == null -> exchange.sendResponseHeaders(404, -1)
                else -> {
                    exchange.sendResponseHeaders(200, content.size.toLong())
                    exchange.responseBody.write(content)
                }
            }
        }) { repository ->
            val cacheRoot = uniqueCacheRoot()

            val networkGraph = resolve("org.example:lib:1.0", repository, cacheRoot)
            val networkJar = (networkGraph.children.single() as MavenDependencyNode).dependency.files().single()
            assertNotNull(networkJar.resolvedPath)
            requests.set(0)

            val localGraph = resolve("org.example:lib:1.0", repository, cacheRoot, ResolutionLevel.LOCAL)
            assertEquals(0, requests.get(), "A LOCAL resolution must not contact the repositories")
            val localJar = (localGraph.children.single() as MavenDependencyNode).dependency.files().single()
            assertEquals(
                networkJar.resolvedPath,
                localJar.resolvedPath,
                "The LOCAL resolution must resolve the file to the location of the downloaded artifact",
            )
            assertTrue(localJar.resolvedPath?.exists() == true,
                "The LOCAL resolution must resolve the file to an existing local file")
        }
    }

    /**
     * A LOCAL resolution verifies the checksums of the artifacts found in the local storage:
     * an artifact corrupted after its download is reported without contacting the repositories.
     */
    @Test
    fun `local resolution reports a corrupted cached artifact`() = runDrTest {
        val pom = """
            <project>
              <modelVersion>4.0.0</modelVersion>
              <groupId>org.example</groupId>
              <artifactId>lib</artifactId>
              <version>1.0</version>
            </project>
        """.trimIndent().toByteArray()
        val jar = "stub jar".toByteArray()
        val files = mapOf(
            "/org/example/lib/1.0/lib-1.0.pom" to pom,
            "/org/example/lib/1.0/lib-1.0.pom.sha1" to pom.sha1().toByteArray(),
            "/org/example/lib/1.0/lib-1.0.jar" to jar,
            "/org/example/lib/1.0/lib-1.0.jar.sha1" to jar.sha1().toByteArray(),
        )
        val requests = AtomicInteger()
        withRepository({ exchange ->
            requests.incrementAndGet()
            val content = files[exchange.requestURI.path]
            when {
                exchange.requestMethod == "HEAD" || content == null -> exchange.sendResponseHeaders(404, -1)
                else -> {
                    exchange.sendResponseHeaders(200, content.size.toLong())
                    exchange.responseBody.write(content)
                }
            }
        }) { repository ->
            val cacheRoot = uniqueCacheRoot()

            val networkGraph = resolve("org.example:lib:1.0", repository, cacheRoot)
            val networkJar = (networkGraph.children.single() as MavenDependencyNode).dependency.files().single()
            val jarPath = assertNotNull(networkJar.resolvedPath)
            jarPath.writeText("corrupted jar content")
            requests.set(0)

            val localGraph = resolve("org.example:lib:1.0", repository, cacheRoot, ResolutionLevel.LOCAL)
            assertEquals(0, requests.get(), "A LOCAL resolution must not contact the repositories")
            val hashMismatches = localGraph.distinctBfsSequence()
                .flatMap { it.messages }
                .filter { it.id == HashesMismatch.id }
                .toList()
            assertTrue(hashMismatches.isNotEmpty(),
                "A LOCAL resolution must report the checksum mismatch of the corrupted artifact")
        }
    }

    /**
     * An artifact that is missing locally is expected in a LOCAL resolution: it is left unresolved with
     * the path where it would be stored, no repository is contacted, and no error is reported.
     */
    @Test
    fun `local resolution leaves a missing artifact unresolved`() = runDrTest {
        val requests = AtomicInteger()
        withRepository({ exchange ->
            requests.incrementAndGet()
            exchange.sendResponseHeaders(404, -1)
        }) { repository ->
            val root = resolve("org.example:absent:1.0", repository, uniqueCacheRoot(), ResolutionLevel.LOCAL)

            assertEquals(0, requests.get(), "A LOCAL resolution must not contact the repositories")

            val errors = root.distinctBfsSequence()
                .flatMap { it.messages }
                .filter { it.severity >= Severity.ERROR }
                .map { it.message }
                .toList()
            assertEquals([], errors, "An artifact missing locally is expected in a LOCAL resolution, not an error")

            val pom = ((root.children.single() as MavenDependencyNode).dependency as MavenDependencyImpl).pom
            val guessedPath = pom.resolvedPath
            assertNotNull(guessedPath, "The LOCAL resolution must resolve the path where the missing file would be stored")
            assertFalse(guessedPath.exists())
        }
    }

    private suspend fun resolve(
        coordinates: String,
        repository: MavenRepository,
        cacheRoot: Path = uniqueCacheRoot(),
        resolutionLevel: ResolutionLevel = ResolutionLevel.NETWORK,
    ): DependencyNode {
        val context = Context {
            this.repositories = listOf(repository)
            this.cache = getDefaultFileCacheBuilder(cacheRoot).let {
                {
                    it()
                    readOnlyExternalRepositories = emptyList()
                }
            }
        }
        val root = RootDependencyNodeWithContext(
            templateContext = context,
            children = listOf(context.toMavenDependencyNode(coordinates.toMavenCoordinates(), false)),
        )
        return Resolver().resolveDependencies(root, resolutionLevel).root
    }

    private suspend fun resolveDependencyHashMismatchAttempts(hashMismatchResponsesCount: Int): DependencyNode {
        val localStorage = uniqueCacheRoot()

        val coordinates = "org.jetbrains:annotations:13.0".toMavenCoordinates()
        val repository = REDIRECTOR_MAVEN_CENTRAL

        val context = Context {
            this.repositories = listOf(repository)
            this.cache = getDefaultFileCacheBuilder(localStorage).let {
                {
                    it()
                    readOnlyExternalRepositories = emptyList()
                }
            }
        }

        context.resolutionCache[httpClientKey] = TestHttpClient.create(
            overriddenUrl = mapOf(
                // substitute request of pom downloading with request of pom.sha1 downloading,
                // to cause hash mismatch error
                coordinates.toUrl(repository, "pom") to TestHttpClient.OverriddenUrl(
                    coordinates.toUrl(repository, "pom.sha1"),
                    hashMismatchResponsesCount
                ),
            )
        )

        val root = RootDependencyNodeWithContext(
            templateContext = context,
            children = listOf(
                context.toMavenDependencyNode(
                    "org.jetbrains:annotations:13.0".toMavenCoordinates(),
                    false
                )
            )
        )
        val resolvedGraph = Resolver().resolveDependencies(root).root
        return resolvedGraph
    }
}