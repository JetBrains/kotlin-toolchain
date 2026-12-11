/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.dependency.resolution

import com.sun.net.httpserver.HttpExchange
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import io.opentelemetry.sdk.trace.export.SpanExporter
import org.jetbrains.amper.dependency.resolution.diagnostics.Severity
import org.jetbrains.amper.dependency.resolution.diagnostics.UnableToResolveDependency
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.test.Dirs
import org.jetbrains.amper.test.dr.toMavenCoordinates
import org.junit.jupiter.api.TestInfo
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import uk.org.webcompere.systemstubs.jupiter.SystemStubsExtension
import uk.org.webcompere.systemstubs.properties.SystemProperties
import java.net.http.HttpClient
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.util.*
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

class BuildGraphIncrementalCacheTest : BaseDRTest() {
    override val testDataPath: Path = super.testDataPath / "buildGraphIncrementalCache"

    @TempDir
    lateinit var tmpDir: Path

    fun uniqueNestedTempDir(): Path = tmpDir.resolve(UUID.randomUUID().toString().substring(0, 10))

    /**
     * This test checks that quasi-SNAPSHOT dependency (published without maven-metadata.xml) could be
     * - correctly resolved;
     * - stored to the incremental cache;
     * - restored from there.
     */
    @Test
    fun `com_jetbrains_intellij_platform core-impl SNAPSHOT`(testInfo: TestInfo) = runSlowDrTest {
        val coordinates = "com.jetbrains.intellij.platform:core-impl:263.6259.32-EAP-SNAPSHOT".toMavenCoordinates()

        // Incremental cache root is calculated once and reused between all resolution runs.
        val incrementalCachePath = uniqueNestedTempDir()

        withRepository(serveRepositoryCopy(INTELLIJ_SNAPSHOTS_LOCAL_COPY)) { intellijSnapshots ->
            val repositories = [REDIRECTOR_MAVEN_CENTRAL, REDIRECTOR_INTELLIJ_DEPS, intellijSnapshots]

            // 1. The first resolution takes place and populates the cache
            resolveAndCheck(
                coordinates, testInfo, incrementalCachePath,
                repositories = repositories,
                expectFromCache = false,
            )

            // 2. Re-resolve the graph, from the incremental cache this time
            resolveAndCheck(
                coordinates, testInfo, incrementalCachePath,
                repositories = repositories,
                expectFromCache = true,
            )
        }
    }

    /**
     * This test checks that if a recoverable network error occurred while resolving the graph,
     * next time that graph won't be reused (won't be taken from cache),
     * instead it will be recalculated.
     */
    @Test
    fun `check that recoverable network error prevents reusing of resolved graph`(testInfo: TestInfo) = runSlowDrTest(timeout = 10.minutes) {

        val coordinates = "org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.10.2".toMavenCoordinates()
        val repository = REDIRECTOR_MAVEN_CENTRAL

        // Incremental cache root is calculated once and reused between all resolution runs.
        val tmpDir = uniqueNestedTempDir()
        val incrementalCachePath = tmpDir.resolve(".inc")
        val localStorage = tmpDir.resolve(".amper")

        // 1. The first resolution takes place. It fails on downloading artifact, producing ERROR diagnostic
        val resolvedGraph = resolveAndCheck(
            coordinates, testInfo, incrementalCachePath, localStorage = localStorage,
            httpClient = TestHttpClient.create(
                // This causes the dependency to be in a completely unresolved state after resolution finished,
                // neither own artifacts nor transitive dependencies are resolved.
                urlThatShouldNotBeDownloaded = listOf(
                    coordinates.toUrl(repository, "pom"),
                    coordinates.toUrl(repository, "module"),
                ),
                failOnErrorUrl = false
            ),
            repositories = listOf(repository),
            assertCorrectResolution = false,
            expectFromCache = false,
        )

        assertTheOnlyNonInfoMessage<UnableToResolveDependency>(resolvedGraph, Severity.ERROR)

        // 2. Re-resolve the graph. Graph is not taken from the cache, the problematic node is re-downloaded.
        resolveAndCheck(
            coordinates, testInfo, incrementalCachePath, localStorage = localStorage,
            repositories = listOf(repository),
            expectFromCache = false,
        )
    }

    /**
     * This test checks that
     * if some system property was used in Maven profile activation condition evaluation
     * (and thus should affect cache entry invalidation)
     * and that property has another value on the next attempt to get the graph from the cache,
     * then that graph won't be reused (won't be taken from cache), instead it will be recalculated.
     */
    @Test
    @ExtendWith( SystemStubsExtension::class)
    fun `check that graph is recalculated if system property used for its calculation was changed`(testInfo: TestInfo, systemProperties: SystemProperties) =
        runSlowDrTest(timeout = 10.minutes) {
            val coordinates = "io.netty:netty-common:4.1.124.Final".toMavenCoordinates()
            val repository = REDIRECTOR_MAVEN_CENTRAL

            // Incremental cache root is calculated once and reused between all resolution runs.
            val tmpDir = uniqueNestedTempDir()
            val incrementalCachePath = tmpDir.resolve(".inc")

            systemProperties.remove("forcenpn")

            // 1. The first resolution takes place. It populates the cache
            resolveAndCheck(
                coordinates, testInfo, incrementalCachePath,
                repositories = listOf(repository),
                expectFromCache = false,
            )
            // 2. Graph is taken from the cache.
            resolveAndCheck(
                coordinates, testInfo, incrementalCachePath,
                repositories = listOf(repository),
                expectFromCache = true,
            )

            systemProperties.set("forcenpn", "XXX")

            // 3. Re-resolve the graph due to changed system property
            resolveAndCheck(
                coordinates, testInfo, incrementalCachePath,
                repositories = listOf(repository),
                expectFromCache = false,
            )
            // 4. Graph is taken from the cache since the property has not changed
            resolveAndCheck(
                coordinates, testInfo, incrementalCachePath,
                repositories = listOf(repository),
                expectFromCache = true,
            )
        }

    /**
     * A resolution that failed on a missing artifact is recalculated once the artifact
     * appears in the local storage, for example downloaded there by another resolution.
     */
    @Test
    fun `failed resolution is recalculated when the artifact appears in the local storage`(testInfo: TestInfo) = runDrTest {
        val coordinates = "org.example:lib:1.0".toMavenCoordinates()
        val tmpDir = uniqueNestedTempDir()
        val incrementalCachePath = tmpDir.resolve(".inc")
        val localStorage = tmpDir.resolve(".amper")

        withRepository(::serveFixture) { repository ->
            withRepository({ exchange -> exchange.sendResponseHeaders(404, -1) }) { emptyRepository ->
                // The first resolution fails: the repository doesn't have the artifact.
                val failedGraph = resolveAndCheck(
                    coordinates, testInfo, incrementalCachePath, localStorage = localStorage,
                    repositories = listOf(emptyRepository),
                    assertCorrectResolution = false,
                    expectFromCache = false,
                )
                assertTheOnlyNonInfoMessage<UnableToResolveDependency>(failedGraph, Severity.ERROR)

                // Another resolution downloads the artifact into the shared local storage.
                resolveAndCheck(
                    coordinates, testInfo, incrementalCachePath, localStorage = localStorage,
                    repositories = listOf(repository),
                    assertCorrectResolution = false,
                )

                // The failed resolution is recalculated and finds the artifact in the local storage.
                val resolvedGraph = resolveAndCheck(
                    coordinates, testInfo, incrementalCachePath, localStorage = localStorage,
                    repositories = listOf(emptyRepository),
                    assertCorrectResolution = false,
                    expectFromCache = false,
                )
                resolvedGraph.verifyMessages()
                val jar = (resolvedGraph.children.single() as MavenDependencyNode).dependency.files().single()
                assertTrue(jar.resolvedPath?.exists() == true, "The artifact must be resolved from the local storage")
            }
        }
    }

    /**
     * A LOCAL resolution that found no artifacts in the local storage is recalculated once
     * they appear there, for example downloaded by a full resolution.
     */
    @Test
    fun `failed LOCAL resolution is recalculated when the artifact appears in the local storage`(testInfo: TestInfo) = runDrTest {
        val coordinates = "org.example:lib:1.0".toMavenCoordinates()
        val tmpDir = uniqueNestedTempDir()
        val incrementalCachePath = tmpDir.resolve(".inc")
        val localStorage = tmpDir.resolve(".amper")

        withRepository(::serveFixture) { repository ->
            // The first LOCAL resolution fails: the local storage is empty.
            val failedGraph = resolveAndCheck(
                coordinates, testInfo, incrementalCachePath, localStorage = localStorage,
                repositories = listOf(repository),
                resolutionLevel = ResolutionLevel.LOCAL,
                assertCorrectResolution = false,
                expectFromCache = false,
            )
            // A missing artifact is expected at the LOCAL level, so the failure is reported with a warning.
            assertTheOnlyNonInfoMessage<UnableToResolveDependency>(failedGraph, Severity.WARNING)

            // A full resolution downloads the artifacts into the shared local storage.
            resolveAndCheck(
                coordinates, testInfo, incrementalCachePath, localStorage = localStorage,
                repositories = listOf(repository),
                assertCorrectResolution = false,
            )

            // The next LOCAL resolution is recalculated and picks up the downloaded artifacts.
            val resolvedGraph = resolveAndCheck(
                coordinates, testInfo, incrementalCachePath, localStorage = localStorage,
                repositories = listOf(repository),
                resolutionLevel = ResolutionLevel.LOCAL,
                assertCorrectResolution = false,
                expectFromCache = false,
            )
            resolvedGraph.verifyMessages()
            val jar = (resolvedGraph.children.single() as MavenDependencyNode).dependency.files().single()
            assertTrue(jar.resolvedPath?.exists() == true, "The LOCAL resolution must resolve the artifact from the local storage")
        }
    }

    /**
     * A resolution that downloaded all the files must be reused from the cache as is:
     * the locations of the downloaded files are not tracked as dynamic inputs,
     * they are already covered by the cache entry outputs.
     */
    @Test
    fun `fully downloaded resolution is reused from the cache`(testInfo: TestInfo) = runDrTest {
        val coordinates = "org.example:lib:1.0".toMavenCoordinates()
        val tmpDir = uniqueNestedTempDir()
        val incrementalCachePath = tmpDir.resolve(".inc")
        val localStorage = tmpDir.resolve(".amper")

        withRepository(::serveFixture) { repository ->
            // The first resolution downloads the artifacts and populates the cache.
            resolveAndCheck(
                coordinates, testInfo, incrementalCachePath, localStorage = localStorage,
                repositories = listOf(repository),
                assertCorrectResolution = false,
                expectFromCache = false,
            )
            // The next resolution is fully reused from the cache.
            resolveAndCheck(
                coordinates, testInfo, incrementalCachePath, localStorage = localStorage,
                repositories = listOf(repository),
                assertCorrectResolution = false,
                expectFromCache = true,
            )
        }
    }

    /**
     * An artifact installed into mavenLocal after a successful resolution must invalidate the cached
     * resolution: the installed artifact is newer than the downloaded one, so the next resolution
     * resolves the files from mavenLocal.
     */
    @Test
    @OptIn(ExperimentalPathApi::class)
    fun `resolution is recalculated when a newer artifact is installed into mavenLocal`(testInfo: TestInfo) = runDrTest {
        val coordinates = "org.example:lib:1.0".toMavenCoordinates()
        val tmpDir = uniqueNestedTempDir()
        val incrementalCachePath = tmpDir.resolve(".inc")
        val localStorage = tmpDir.resolve(".amper")
        val mavenLocalStorage = tmpDir.resolve(".m2.test")

        withRepository(::serveFixture) { repository ->
            // The first resolution downloads the artifact from the repository into the local storage.
            resolveAndCheck(
                coordinates, testInfo, incrementalCachePath, localStorage = localStorage,
                mavenLocalStorage = mavenLocalStorage,
                repositories = listOf(MAVEN_LOCAL, repository),
                assertCorrectResolution = false,
                expectFromCache = false,
            )

            // A newer artifact is installed into mavenLocal.
            val newerFileTime = FileTime.from(Instant.now().plusSeconds(3600))
            val artifactDir = mavenLocalStorage.resolve("org/example/lib/1.0").createDirectories()
            listOf("lib-1.0.pom", "lib-1.0.jar").forEach { fileName ->
                val file = artifactDir.resolve(fileName)
                file.writeBytes(libFixture().getValue("/org/example/lib/1.0/$fileName"))
                file.setLastModifiedTime(newerFileTime)
            }

            // The resolution is recalculated and resolves the artifact from mavenLocal.
            val resolvedGraph = resolveAndCheck(
                coordinates, testInfo, incrementalCachePath, localStorage = localStorage,
                mavenLocalStorage = mavenLocalStorage,
                repositories = listOf(MAVEN_LOCAL, repository),
                assertCorrectResolution = false,
                expectFromCache = false,
            )
            val jar = (resolvedGraph.children.single() as MavenDependencyNode).dependency.files().single()
            assertTrue(jar.resolvedPath?.startsWith(mavenLocalStorage) == true,
                "The artifact must be resolved from mavenLocal, but was resolved to ${jar.resolvedPath}")
        }
    }

    @Test
    fun `successful resolution is recalculated after mavenLocal directory changes`(testInfo: TestInfo) = runDrTest {
        val coordinates = "org.example:lib:1.0".toMavenCoordinates()
        val tmpDir = uniqueNestedTempDir()
        val incrementalCachePath = tmpDir.resolve(".inc")
        val localStorage = tmpDir.resolve(".amper")
        val mavenLocalWithArtifact = tmpDir.resolve(".m2.full").also { installLib(it) }
        val emptyMavenLocal = tmpDir.resolve(".m2.empty").createDirectories()

        withRepository({ exchange -> exchange.sendResponseHeaders(404, -1) }) { emptyRepository ->
            val resolvedGraph = resolveAndCheck(
                coordinates, testInfo, incrementalCachePath, localStorage = localStorage,
                mavenLocalStorage = mavenLocalWithArtifact,
                repositories = [MAVEN_LOCAL, emptyRepository],
                assertCorrectResolution = false,
                expectFromCache = false,
            )
            assertResolvedFrom(mavenLocalWithArtifact, resolvedGraph)

            // The new mavenLocal directory doesn't have the artifact, so the recalculated resolution fails.
            val failedGraph = resolveAndCheck(
                coordinates, testInfo, incrementalCachePath, localStorage = localStorage,
                mavenLocalStorage = emptyMavenLocal,
                repositories = [MAVEN_LOCAL, emptyRepository],
                assertCorrectResolution = false,
                expectFromCache = false,
            )
            assertTheOnlyNonInfoMessage<UnableToResolveDependency>(failedGraph, Severity.ERROR)
        }
    }

    @Test
    fun `failed resolution is recalculated after mavenLocal directory changes`(testInfo: TestInfo) = runDrTest {
        checkFailedResolutionAfterMavenLocalDirectoryChange(testInfo, rootWithoutRepositories = false)
    }

    /**
     * The root is a holder: the root context declares no repositories, and only the context of the dependency
     * declares mavenLocal.
     */
    @Test
    fun `failed resolution under holder root is recalculated after mavenLocal directory changes`(testInfo: TestInfo) = runDrTest {
        checkFailedResolutionAfterMavenLocalDirectoryChange(testInfo, rootWithoutRepositories = true)
    }

    private suspend fun checkFailedResolutionAfterMavenLocalDirectoryChange(testInfo: TestInfo, rootWithoutRepositories: Boolean) {
        val coordinates = "org.example:lib:1.0".toMavenCoordinates()
        val tmpDir = uniqueNestedTempDir()
        val incrementalCachePath = tmpDir.resolve(".inc")
        val localStorage = tmpDir.resolve(".amper")
        val emptyMavenLocal = tmpDir.resolve(".m2.empty").createDirectories()
        val mavenLocalWithArtifact = tmpDir.resolve(".m2.full").also { installLib(it) }

        withRepository({ exchange -> exchange.sendResponseHeaders(404, -1) }) { emptyRepository ->
            val failedGraph = resolveAndCheck(
                coordinates, testInfo, incrementalCachePath, localStorage = localStorage,
                mavenLocalStorage = emptyMavenLocal,
                repositories = [MAVEN_LOCAL, emptyRepository],
                rootWithoutRepositories = rootWithoutRepositories,
                assertCorrectResolution = false,
                expectFromCache = false,
            )
            assertTheOnlyNonInfoMessage<UnableToResolveDependency>(failedGraph, Severity.ERROR)

            val resolvedGraph = resolveAndCheck(
                coordinates, testInfo, incrementalCachePath, localStorage = localStorage,
                mavenLocalStorage = mavenLocalWithArtifact,
                repositories = [MAVEN_LOCAL, emptyRepository],
                rootWithoutRepositories = rootWithoutRepositories,
                assertCorrectResolution = false,
                expectFromCache = false,
            )
            assertResolvedFrom(mavenLocalWithArtifact, resolvedGraph)
        }
    }

    private fun assertResolvedFrom(mavenLocal: Path, graph: DependencyNode) {
        val jar = (graph.children.single() as MavenDependencyNode).dependency.files().single()
        assertTrue(
            jar.resolvedPath?.startsWith(mavenLocal) == true,
            "The artifact must be resolved from $mavenLocal, but was resolved to ${jar.resolvedPath}"
        )
    }

    /**
     * Resolve a library with the given [coordinates].
     * The first run populates the incremental cache, all later runs should reuse it
     * (but only in case if no potentially recoverable error were reported during the resolution though).
     */
    suspend fun resolveAndCheck(
        coordinates: MavenCoordinates,
        testInfo: TestInfo,
        incrementalCacheDir: Path,
        localStorage: Path = Dirs.userCacheRoot,
        expectFromCache: Boolean? = null,
        assertCorrectResolution: Boolean = true,
        repositories: List<Repository> = listOf(REDIRECTOR_MAVEN_CENTRAL),
        httpClient: HttpClient? = null,
        resolutionLevel: ResolutionLevel = ResolutionLevel.NETWORK,
        mavenLocalStorage: Path? = null,
        rootWithoutRepositories: Boolean = false,
    ): DependencyNode {
        val resolver = Resolver()

        val testExporter = InMemorySpanExporter.create()
        val testTelemetry = createTestTelemetry(testExporter)
        val context = Context {
            this.repositories = repositories
            this.cache = getDefaultFileCacheBuilder(localStorage).let {
                {
                    it()
                    readOnlyExternalRepositories = emptyList()
                    mavenLocalStorage?.let { mavenLocalRepository = MavenLocalRepository(it) }
                }
            }
            this.incrementalCache = IncrementalCache(
                stateRoot = incrementalCacheDir,
                codeVersion = "1",
                openTelemetry = testTelemetry,
            )
            this.openTelemetry = testTelemetry
        }

        if (httpClient != null) context.resolutionCache[httpClientKey] = httpClient

        val root = RootDependencyNodeWithContext(
            templateContext = if (rootWithoutRepositories) context.copyWithNewNodeCache([], repositories = []) else context,
            rootCacheEntryKey = RootCacheEntryKey.FromChildren,
            children = listOf(context.toMavenDependencyNode(coordinates,false))
        )

        val resolvedGraph = resolver.resolveDependencies(root, resolutionLevel).root

        if (expectFromCache != null) {
            assertEquals(
                expected = expectFromCache,
                actual = testExporter.finishedSpanItems.none { it.name == "DR.graph:resolution" },
                message = if (expectFromCache) {
                    "The resolution should be skipped and the graph reused from cache"
                } else {
                    "The resolution should be performed, not taken from the cache"
                },
            )
        }

        if (assertCorrectResolution)  {
            resolvedGraph.verifyMessages()
            assertFiles(testInfo, resolvedGraph)
        }
        return resolvedGraph
    }

    /**
     * Files of a simple library served by [serveFixture].
     */
    private fun libFixture(): Map<String, ByteArray> {
        val pom = """
            <project>
              <modelVersion>4.0.0</modelVersion>
              <groupId>org.example</groupId>
              <artifactId>lib</artifactId>
              <version>1.0</version>
            </project>
        """.trimIndent().toByteArray()
        val jar = "stub jar".toByteArray()
        return mapOf(
            "/org/example/lib/1.0/lib-1.0.pom" to pom,
            "/org/example/lib/1.0/lib-1.0.pom.sha1" to pom.sha1().toByteArray(),
            "/org/example/lib/1.0/lib-1.0.jar" to jar,
            "/org/example/lib/1.0/lib-1.0.jar.sha1" to jar.sha1().toByteArray(),
        )
    }

    /**
     * Installs the pom and the jar of [libFixture] without checksums, as Gradle `publishToMavenLocal` does.
     */
    private fun installLib(mavenLocal: Path) {
        val artifactDir = mavenLocal.resolve("org/example/lib/1.0").createDirectories()
        ["lib-1.0.pom", "lib-1.0.jar"].forEach { fileName ->
            artifactDir.resolve(fileName).writeBytes(libFixture().getValue("/org/example/lib/1.0/$fileName"))
        }
    }

    /**
     * Serves [libFixture], answering 404 to everything else.
     */
    private fun serveFixture(exchange: HttpExchange) {
        val content = libFixture()[exchange.requestURI.path]
        when {
            exchange.requestMethod == "HEAD" || content == null -> exchange.sendResponseHeaders(404, -1)
            else -> {
                exchange.sendResponseHeaders(200, content.size.toLong())
                exchange.responseBody.write(content)
            }
        }
    }

    private fun createTestTelemetry(exporter: SpanExporter): OpenTelemetry {
        val tracerProvider = SdkTracerProvider.builder()
            .addSpanProcessor(SimpleSpanProcessor.create(exporter))
            .build()
        return OpenTelemetrySdk.builder()
            .setTracerProvider(tracerProvider)
            .build()
    }
}
