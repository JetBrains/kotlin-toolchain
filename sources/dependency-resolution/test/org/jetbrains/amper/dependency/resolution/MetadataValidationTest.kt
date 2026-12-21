/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.dependency.resolution

import com.sun.net.httpserver.HttpExchange
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.InvalidValueInMetadata
import org.jetbrains.amper.dependency.resolution.diagnostics.Message
import org.jetbrains.amper.dependency.resolution.diagnostics.WithChildMessages
import org.jetbrains.amper.test.dr.toMavenNode
import org.jetbrains.gradle.module.metadata.format.Component
import org.jetbrains.gradle.module.metadata.format.File
import org.jetbrains.gradle.module.metadata.format.Module
import org.jetbrains.gradle.module.metadata.format.Variant
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createParentDirectories
import kotlin.io.path.div
import kotlin.io.path.outputStream
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MetadataValidationTest : BaseDRTest() {

    @TempDir
    lateinit var tmpDir: Path

    @Test
    fun `valid path segments`() {
        for (segment in ["lib", "1.0-SNAPSHOT", "(1.0,2.0)", ".lib", "..lib", "a..b", "bibliothèque"]) {
            assertTrue(segment.isValidPathSegment(), "'$segment' must be valid")
        }
    }

    @Test
    fun `invalid path segments`() {
        val segments = ["", ".", "..", "...", "lib.", "a/b", "a\\b", "C:", "a:b", "a b", "a\tb", "a\nb", "a\rb", "a\u0085b", "a\u0000b"]
        for (segment in segments) {
            assertFalse(segment.isValidPathSegment(), "'$segment' must be invalid")
        }
    }

    @Test
    fun `group with empty part`() {
        assertTrue("org.example".isValidGroup())
        for (group in [".org", "org.", "org..example"]) {
            assertFalse(group.isValidGroup(), "'$group' must be invalid")
        }
    }

    @Test
    fun `valid file urls`() {
        for (url in ["lib-1.0.jar", "../33.4.8-jre/guava-33.4.8-jre.jar", "../../lib-jvm/1.0/lib-jvm-1.0.jar"]) {
            assertTrue(url.isValidFileUrl(), "'$url' must be valid")
        }
    }

    @Test
    fun `invalid file urls`() {
        val urls = [
            "..", "../..", "../../..", "../../../lib.jar", "a/../../lib.jar", "/lib.jar", "C:/lib.jar", "..\\lib.jar",
            "./lib.jar", "sub//lib.jar", "../33.4.8-jre/",
        ]
        for (url in urls) {
            assertFalse(url.isValidFileUrl(), "'$url' must be invalid")
        }
    }

    @Test
    fun `non-hex hashes in module metadata`() {
        val file = File(name = "lib-1.0.jar", url = "lib-1.0.jar", sha512 = "../outside", sha256 = "null", sha1 = "0123456789abcdefABCDEF", md5 = "")
        val module = Module(
            formatVersion = "1.1",
            component = Component(group = "org.example", module = "lib", version = "1.0"),
            variants = [Variant(name = "apiElements", files = [file])],
        )
        assertEquals(file.copy(sha512 = null, sha256 = null, md5 = null), module.withHexHashesOnly().variants.single().files.single())
    }

    @Test
    fun `module metadata with file url leading outside`() = runDrTest {
        val url = "../../../outside/lib-1.0.jar"
        val resolution = resolveLibrary(
            "lib-1.0.pom" to "do_not_remove: published-with-gradle-metadata",
            "lib-1.0.module" to """
                {
                  "formatVersion": "1.1",
                  "component": { "group": "org.example", "module": "lib", "version": "1.0" },
                  "variants": [
                    {
                      "name": "apiElements",
                      "attributes": { "org.gradle.category": "library", "org.gradle.usage": "java-api" },
                      "files": [ { "name": "lib-1.0.jar", "url": "$url" } ]
                    }
                  ]
                }
            """.trimIndent(),
        )

        assertInvalidValueReported(resolution, url)
    }

    @Test
    fun `module metadata with file name leading outside`() = runDrTest {
        val name = "../../../outside/lib-1.0.jar"
        val resolution = resolveLibrary(
            "lib-1.0.pom" to "do_not_remove: published-with-gradle-metadata",
            "lib-1.0.module" to """
                {
                  "formatVersion": "1.1",
                  "component": { "group": "org.example", "module": "lib", "version": "1.0" },
                  "variants": [
                    {
                      "name": "apiElements",
                      "attributes": { "org.gradle.category": "library", "org.gradle.usage": "java-api" },
                      "files": [ { "name": "$name", "url": "lib-1.0.jar" } ]
                    }
                  ]
                }
            """.trimIndent(),
        )

        assertInvalidValueReported(resolution, name)
    }

    @Test
    fun `kotlin metadata file leading outside`() = runDrTest {
        val url = "../../../outside/lib-metadata-1.0.jar"
        val resolution = resolveLibrary(
            "lib-1.0.pom" to "do_not_remove: published-with-gradle-metadata",
            "lib-1.0.module" to """
                {
                  "formatVersion": "1.1",
                  "component": { "group": "org.example", "module": "lib", "version": "1.0" },
                  "variants": [
                    {
                      "name": "metadataApiElements",
                      "attributes": { "org.gradle.category": "library", "org.gradle.usage": "kotlin-metadata", "org.jetbrains.kotlin.platform.type": "common" },
                      "files": [ { "name": "lib-metadata-1.0.jar", "url": "$url" } ]
                    }
                  ]
                }
            """.trimIndent(),
            platforms = [ResolutionPlatform.JVM, ResolutionPlatform.IOS_ARM64],
        )

        assertInvalidValueReported(resolution, url)
    }

    @Test
    fun `module metadata with available-at leading outside`() = runDrTest {
        val resolution = resolveLibrary(
            "lib-1.0.pom" to "do_not_remove: published-with-gradle-metadata",
            "lib-1.0.module" to """
                {
                  "formatVersion": "1.1",
                  "component": { "group": "org.example", "module": "lib", "version": "1.0" },
                  "variants": [
                    {
                      "name": "jvmApiElements",
                      "attributes": { "org.gradle.category": "library", "org.gradle.usage": "java-api", "org.jetbrains.kotlin.platform.type": "jvm" },
                      "available-at": { "url": "../../lib-jvm/1.0/lib-jvm-1.0.module", "group": "org.example", "module": "lib-jvm", "version": "$escapingVersion" }
                    }
                  ]
                }
            """.trimIndent(),
        )

        assertInvalidValueReported(resolution, escapingVersion)
    }

    @Test
    fun `multiplatform module metadata with available-at leading outside`() = runDrTest {
        // The metadata jar has no source sets, so DR looks for them in the modules of the iOS variants.
        val metadataJar = (repositoryRoot / "org/example/lib/1.0/lib-1.0.jar").createParentDirectories()
        ZipOutputStream(metadataJar.outputStream()).use {
            it.putNextEntry(ZipEntry("META-INF/kotlin-project-structure-metadata.json"))
            it.write(
                """
                {
                  "projectStructure": {
                    "formatVersion": "0.3.3",
                    "isPublishedAsRoot": "true",
                    "variants": [
                      { "name": "iosArm64ApiElements", "sourceSet": [ "iosMain" ] },
                      { "name": "iosX64ApiElements", "sourceSet": [ "iosMain" ] }
                    ],
                    "sourceSets": [ { "name": "iosMain", "dependsOn": [], "moduleDependency": [], "binaryLayout": "klib" } ]
                  }
                }
                """.trimIndent().toByteArray()
            )
        }
        val resolution = resolveLibrary(
            "lib-1.0.pom" to "do_not_remove: published-with-gradle-metadata",
            "lib-1.0.module" to """
                {
                  "formatVersion": "1.1",
                  "component": { "group": "org.example", "module": "lib", "version": "1.0" },
                  "variants": [
                    {
                      "name": "metadataApiElements",
                      "attributes": { "org.gradle.category": "library", "org.gradle.jvm.environment": "non-jvm", "org.gradle.usage": "kotlin-metadata", "org.jetbrains.kotlin.platform.type": "common" },
                      "files": [ { "name": "lib-metadata-1.0.jar", "url": "lib-1.0.jar" } ]
                    },
                    ${iosVariant("iosArm64", "ios_arm64")},
                    ${iosVariant("iosX64", "ios_x64")}
                  ]
                }
            """.trimIndent(),
            platforms = [ResolutionPlatform.IOS_ARM64, ResolutionPlatform.IOS_X64],
        )

        assertInvalidValueReported(resolution, escapingVersion)
    }

    @Test
    fun `module metadata with dependency leading outside`() = runDrTest {
        val resolution = resolveLibrary(
            "lib-1.0.pom" to "do_not_remove: published-with-gradle-metadata",
            "lib-1.0.module" to """
                {
                  "formatVersion": "1.1",
                  "component": { "group": "org.example", "module": "lib", "version": "1.0" },
                  "variants": [
                    {
                      "name": "apiElements",
                      "attributes": { "org.gradle.category": "library", "org.gradle.usage": "java-api" },
                      "dependencies": [ { "group": "org.example", "module": "dep", "version": { "requires": "$escapingVersion" } } ],
                      "files": [ { "name": "lib-1.0.jar", "url": "lib-1.0.jar" } ]
                    }
                  ]
                }
            """.trimIndent(),
        )

        assertInvalidValueReported(resolution, escapingVersion)
    }

    @Test
    fun `platform module metadata with component leading outside`() = runDrTest {
        // The version is higher than 1.0, so a constraint with this version upgrades org.example:lib to it
        val componentVersion = "2.0/../../../outside"
        val resolution = resolveLibrary(
            "lib-1.0.pom" to "do_not_remove: published-with-gradle-metadata",
            "lib-1.0.module" to """
                {
                  "formatVersion": "1.1",
                  "component": { "group": "org.example", "module": "lib", "version": "1.0" },
                  "variants": [
                    {
                      "name": "jvmApiElements",
                      "attributes": { "org.gradle.category": "library", "org.gradle.usage": "java-api", "org.jetbrains.kotlin.platform.type": "jvm" },
                      "available-at": { "url": "../../lib-jvm/1.0/lib-jvm-1.0.module", "group": "org.example", "module": "lib-jvm", "version": "1.0" }
                    }
                  ]
                }
            """.trimIndent(),
            "lib-jvm-1.0.pom" to "do_not_remove: published-with-gradle-metadata",
            "lib-jvm-1.0.module" to """
                {
                  "formatVersion": "1.1",
                  "component": { "url": "../../lib/1.0/lib-1.0.module", "group": "org.example", "module": "lib", "version": "$componentVersion" },
                  "variants": [
                    {
                      "name": "jvmApiElements",
                      "attributes": { "org.gradle.category": "library", "org.gradle.usage": "java-api", "org.jetbrains.kotlin.platform.type": "jvm" },
                      "files": [ { "name": "lib-jvm-1.0.jar", "url": "lib-jvm-1.0.jar" } ]
                    }
                  ]
                }
            """.trimIndent(),
        )

        assertInvalidValueReported(resolution, componentVersion)
    }

    @Test
    fun `pom with dependency leading outside`() = runDrTest {
        val resolution = resolveLibrary(
            "lib-1.0.pom" to pom(
                """
                <dependencies>
                  <dependency>
                    <groupId>org.example</groupId>
                    <artifactId>dep</artifactId>
                    <version>$escapingVersion</version>
                  </dependency>
                </dependencies>
                """
            ),
        )

        assertInvalidValueReported(resolution, escapingVersion)
    }

    @Test
    fun `pom with classifier leading outside`() = runDrTest {
        val resolution = resolveLibrary(
            "lib-1.0.pom" to pom(
                """
                <dependencies>
                  <dependency>
                    <groupId>org.example</groupId>
                    <artifactId>dep</artifactId>
                    <version>1.0</version>
                    <classifier>$escapingVersion</classifier>
                  </dependency>
                </dependencies>
                """
            ),
            "dep-1.0.pom" to pom("", artifactId = "dep"),
        )

        assertInvalidValueReported(resolution, escapingVersion)
    }

    @Test
    fun `pom with type leading outside`() = runDrTest {
        val type = "jar/../../../outside"
        val resolution = resolveLibrary(
            "lib-1.0.pom" to pom(
                """
                <dependencies>
                  <dependency>
                    <groupId>org.example</groupId>
                    <artifactId>dep</artifactId>
                    <version>1.0</version>
                    <type>$type</type>
                  </dependency>
                </dependencies>
                """
            ),
            "dep-1.0.pom" to pom("", artifactId = "dep"),
        )

        assertInvalidValueReported(resolution, type)
    }

    @Test
    fun `pom with parent leading outside`() = runDrTest {
        val resolution = resolveLibrary(
            "lib-1.0.pom" to pom(
                """
                <parent>
                  <groupId>org.example</groupId>
                  <artifactId>parent</artifactId>
                  <version>$escapingVersion</version>
                </parent>
                """
            ),
        )

        assertInvalidValueReported(resolution, escapingVersion)
    }

    @Test
    fun `pom with bom import leading outside`() = runDrTest {
        val resolution = resolveLibrary(
            "lib-1.0.pom" to pom(
                """
                <dependencyManagement>
                  <dependencies>
                    <dependency>
                      <groupId>org.example</groupId>
                      <artifactId>bom</artifactId>
                      <version>$escapingVersion</version>
                      <type>pom</type>
                      <scope>import</scope>
                    </dependency>
                  </dependencies>
                </dependencyManagement>
                """
            ),
        )

        assertInvalidValueReported(resolution, escapingVersion)
    }

    @Test
    fun `pom with packaging leading outside`() = runDrTest {
        val packaging = "jar/../../../outside"
        val resolution = resolveLibrary("lib-1.0.pom" to pom("<packaging>$packaging</packaging>"))

        assertInvalidValueReported(resolution, packaging)
    }

    @Test
    fun `snapshot version leading outside is ignored`() = runDrTest {
        val directory = repositoryRoot / "org/example/lib/1.0-SNAPSHOT"
        (directory / "lib-1.0-SNAPSHOT.pom").createParentDirectories().writeText(pom("", version = "1.0-SNAPSHOT"))
        (directory / "maven-metadata.xml").writeText(
            """
            <metadata>
              <groupId>org.example</groupId>
              <artifactId>lib</artifactId>
              <version>1.0-SNAPSHOT</version>
              <versioning>
                <snapshot><timestamp>20260101.000000</timestamp><buildNumber>1</buildNumber></snapshot>
                <lastUpdated>20260101000000</lastUpdated>
                <snapshotVersions>
                  <snapshotVersion><extension>pom</extension><value>$escapingVersion</value><updated>20260101000000</updated></snapshotVersion>
                  <snapshotVersion><extension>jar</extension><value>$escapingVersion</value><updated>20260101000000</updated></snapshotVersion>
                </snapshotVersions>
              </versioning>
            </metadata>
            """.trimIndent()
        )

        val resolution = resolveFromRepository("org.example:lib:1.0-SNAPSHOT")

        assertNothingReported(resolution)
    }

    @Test
    fun `unselected variant isn't checked`() = runDrTest {
        // DR selects 'apiElements' for the compile scope
        val resolution = resolveLibrary(
            "lib-1.0.pom" to "do_not_remove: published-with-gradle-metadata",
            "lib-1.0.module" to """
                {
                  "formatVersion": "1.1",
                  "component": { "group": "org.example", "module": "lib", "version": "1.0" },
                  "variants": [
                    {
                      "name": "apiElements",
                      "attributes": { "org.gradle.category": "library", "org.gradle.usage": "java-api" },
                      "files": [ { "name": "lib-1.0.jar", "url": "lib-1.0.jar" } ]
                    },
                    {
                      "name": "runtimeElements",
                      "attributes": { "org.gradle.category": "library", "org.gradle.usage": "java-runtime" },
                      "dependencies": [ { "group": "org.example", "module": "dep", "version": { "requires": "$escapingVersion" } } ],
                      "dependencyConstraints": [ { "group": "org.example", "module": "constraint", "version": { "requires": "$escapingVersion" } } ],
                      "files": [ { "name": "lib-1.0.jar", "url": "lib-1.0.jar" } ],
                      "capabilities": [ { "group": "org.example", "name": "lib/../outside", "version": "1.0" } ]
                    }
                  ]
                }
            """.trimIndent(),
        )

        assertNothingReported(resolution)
    }

    @Test
    fun `unused constraint in module metadata isn't checked`() = runDrTest {
        val resolution = resolveLibrary(
            "lib-1.0.pom" to "do_not_remove: published-with-gradle-metadata",
            "lib-1.0.module" to """
                {
                  "formatVersion": "1.1",
                  "component": { "group": "org.example", "module": "lib", "version": "1.0" },
                  "variants": [
                    {
                      "name": "apiElements",
                      "attributes": { "org.gradle.category": "library", "org.gradle.usage": "java-api" },
                      "dependencyConstraints": [ { "group": "org.example", "module": "dep", "version": { "requires": "$escapingVersion" } } ],
                      "files": [ { "name": "lib-1.0.jar", "url": "lib-1.0.jar" } ]
                    }
                  ]
                }
            """.trimIndent(),
        )

        assertNothingReported(resolution)
    }

    @Test
    fun `own component in module metadata isn't checked`() = runDrTest {
        val resolution = resolveLibrary(
            "lib-1.0.pom" to "do_not_remove: published-with-gradle-metadata",
            "lib-1.0.module" to """
                {
                  "formatVersion": "1.1",
                  "component": { "group": "org.example", "module": "lib", "version": "$escapingVersion" },
                  "variants": [
                    {
                      "name": "apiElements",
                      "attributes": { "org.gradle.category": "library", "org.gradle.usage": "java-api" },
                      "files": [ { "name": "lib-1.0.jar", "url": "lib-1.0.jar" } ]
                    }
                  ]
                }
            """.trimIndent(),
        )

        assertNothingReported(resolution)
    }

    @Test
    fun `test and optional dependencies in pom aren't checked`() = runDrTest {
        val resolution = resolveLibrary(
            "lib-1.0.pom" to pom(
                """
                <dependencies>
                  <dependency>
                    <groupId>org.example</groupId>
                    <artifactId>test-dep</artifactId>
                    <version>$escapingVersion</version>
                    <scope>test</scope>
                  </dependency>
                  <dependency>
                    <groupId>org.example</groupId>
                    <artifactId>optional-dep</artifactId>
                    <version>$escapingVersion</version>
                    <optional>true</optional>
                  </dependency>
                </dependencies>
                """
            ),
        )

        assertNothingReported(resolution)
    }

    @Test
    fun `unused managed dependency in pom isn't checked`() = runDrTest {
        val resolution = resolveLibrary(
            "lib-1.0.pom" to pom(
                """
                <dependencyManagement>
                  <dependencies>
                    <dependency>
                      <groupId>org.example</groupId>
                      <artifactId>managed</artifactId>
                      <version>$escapingVersion</version>
                    </dependency>
                  </dependencies>
                </dependencyManagement>
                """
            ),
        )

        assertNothingReported(resolution)
    }

    private val escapingVersion = "../../../outside"

    private val repositoryRoot get() = tmpDir / "repository"

    private fun pom(elements: String, artifactId: String = "lib", version: String = "1.0") = """
        <project>
          <modelVersion>4.0.0</modelVersion>
          <groupId>org.example</groupId>
          <artifactId>$artifactId</artifactId>
          <version>$version</version>
          $elements
        </project>
    """.trimIndent()

    /**
     * Returns the variant of the iOS target [nativeTarget]. Its `available-at` has the version [escapingVersion].
     */
    private fun iosVariant(name: String, nativeTarget: String) = """
        {
          "name": "${name}ApiElements-published",
          "attributes": { "artifactType": "org.jetbrains.kotlin.klib", "org.gradle.category": "library", "org.gradle.jvm.environment": "non-jvm", "org.gradle.usage": "kotlin-api", "org.jetbrains.kotlin.native.target": "$nativeTarget", "org.jetbrains.kotlin.platform.type": "native" },
          "available-at": { "url": "../../lib-${name.lowercase()}/1.0/lib-${name.lowercase()}-1.0.module", "group": "org.example", "module": "lib-${name.lowercase()}", "version": "$escapingVersion" }
        }
    """.trimIndent()

    private class Resolution(val root: DependencyNode, val requestedPaths: List<String>)

    /**
     * Writes the [files] of the libraries `org.example:*:1.0` to [repositoryRoot], and resolves the [root] library from it.
     * The [files] are file names paired with the content.
     * A file name starts with the artifact id of its library, for example, `lib-jvm-1.0.module`.
     */
    private suspend fun resolveLibrary(
        vararg files: Pair<String, String>,
        root: String = "org.example:lib:1.0",
        platforms: Set<ResolutionPlatform> = [ResolutionPlatform.JVM],
    ): Resolution {
        for (file in files) {
            val artifactId = file.first.substringBefore("-1.0")
            (repositoryRoot / "org/example/$artifactId/1.0" / file.first).createParentDirectories().writeText(file.second)
        }
        return resolveFromRepository(root, platforms)
    }

    /**
     * Resolves the [root] library for the [platforms] from [repositoryRoot] on a local HTTP server,
     * and downloads the files of the graph.
     */
    private suspend fun resolveFromRepository(
        root: String,
        platforms: Set<ResolutionPlatform> = [ResolutionPlatform.JVM],
    ): Resolution {
        val requestedPaths = ConcurrentLinkedQueue<String>()
        val serveFiles = serveRepositoryCopy(repositoryRoot)
        val handler = { exchange: HttpExchange ->
            requestedPaths.add(exchange.requestURI.rawPath)
            serveFiles(exchange)
        }
        return withRepository(handler) { repository ->
            val context = context(platform = platforms, repositories = [repository], cacheBuilder = cacheBuilder(tmpDir / "cache"))
            val rootNode = RootDependencyNodeWithContext(
                children = [root.toMavenNode(context)],
                templateContext = context,
            )
            doTest(rootNode, verifyMessages = false)
            Resolver().downloadDependencies(rootNode)
            Resolution(rootNode, requestedPaths.toList())
        }
    }

    /**
     * Asserts that DR reports the invalid [value], and requests no path that leads outside.
     */
    private fun assertInvalidValueReported(resolution: Resolution, value: String) {
        val messages = resolution.messages()
        assertTrue(
            messages.any { it.id == InvalidValueInMetadata.id && "'$value'" in it.message },
            "The value '$value' must be reported, but the messages are: ${messages.map { it.message }}",
        )
        assertTrue(resolution.requestedPaths.none { "outside" in it }, "Requested paths: ${resolution.requestedPaths}")
    }

    /**
     * Asserts that DR reports nothing, and requests no path that leads outside.
     */
    private fun assertNothingReported(resolution: Resolution) {
        resolution.root.verifyMessages()
        assertTrue(resolution.requestedPaths.none { "outside" in it }, "Requested paths: ${resolution.requestedPaths}")
    }

    private fun Resolution.messages(): List<Message> =
        root.distinctBfsSequence().flatMap { it.messages }.flatMap { it.withChildMessages() }.toList()

    private fun Message.withChildMessages(): Sequence<Message> =
        sequenceOf(this) + (this as? WithChildMessages)?.childMessages.orEmpty().asSequence().flatMap { it.withChildMessages() }
}
