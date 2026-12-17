/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class UpdateKtorCatalogTest {
    @Test
    fun `parses ktor library aliases and ignores other groups`() {
        val catalog = """
            [versions]
            ktor = "3.6.2"

            [libraries]
            bom = {group = "io.ktor", name = "ktor-bom", version.ref = "ktor" }
            client-auth = {group = "io.ktor", name = "ktor-client-auth", version.ref = "ktor" }
            other-library = {group = "example", name = "library", version = "1.0" }

            [plugins]
            ktor = { id = "io.ktor.plugin", version.ref = "ktor" }
        """.trimIndent()

        assertEquals(
            listOf(
                KtorCatalogLibrary(key = "ktor.bom", artifact = "ktor-bom"),
                KtorCatalogLibrary(key = "ktor.client.auth", artifact = "ktor-client-auth"),
            ),
            parseKtorCatalogLibraries(catalog),
        )
    }

    @Test
    fun `reads existing keys and the latest version guard from the generated region`() {
        val region = """
            put("ktor.bom", library("io.ktor:ktor-bom", ktorVersion))
            if (ComparableVersion(ktorVersion.value) >= ComparableVersion("3.10.0")) {
                put("ktor.server.new", library("io.ktor:ktor-server-new", ktorVersion))
            }
            if (ComparableVersion(ktorVersion.value) >= ComparableVersion("3.9.1")) {
                put("ktor.client.new", library("io.ktor:ktor-client-new", ktorVersion))
            }
        """.trimIndent()

        assertEquals(setOf("ktor.bom", "ktor.server.new", "ktor.client.new"), ktorCatalogKeys(region))
        assertEquals("3.10.0", latestKtorGuardVersion(region))
        assertEquals("3.0.0", latestKtorGuardVersion("put(\"ktor.bom\", library(\"io.ktor:ktor-bom\", ktorVersion))"))
    }

    @Test
    fun `fetches only catalogs newer than the latest guard up to the target version`() {
        assertEquals(listOf("3.6.2"), ktorCatalogVersionsToFetch(latestGuardVersion = "3.6.0", targetVersion = "3.6.2"))
        assertEquals(
            listOf("3.7.0", "3.8.0", "3.8.1"),
            ktorCatalogVersionsToFetch(latestGuardVersion = "3.6.0", targetVersion = "3.8.1"),
        )
        assertEquals(listOf("3.7.0"), ktorCatalogVersionsToFetch(latestGuardVersion = "3.6.2", targetVersion = "3.7.0"))
        assertEquals(emptyList(), ktorCatalogVersionsToFetch(latestGuardVersion = "3.6.2", targetVersion = "3.6.2"))
        assertEquals(emptyList(), ktorCatalogVersionsToFetch(latestGuardVersion = "3.6.0", targetVersion = "3.5.0"))
    }

    @Test
    fun `requires a latest guard with a published catalog to compare with`() {
        assertFailsWith<IllegalStateException> {
            ktorCatalogVersionsToFetch(latestGuardVersion = "3.0.0", targetVersion = "3.3.0")
        }
    }

    @Test
    fun `assigns each new library to the oldest fetched catalog containing it`() {
        val bom = KtorCatalogLibrary(key = "ktor.bom", artifact = "ktor-bom")
        val pruned = KtorCatalogLibrary(key = "ktor.http", artifact = "ktor-http")
        val clientNew = KtorCatalogLibrary(key = "ktor.client.new", artifact = "ktor-client-new")
        val serverNew = KtorCatalogLibrary(key = "ktor.server.new", artifact = "ktor-server-new")

        assertEquals(
            listOf("3.7.0" to listOf(clientNew), "3.8.1" to listOf(serverNew)),
            newKtorLibrariesByVersion(
                existingKeys = setOf("ktor.bom"),
                baselineCatalog = listOf(bom, pruned),
                catalogs = listOf(
                    "3.7.0" to listOf(bom, pruned, clientNew),
                    "3.8.0" to listOf(bom, pruned, clientNew),
                    "3.8.1" to listOf(bom, pruned, clientNew, serverNew),
                ),
            ),
        )
    }

    @Test
    fun `renders a version guard block per introduction version`() {
        assertEquals(
            listOf(
                "    if (ComparableVersion(ktorVersion.value) >= ComparableVersion(\"3.7.0\")) {",
                "        put(\"ktor.client.a\", library(\"io.ktor:ktor-client-a\", ktorVersion))",
                "        put(\"ktor.client.b\", library(\"io.ktor:ktor-client-b\", ktorVersion))",
                "    }",
                "    if (ComparableVersion(ktorVersion.value) >= ComparableVersion(\"3.8.0\")) {",
                "        put(\"ktor.server.new\", library(\"io.ktor:ktor-server-new\", ktorVersion))",
                "    }",
            ).joinToString("\n"),
            renderKtorGuardBlocks(
                listOf(
                    "3.7.0" to listOf(
                        KtorCatalogLibrary(key = "ktor.client.b", artifact = "ktor-client-b"),
                        KtorCatalogLibrary(key = "ktor.client.a", artifact = "ktor-client-a"),
                    ),
                    "3.8.0" to listOf(KtorCatalogLibrary(key = "ktor.server.new", artifact = "ktor-server-new")),
                ),
            ),
        )
    }

    @Test
    fun `appends to the end of the marked generated region without touching existing entries`() {
        val source = """
            before
                // BEGIN GENERATED KTOR CATALOG
                existing
                // END GENERATED KTOR CATALOG
            after
        """.trimIndent()

        assertEquals("\n    existing\n", generatedKtorCatalogRegion(source))
        assertEquals(
            """
                before
                    // BEGIN GENERATED KTOR CATALOG
                    existing
                    new
                    // END GENERATED KTOR CATALOG
                after
            """.trimIndent(),
            appendToGeneratedKtorCatalogRegion(source, "    new"),
        )
    }

    @Test
    fun `requires generated region markers`() {
        assertFailsWith<IllegalStateException> {
            generatedKtorCatalogRegion("no markers")
        }
        assertFailsWith<IllegalStateException> {
            appendToGeneratedKtorCatalogRegion("no markers", "generated")
        }
    }
}