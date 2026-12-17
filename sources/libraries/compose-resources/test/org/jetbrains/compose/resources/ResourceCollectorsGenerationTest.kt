/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.compose.resources

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.test.Test

internal class ResourceCollectorsGenerationTest : ResourcesGenerationTestBase() {

    @Test
    fun `generates expect collectors`() {
        val outputDir = (tempDir / "expectCollectors").createDirectories()

        generateExpectResourceCollectors(
            packageName = TEST_PACKAGE,
            makeAccessorsPublic = false,
            outputSourceDirectory = outputDir,
            resClassName = "Res",
        )

        assertGeneratedCodeEquals(
            expected = """
                package com.example.gen

                import kotlin.String
                import kotlin.collections.Map
                import org.jetbrains.compose.resources.DrawableResource
                import org.jetbrains.compose.resources.FontResource
                import org.jetbrains.compose.resources.PluralStringResource
                import org.jetbrains.compose.resources.StringArrayResource
                import org.jetbrains.compose.resources.StringResource

                internal expect val Res.allDrawableResources: Map<String, DrawableResource>

                internal expect val Res.allStringResources: Map<String, StringResource>

                internal expect val Res.allStringArrayResources: Map<String, StringArrayResource>

                internal expect val Res.allPluralStringResources: Map<String, PluralStringResource>

                internal expect val Res.allFontResources: Map<String, FontResource>
            """.trimIndent(),
            actual = outputDir.readKotlinFiles().getValue("ExpectResourceCollectors.kt"),
        )
    }

    @Test
    fun `generates actual collectors calling the collector functions of the accessors`() {
        stringsFile("values", "hello" to "Hello")
        resourceFile("drawable/icon.png")
        val accessorsDir = generateAccessorsDir()

        assertGeneratedCodeEquals(
            expected = """
                @file:OptIn(org.jetbrains.compose.resources.InternalResourceApi::class)

                package com.example.gen

                import kotlin.OptIn
                import kotlin.String
                import kotlin.collections.Map
                import org.jetbrains.compose.resources.DrawableResource
                import org.jetbrains.compose.resources.FontResource
                import org.jetbrains.compose.resources.PluralStringResource
                import org.jetbrains.compose.resources.StringArrayResource
                import org.jetbrains.compose.resources.StringResource

                internal actual val Res.allDrawableResources: Map<String, DrawableResource> by lazy {
                  val map = mutableMapOf<String, DrawableResource>()
                  _collectCommonMainDrawable0Resources(map)
                  return@lazy map
                }

                internal actual val Res.allStringResources: Map<String, StringResource> by lazy {
                  val map = mutableMapOf<String, StringResource>()
                  _collectCommonMainString0Resources(map)
                  return@lazy map
                }

                internal actual val Res.allStringArrayResources: Map<String, StringArrayResource> by lazy {
                  val map = mutableMapOf<String, StringArrayResource>()
                  return@lazy map
                }

                internal actual val Res.allPluralStringResources: Map<String, PluralStringResource> by lazy {
                  val map = mutableMapOf<String, PluralStringResource>()
                  return@lazy map
                }

                internal actual val Res.allFontResources: Map<String, FontResource> by lazy {
                  val map = mutableMapOf<String, FontResource>()
                  return@lazy map
                }
            """.trimIndent(),
            actual = generateActualCollectors(accessorsDir),
        )
    }

    private fun generateActualCollectors(vararg accessorDirectories: Path): String {
        val outputDir = (tempDir / "actualCollectors").createDirectories()
        generateActualResourceCollectors(
            packageName = TEST_PACKAGE,
            makeAccessorsPublic = false,
            useActualModifier = true,
            accessorDirectories = accessorDirectories.toList(),
            outputSourceDirectory = outputDir,
        )
        return outputDir.readKotlinFiles().getValue("ActualResourceCollectors.kt")
    }
}
