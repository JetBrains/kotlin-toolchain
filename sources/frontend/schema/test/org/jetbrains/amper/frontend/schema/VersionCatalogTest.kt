/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.schema

import org.jetbrains.amper.frontend.FileContentProvider
import org.jetbrains.amper.frontend.api.FileWithRangeTraceImpl
import org.jetbrains.amper.frontend.catalogs.parseGradleVersionCatalog
import org.jetbrains.amper.frontend.helpers.FrontendTestCaseBase
import org.jetbrains.amper.frontend.helpers.aomTest
import org.jetbrains.amper.frontend.helpers.diagnosticsTest
import org.jetbrains.amper.problems.reporting.CollectingProblemReporter
import org.jetbrains.amper.problems.reporting.FileWithRangeBuildProblemSource
import org.jetbrains.amper.problems.reporting.Position
import org.junit.jupiter.api.Tag
import kotlin.io.path.Path
import kotlin.io.path.div
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("gold-file")
internal class VersionCatalogTest : FrontendTestCaseBase(Path("testResources") / "catalogs") {

    @Test
    fun `check build in compose catalog versions`() {
        aomTest("built-in-catalogue")
    }

    @Test
    fun `check failure with absent catalog key`() {
        diagnosticsTest("no-catalog-value")
    }

    @Test
    fun `check simple gradle catalog`() {
        aomTest("simple-gradle-version-catalog") {
            val catalogFile = base / "simple-gradle-version-catalog.toml"
            projectVersionsCatalog = parseGradleVersionCatalog(catalogFile, FileContentProvider.FromDisk)
        }
    }

    @Test
    fun `check desugaring library from version catalog`() {
        aomTest("desugaring-catalog-library") {
            val catalogFile = base / "desugaring-catalog.toml"
            projectVersionsCatalog = parseGradleVersionCatalog(catalogFile, FileContentProvider.FromDisk)
        }
    }

    @Test
    fun `check desugaring library from version catalog without version`() {
        aomTest("desugaring-catalog-library-no-version") {
            val catalogFile = base / "desugaring-catalog.toml"
            projectVersionsCatalog = parseGradleVersionCatalog(catalogFile, FileContentProvider.FromDisk)
        }
    }

    @Test
    fun `check quoted catalog keys are read as single keys`() {
        val catalogFile = base / "quoted-keys-catalog.toml"
        val catalog = assertNotNull(parseGradleVersionCatalog(catalogFile, FileContentProvider.FromDisk))
        val entries = catalog.entries

        val spaceKey = assertNotNull(entries["libs.my lib"])
        assertEquals("org.my-company:my-lib:1.4", spaceKey.value)

        val dotKey = assertNotNull(entries["libs.my.lib"])
        assertEquals("org.my-company:my-lib-2:1.0", dotKey.value)

        val spaceKeyTrace = assertIs<FileWithRangeTraceImpl>(spaceKey.trace)
        assertEquals(4, spaceKeyTrace.range.start.line)
        val dotKeyTrace = assertIs<FileWithRangeTraceImpl>(dotKey.trace)
        assertEquals(5, dotKeyTrace.range.start.line)
    }

    @Test
    fun `check catalog entry traces cover the whole key tokens`() {
        val catalogFile = base / "key-traces-catalog.toml"
        val catalog = assertNotNull(parseGradleVersionCatalog(catalogFile, FileContentProvider.FromDisk))
        val entries = catalog.entries

        val bareKey = assertNotNull(entries["libs.bare.lib"])
        val bareKeyTrace = assertIs<FileWithRangeTraceImpl>(bareKey.trace)
        assertEquals(Position(1, 0), bareKeyTrace.range.start)
        assertEquals(Position(1, 8), bareKeyTrace.range.end)

        val quotedKey = assertNotNull(entries["libs.quoted lib"])
        val quotedKeyTrace = assertIs<FileWithRangeTraceImpl>(quotedKey.trace)
        assertEquals(Position(2, 0), quotedKeyTrace.range.start)
        assertEquals(Position(2, 12), quotedKeyTrace.range.end)
    }

    @Test
    fun `check a catalog with a leading BOM is read`() {
        val catalogFile = base / "bom-catalog.toml"
        val catalogReporter = CollectingProblemReporter()
        val catalog = assertNotNull(parseGradleVersionCatalog(catalogFile, FileContentProvider.FromDisk, catalogReporter))
        // tomlj doesn't accept a leading BOM, so it should be stripped before parsing
        assertEquals("org.example:lib:1.0", catalog.entries.getValue("libs.lib").value)
        assertTrue(catalogReporter.problems.isEmpty(), "Expected no problems, but got: ${catalogReporter.problems}")
    }

    @Test
    fun `check module can reference a library with a quoted dotted key`() {
        aomTest("quoted-keys-catalog") {
            val catalogFile = base / "quoted-keys-catalog.toml"
            projectVersionsCatalog = parseGradleVersionCatalog(catalogFile, FileContentProvider.FromDisk)
        }
    }

    @Test
    fun `check dotted library declarations are read and nested aliases are ignored`() {
        val catalogFile = base / "dotted-keys-catalog.toml"
        val catalog = assertNotNull(parseGradleVersionCatalog(catalogFile, FileContentProvider.FromDisk))
        val entries = catalog.entries

        val dotted = assertNotNull(entries["libs.dotted"])
        assertEquals("org.example:dotted-lib:1.2.3", dotted.value)

        val noVersion = assertNotNull(entries["libs.no.version"])
        assertEquals("org.example:no-version", noVersion.value)

        val refStyle = assertNotNull(entries["libs.ref.style"])
        assertEquals("org.example:ref-style:2.0", refStyle.value)

        val headerStyle = assertNotNull(entries["libs.header.style"])
        assertEquals("org.example:header-style", headerStyle.value)

        val dottedTrace = assertIs<FileWithRangeTraceImpl>(dotted.trace)
        assertEquals(4, dottedTrace.range.start.line)

        assertNull(entries["libs.kotlin.coroutines"])
        assertNull(entries["libs.kotlin"])

        assertEquals(4, entries.size)
    }

    @Test
    fun `check malformed catalog errors are reported and valid entries are still read`() {
        val catalogReporter = CollectingProblemReporter()
        diagnosticsTest(
            "malformed-catalog",
            adjustCtx = {
                projectVersionsCatalog = parseGradleVersionCatalog(
                    base / "malformed-catalog.toml",
                    FileContentProvider.FromDisk,
                    catalogReporter,
                )
            },
        ) {
            // The valid entry is still read despite the error, so the module resolves
            val problem = assertNotNull(catalogReporter.problems.single())
            assertEquals(
                "Error in the project library catalog file: Unexpected end of line, expected \" or a character",
                problem.message,
            )
            // The position of the error: the end of the unterminated string line (line 3, 1-based)
            val source = assertIs<FileWithRangeBuildProblemSource>(problem.source)
            assertEquals(2, source.range.start.line)
            assertEquals(23, source.range.start.column)
        }
    }
}
