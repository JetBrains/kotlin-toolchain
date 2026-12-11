/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.dependency.resolution

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.opentelemetry.api.OpenTelemetry
import kotlinx.coroutines.test.TestScope
import org.intellij.lang.annotations.Language
import org.jetbrains.amper.dependency.resolution.diagnostics.Message
import org.jetbrains.amper.dependency.resolution.diagnostics.Severity
import org.jetbrains.amper.dependency.resolution.diagnostics.SimpleDiagnosticDescriptor
import org.jetbrains.amper.dependency.resolution.diagnostics.detailedMessage
import org.jetbrains.amper.test.Dirs
import org.jetbrains.amper.test.assertEqualsWithDiff
import org.jetbrains.amper.test.dr.toMavenNode
import org.jetbrains.amper.test.golden.goldenFileOsArchAware
import org.jetbrains.amper.test.runTestRespectingDelays
import org.junit.jupiter.api.TestInfo
import org.junit.jupiter.api.fail
import org.opentest4j.AssertionFailedError
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.file.Path
import java.security.MessageDigest
import java.util.*
import java.util.concurrent.Executors
import kotlin.contracts.InvocationKind
import kotlin.contracts.contract
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.io.path.Path
import kotlin.io.path.createFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeLines
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

abstract class BaseDRTest {
    protected open val testDataPath: Path
        get() = Path("testData")

    protected suspend fun doTest(
        root: DependencyNodeHolderWithContext,
        verifyMessages: Boolean = true,
        @Language("text") expected: String? = null,
        filterMessages: List<Message>.() -> List<Message> = { defaultFilterMessages() },
        transitive: Boolean = true,
    ): DependencyNodeHolderWithContext {
        val resolver = Resolver()
        resolver.buildGraph(root, ResolutionLevel.NETWORK, transitive = transitive)
        root.verifyGraphConnectivity()
        if (verifyMessages) {
            root.verifyMessages(filterMessages)
        }
        expected?.let { assertEquals(expected, root) }
        return root
    }

    protected suspend fun doTestByFile(
        testInfo: TestInfo,
        root: DependencyNodeHolderWithContext,
        verifyMessages: Boolean = true,
        filterMessages: List<Message>.() -> List<Message> = { defaultFilterMessages() }
    ): DependencyNode {
        val goldenFile = goldenFileOsArchAware("${testInfo.nameToGoldenFile()}.tree.txt")
        return withActualDump(goldenFile) {
            if (!goldenFile.exists()) fail("Golden file with the resolved tree '$goldenFile' doesn't exist")
            val expected = goldenFile.readText().replace("\r\n", "\n").trim()
            doTest(
                root,
                verifyMessages,
                expected,
                filterMessages,
            )
        }
    }

    private suspend fun doTestImpl(
        testInfo: TestInfo,
        dependency: List<String> = listOf(testInfo.nameToDependency()),
        scope: ResolutionScope = ResolutionScope.COMPILE,
        platform: Set<ResolutionPlatform> = setOf(ResolutionPlatform.JVM),
        repositories: List<Repository> = listOf(REDIRECTOR_MAVEN_CENTRAL),
        verifyMessages: Boolean = true,
        @Language("text") expected: String? = null,
        cacheBuilder: FileCacheBuilder.() -> Unit = cacheBuilder(Dirs.userCacheRoot),
        openTelemetry: OpenTelemetry? = null,
        jdkVersion: JavaVersion? = null,
        transitive: Boolean = true,
        filterMessages: List<Message>.() -> List<Message> = { defaultFilterMessages() }
    ): DependencyNodeHolderWithContext =
        context(scope, platform, repositories, cacheBuilder, openTelemetry, jdkVersion)
            .let { context ->
                val root = dependency.toRootNode(context)
                doTest(root, verifyMessages, expected, filterMessages, transitive)
            }

    protected suspend fun doTest(
        testInfo: TestInfo,
        dependency: String = testInfo.nameToDependency(),
        scope: ResolutionScope = ResolutionScope.COMPILE,
        platform: Set<ResolutionPlatform> = setOf(ResolutionPlatform.JVM),
        repositories: List<Repository> = listOf(REDIRECTOR_MAVEN_CENTRAL),
        verifyMessages: Boolean = true,
        @Language("text") expected: String? = null,
        cacheBuilder: FileCacheBuilder.() -> Unit = cacheBuilder(Dirs.userCacheRoot),
        filterMessages: List<Message>.() -> List<Message> = { defaultFilterMessages() },
        openTelemetry: OpenTelemetry? = null,
        transitive: Boolean = true,
    ): DependencyNodeHolderWithContext = doTest(
        testInfo,
        listOf(dependency),
        scope,
        platform,
        repositories,
        verifyMessages,
        expected,
        cacheBuilder,
        filterMessages,
        openTelemetry,
        transitive = transitive,
    )

    protected suspend fun doTestByFile(
        testInfo: TestInfo,
        dependency: List<String> = listOf(testInfo.nameToDependency()),
        scope: ResolutionScope = ResolutionScope.COMPILE,
        platform: Set<ResolutionPlatform> = setOf(ResolutionPlatform.JVM),
        repositories: List<Repository> = listOf(REDIRECTOR_MAVEN_CENTRAL),
        verifyMessages: Boolean = true,
        cacheBuilder: FileCacheBuilder.() -> Unit = cacheBuilder(Dirs.userCacheRoot),
        filterMessages: List<Message>.() -> List<Message> = { defaultFilterMessages() },
        openTelemetry: OpenTelemetry? = null,
        jdkVersion: JavaVersion? = null,
        transitive: Boolean = true,
    ): DependencyNodeHolderWithContext {
        val goldenFile = goldenFileOsArchAware("${testInfo.nameToGoldenFile()}.tree.txt")
        return withActualDump(goldenFile) {
            if (!goldenFile.exists()) { goldenFile.createFile() }
            val expected = goldenFile.readText().replace("\r\n", "\n").trim()
            doTest(
                testInfo = testInfo,
                dependency = dependency,
                scope,
                platform,
                repositories,
                verifyMessages,
                expected,
                cacheBuilder,
                filterMessages,
                openTelemetry,
                jdkVersion,
                transitive,
            )
        }
    }

    protected fun goldenFileOsArchAware(goldenFileBaseName: String) =
        testDataPath.goldenFileOsArchAware(goldenFileBaseName)

    private inline fun <T> withActualDump(expectedResultPath: Path? = null, block: () -> T): T {
        contract {
            callsInPlace(block, InvocationKind.EXACTLY_ONCE)
            returnsResultOf(block)
        }
        return try {
            block()
        } catch (e: AssertionFailedError) {
            if (e.isExpectedDefined && e.isActualDefined && expectedResultPath != null) {
                val actualResultPath = expectedResultPath.parent.resolve(expectedResultPath.fileName.name + ".tmp")
                when(e.actual.value) {
                    is List<*> -> actualResultPath.writeLines((e.actual.value as List<*>).map { it.toString() })
                    is String -> actualResultPath.writeText(e.actual.value as String)
                    else -> { /* do nothing */ }
                }
            }
            throw e
        }.also {
            expectedResultPath?.parent?.resolve(expectedResultPath.fileName.name + ".tmp")?.deleteIfExists()
        }
    }

    protected suspend fun doTest(
        testInfo: TestInfo,
        dependency: List<String>,
        scope: ResolutionScope = ResolutionScope.COMPILE,
        platform: Set<ResolutionPlatform> = setOf(ResolutionPlatform.JVM),
        repositories: List<Repository> = listOf(REDIRECTOR_MAVEN_CENTRAL),
        verifyMessages: Boolean = true,
        @Language("text") expected: String? = null,
        cacheBuilder: FileCacheBuilder.() -> Unit = cacheBuilder(Dirs.userCacheRoot),
        filterMessages: List<Message>.() -> List<Message> = { defaultFilterMessages() },
        openTelemetry: OpenTelemetry? = null,
        jdkVersion: JavaVersion? = null,
        transitive: Boolean = true,
    ): DependencyNodeHolderWithContext = doTestImpl(
        testInfo,
        dependency,
        scope,
        platform,
        repositories,
        verifyMessages,
        expected,
        cacheBuilder,
        openTelemetry,
        jdkVersion,
        transitive,
        filterMessages,
    )


    protected fun context(
        scope: ResolutionScope = ResolutionScope.COMPILE,
        platform: Set<ResolutionPlatform> = setOf(ResolutionPlatform.JVM),
        repositories: List<Repository> = listOf(REDIRECTOR_MAVEN_CENTRAL),
        cacheBuilder: FileCacheBuilder.() -> Unit = cacheBuilder(Dirs.userCacheRoot),
        openTelemetry: OpenTelemetry? = null,
        jdkVersion: JavaVersion? = null
    ) = Context {
        this.scope = scope
        this.platforms = platform
        this.repositories = repositories
        this.cache = cacheBuilder
        this.openTelemetry = openTelemetry
        this.incrementalCache = null // no cache in DR tests
        this.jdkVersion = jdkVersion
    }

    protected fun cacheBuilder(cacheRoot: Path): FileCacheBuilder.() -> Unit = {
        getDefaultFileCacheBuilder(cacheRoot).invoke(this)
        readOnlyExternalRepositories = emptyList()
    }

    protected fun DependencyNode.verifyGraphConnectivity() {
        val queue = LinkedList(listOf(this))
        val verified = mutableSetOf<DependencyNode>()
        while (queue.isNotEmpty()) {
            val node = queue.remove()
            node.children.forEach { assertTrue(node in it.parents, "Parents don't match") }
            verified.add(node)
            queue += node.children.filter { it !in verified }
        }
    }

    private fun assertEquals(@Language("text") expected: String, root: DependencyNode) =
        assertEqualsWithDiff(expected.trimEnd().lines(), root.prettyPrint().trimEnd().lines())

    protected fun List<String>.toRootNode(context: Context) =
        RootDependencyNodeWithContext(children = map { it.toMavenNode(context) }, templateContext = context)

    protected fun assertFiles(
        files: List<String>,
        root: DependencyNode,
        withSources: Boolean = false,
    ) {
        root.distinctBfsSequence()
            .filterIsInstance<MavenDependencyNode>()
            .flatMap {
                it.dependency.files(withSources) + it.dependency.kmpResourcesFiles
            }
            .mapNotNull { file -> file.resolvedPath?.let { file to it } }
            .sortedBy { it.second.name }
            .distinctBy { it.second }
            .toSet()
            .let {
                assertEqualsWithDiff(files, it.map { file -> file.second.name })
            }
    }

    protected fun assertFiles(
        testInfo: TestInfo,
        root: DependencyNode,
        withSources: Boolean = false,
    ) {
        val fileList = goldenFileOsArchAware("${testInfo.nameToGoldenFile()}.files.txt")
        if (!fileList.exists()) { fileList.createFile() }
        val expected = fileList.readText().trim().lines()
        withActualDump(fileList) {
            assertFiles(expected, root, withSources)
        }
    }

    protected suspend fun downloadAndAssertFiles(
        testInfo: TestInfo,
        root: DependencyNodeHolderWithContext,
        withSources: Boolean = false,
        verifyMessages: Boolean = false,
        filterMessages: List<Message>.() -> List<Message> = { defaultFilterMessages() }
    ) {
        downloadDependencies(root, withSources, verifyMessages, filterMessages)
        assertFiles(testInfo, root, withSources)
    }

    protected suspend fun downloadAndAssertFiles(
        files: List<String>, root: DependencyNodeHolderWithContext, withSources: Boolean = false,
        verifyMessages: Boolean = false,
        filterMessages: List<Message>.() -> List<Message> = { defaultFilterMessages() }
    ) {
        downloadDependencies(root, withSources, verifyMessages, filterMessages)
        assertFiles(files, root, withSources)
    }

    private suspend fun downloadDependencies(
        root: DependencyNodeHolderWithContext,
        withSources: Boolean,
        verifyMessages: Boolean,
        filterMessages: List<Message>.() -> List<Message>
    ) {
        Resolver().downloadDependencies(root, downloadSources = withSources)
        if (verifyMessages) {
            root.verifyMessages(filterMessages)
        }
    }

    companion object {
        internal val REDIRECTOR_MAVEN_CENTRAL = MavenRepository("https://cache-redirector.jetbrains.com/repo1.maven.org/maven2")
        internal val REDIRECTOR_INTELLIJ_SNAPSHOTS =
            MavenRepository("https://cache-redirector.jetbrains.com/www.jetbrains.com/intellij-repository/snapshots")
        internal val REDIRECTOR_INTELLIJ_DEPS =
            MavenRepository("https://cache-redirector.jetbrains.com/packages.jetbrains.team/maven/p/ij/intellij-dependencies")
        internal val REDIRECTOR_MAVEN_GOOGLE = MavenRepository("https://cache-redirector.jetbrains.com/maven.google.com")
        internal val REDIRECTOR_DL_GOOGLE_ANDROID =
            MavenRepository("https://cache-redirector.jetbrains.com/dl.google.com/dl/android/maven2")
        internal val REDIRECTOR_COMPOSE_DEV =
            MavenRepository("https://cache-redirector.jetbrains.com/maven.pkg.jetbrains.space/public/p/compose/dev")
        internal val REDIRECTOR_JETBRAINS_KPM_PUBLIC =
            MavenRepository("https://cache-redirector.jetbrains.com/packages.jetbrains.team/maven/p/kpm/public")

        /**
         * A local copy of the IntelliJ snapshots repository ([REDIRECTOR_INTELLIJ_SNAPSHOTS]) with the published pom of
         *  `com.jetbrains.intellij.platform:core-impl`.
         *
         * Like the original repository, the copy doesn't have maven-metadata.xml.
         * (the original repository removes old SNAPSHOT versions, so the tests use the copy that never go away).
         */
        internal val INTELLIJ_SNAPSHOTS_LOCAL_COPY: Path = Path("testData/intellijSnapshots")

        internal val MAVEN_LOCAL = MavenLocal

        /**
         * Run DR test respecting delays inside DR code.
         */
        fun runDrTest(
            context: CoroutineContext = EmptyCoroutineContext,
            timeout: Duration = 1.minutes,
            testBody: suspend TestScope.() -> Unit
        ) = runTestRespectingDelays(context = context, timeout = timeout, testBody = testBody)

        /**
         * Run DR test respecting delays inside DR code.
         */
        fun runSlowDrTest(
            context: CoroutineContext = EmptyCoroutineContext,
            timeout: Duration = 5.minutes,
            testBody: suspend TestScope.() -> Unit
        ) = runDrTest(context = context, testBody = testBody, timeout = timeout)

        fun List<Message>.defaultFilterMessages(): List<Message> =
            filter { it.severity > Severity.INFO }

        internal fun DependencyNode.verifyMessages(filterMessages: List<Message>.() -> List<Message> = { defaultFilterMessages() }) {
            distinctBfsSequence().forEach {
                it.verifyOwnMessages(filterMessages)
            }
        }

        internal fun DependencyNode.verifyOwnMessages(filterMessages: List<Message>.() -> List<Message> = { defaultFilterMessages() }) {
            val messages = this.messages.filterMessages()
            assertTrue(
                messages.isEmpty(),
                "There must be no messages for $this:\n${messages.joinToString("\n") { it.detailedMessage }}"
            )
        }

        internal fun MavenDependency.verifyOwnMessages(filterMessages: List<Message>.() -> List<Message> = { defaultFilterMessages() }) {
            val messages = this.messages.filterMessages()
            assertTrue(
                messages.isEmpty(),
                "There must be no messages for $this:\n${messages.joinToString("\n") { it.detailedMessage }}"
            )
        }

        internal inline fun <reified MessageT : Message> assertTheOnlyNonInfoMessage(
            root: DependencyNode,
            severity: Severity,
            transitively: Boolean = false
        ): MessageT {
            val nodes = if (transitively) root.distinctBfsSequence() else sequenceOf(root)
            val messages = nodes.flatMap{ node -> node.children.flatMap { it.messages.defaultFilterMessages() } }
            val message = messages.singleOrNull()
            assertNotNull(message, "A single error message is expected, but found: ${messages.toSet()}")
            assertEquals(
                severity,
                assertIs<MessageT>(message, "Unexpected error message").severity,
                "Unexpected severity of the error message"
            )
            return message
        }

        internal fun assertTheOnlyNonInfoMessage(
            root: DependencyNode,
            diagnostic: SimpleDiagnosticDescriptor,
            severity: Severity = diagnostic.defaultSeverity,
            transitively: Boolean = false
        ): Message {
            val nodes = if (transitively) root.distinctBfsSequence() else sequenceOf(root)
            val messages = nodes.flatMap{ node -> node.children.flatMap { it.messages.defaultFilterMessages() } }
            val message = messages.singleOrNull()
            assertNotNull(message, "A single error message is expected, but found: ${messages.toSet()}")
            assertEquals(
                diagnostic.id,
                message.id,
                "Unexpected error message"
            )
            assertEquals(
                severity,
                message.severity,
                "Unexpected severity of the error message"
            )
            return message
        }
    }

    protected fun MavenCoordinates.toUrl(repository: MavenRepository, extension: String = "jar"): String {
        return StringBuilder(repository.url.trimEnd('/'))
            .appendToUrl(groupId.replace(".", "/"))
            .appendToUrl(artifactId)
            .appendToUrl(version.orUnspecified())
            .appendToUrl("$artifactId-$version.$extension")
            .toString()
    }

    private fun StringBuilder.appendToUrl(suffix: String): StringBuilder {
        ensureEndsWith("/")
        append(suffix.trimStart('/'))
        return this
    }

    private fun StringBuilder.ensureEndsWith(suffix: String = "/"): StringBuilder {
        if (!endsWith(suffix)) append(suffix)
        return this
    }

    protected fun ByteArray.sha1(): String =
        MessageDigest.getInstance("SHA-1").digest(this).joinToString("") { "%02x".format(it) }

    /**
     * Runs [block] against a repository served by a local HTTP server, which answers every request with [handler].
     */
    protected suspend fun <T> withRepository(
        handler: (HttpExchange) -> Unit,
        block: suspend (MavenRepository) -> T,
    ): T {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 10)
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/") { exchange ->
            try {
                handler(exchange)
            } finally {
                exchange.close()
            }
        }
        server.start()
        try {
            return block(MavenRepository("http://127.0.0.1:${server.address.port}"))
        } finally {
            server.stop(0)
        }
    }

    /**
     * Returns a [withRepository] handler that serves the files of given [root] directory,
     * which should have valid Maven repository layout.
     *
     * jars from repositories are not served (since it is not a god idea to store those in git),
     * instead a stub jar for each pom found in the repo is served (together with its SHA-1 checksum),
     * so [root] doesn't need jar or checksum files to be used in case returning ANY jar is OK for a test purposes.
     */
    protected fun serveRepositoryCopy(root: Path): (HttpExchange) -> Unit = { exchange ->
        val content = root.repositoryFileContent(exchange.requestURI.path.removePrefix("/"))
        when {
            content == null -> exchange.sendResponseHeaders(404, -1)
            exchange.requestMethod == "HEAD" -> exchange.sendResponseHeaders(200, -1)
            else -> {
                exchange.sendResponseHeaders(200, content.size.toLong())
                exchange.responseBody.write(content)
            }
        }
    }

    private fun Path.repositoryFileContent(relativePath: String): ByteArray? {
        val file = resolve(relativePath)
        if (file.isRegularFile()) return file.readBytes()
        if (relativePath.endsWith(".sha1")) {
            return repositoryFileContent(relativePath.removeSuffix(".sha1"))?.sha1()?.toByteArray()
        }
        if (relativePath.endsWith(".jar") && resolve(relativePath.removeSuffix(".jar") + ".pom").isRegularFile()) {
            return "stub jar".toByteArray()
        }
        return null
    }

    protected fun computeHash(algorithm: String, data: ByteArray): Hasher {
        val hashArgorithm = hashAlgorithms.singleOrNull { it.name == algorithm }
            ?: error("hash algorithms sha1 is not available")
        return Hasher(hashArgorithm).also {
            it.writer.write(ByteBuffer.wrap(data))
        }
    }
}
