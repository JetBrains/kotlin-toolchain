/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.native

import org.jetbrains.amper.CliReportingMavenResolver
import org.jetbrains.amper.cli.AmperVersion
import org.jetbrains.amper.core.AmperUserCacheRoot
import org.jetbrains.amper.dependency.resolution.MavenRepository
import org.jetbrains.amper.dependency.resolution.ResolutionPlatform
import org.jetbrains.amper.dependency.resolution.ResolutionScope
import org.jetbrains.amper.dependency.resolution.dependencyPaths
import org.jetbrains.amper.frontend.messages.renderMessage
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.problems.reporting.CollectingProblemReporter
import org.jetbrains.amper.problems.reporting.Level
import org.jetbrains.amper.test.Dirs
import org.jetbrains.amper.test.dr.toMavenCoordinates
import org.jetbrains.amper.test.runTestWithMdc
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.io.path.name
import kotlin.io.path.outputStream
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Tests the klib classpath filters on a real js classpath resolved from a Maven repository:
 * 'io.ktor:ktor-client-js:3.3.1' is an umbrella library whose own js artifact is an empty redirect
 * archive (see [redirectArtifact]), while the rest of the resolved classpath are regular klibs.
 */
class FilterKLibsTest {

    @Test
    fun `klib content is not inspected`() = runTestWithMdc {
        val valid = validKlib()
        val redirect = redirectArtifact()
        val brokenKlib = dir().resolve("broken.klib").apply {
            writeText("this is not a zip archive")
        }

        val libs = listOf(valid, redirect, brokenKlib).filterKLibs()

        assertEquals(listOf(valid, redirect, brokenKlib), libs)
    }

    @Test
    fun `jar and aar files are dropped`() {
        val jar = dir().resolve("library.jar").apply {
            writeZip("META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\n")
        }
        val aar = dir().resolve("library.aar").apply {
            writeZip("META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\n")
        }

        val libs = listOf(jar, aar).filterKLibs()

        assertEquals(emptyList(), libs)
    }

    @Test
    fun `file with unexpected extension is rejected`() {
        val unexpected = dir().resolve("library.txt").apply {
            writeText("unexpected")
        }

        assertFailsWith<IllegalStateException> {
            listOf(unexpected).filterKLibs()
        }
    }

    @Test
    fun `published klib with manifest entry is kept`() = runTestWithMdc {
        val valid = validKlib()

        val libs = listOf(valid).filterLoadableKLibs()

        assertEquals(listOf(valid), libs)
    }

    @Test
    fun `redirect artifact without klib manifest entry is dropped`() = runTestWithMdc {
        val redirect = redirectArtifact()

        val libs = listOf(redirect).filterLoadableKLibs()

        assertEquals(emptyList(), libs)
    }

    @Test
    fun `broken klib archive is dropped`() {
        val brokenKlib = dir().resolve("broken.klib").apply {
            writeText("this is not a zip archive")
        }

        val libs = listOf(brokenKlib).filterLoadableKLibs()

        assertEquals(emptyList(), libs)
    }

    @Test
    fun `mixed classpath keeps only loadable klibs`() = runTestWithMdc {
        val valid = validKlib()
        val redirect = redirectArtifact()
        val jar = dir().resolve("library.jar").apply {
            writeZip("META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\n")
        }

        val libs = listOf(valid, redirect, jar).filterLoadableKLibs()

        assertEquals(listOf(valid), libs)
    }

    @Test
    fun `resolved classpath drops only the redirect artifact`() = runTestWithMdc {
        val classpath = ktorJsClasspath()
        val redirect = redirectArtifact()

        val libs = classpath.filterLoadableKLibs()

        assertEquals(classpath.filterNot { it == redirect }, libs)
    }

    /**
     * The js compile classpath of the ktor client umbrella library, resolved from [MavenRepository.MavenCentral].
     */
    private suspend fun ktorJsClasspath(): List<Path> {
        val resolver = CliReportingMavenResolver(
            AmperUserCacheRoot(Dirs.userCacheRoot),
            IncrementalCache(
                stateRoot = Dirs.userCacheRoot.resolve("incremental.state"),
                codeVersion = AmperVersion.codeIdentifier,
            ),
        )
        val reporter = CollectingProblemReporter()
        val classpath = context(reporter) {
            resolver.resolve(
                coordinates = listOf("io.ktor:ktor-client-js:3.3.1".toMavenCoordinates()),
                repositories = listOf(MavenRepository.MavenCentral),
                scope = ResolutionScope.COMPILE,
                platform = ResolutionPlatform.JS,
                resolveSourceMoniker = "test",
            )
        }.root.dependencyPaths()

        val errors = reporter.problems.filter { it.level.atLeastAsSevereAs(Level.Error) }
        assertTrue(
            errors.isEmpty(),
            "Resolution of the ktor client umbrella library reported problems:\n" +
                    errors.joinToString("\n") { renderMessage(it) },
        )

        return classpath
    }

    /**
     * The js artifact of the ktor client umbrella library: an empty jar archive published under a '.klib'
     * name, which only carries the Gradle metadata redirect to the modules with the actual code.
     */
    private suspend fun redirectArtifact(): Path =
        ktorJsClasspath().single { it.name == "ktor-client-js-js-3.3.1.klib" }

    /**
     * A regular published klib from the same classpath, with the 'default/manifest' entry that the Kotlin
     * KLIB loader reads when opening a library.
     */
    private suspend fun validKlib(): Path =
        ktorJsClasspath().single { it.name == "ktor-client-core-js-3.3.1.klib" }

    private fun dir(): Path = createTempDirectory("filter-klibs-test")

    private fun Path.writeZip(vararg entries: Pair<String, String>) {
        ZipOutputStream(outputStream()).use { zip ->
            for (entry in entries) {
                zip.putNextEntry(ZipEntry(entry.first))
                zip.write(entry.second.toByteArray())
                zip.closeEntry()
            }
        }
    }
}
