/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.compose.resources

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.div
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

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

    /**
     * The order in which the files of a directory are listed depends on the file system, and the generated code must
     * not, so that the builds are reproducible.
     */
    @Test
    fun `actual collectors do not depend on the order in which the accessors are found`() {
        val commonAccessorsDir = fakeAccessorsDir("commonMain", "String1", "Drawable0", "String0", "String10", "String2")
        val jvmAccessorsDir = fakeAccessorsDir("jvmMain", "String0", "Font0")

        val collectors = generateActualCollectors(jvmAccessorsDir, commonAccessorsDir)

        assertEquals(
            expected = listOf(
                "_collectCommonMainDrawable0Resources",
                "_collectCommonMainString0Resources",
                "_collectCommonMainString10Resources",
                "_collectCommonMainString1Resources",
                "_collectCommonMainString2Resources",
                "_collectJvmMainString0Resources",
                "_collectJvmMainFont0Resources",
            ),
            actual = collectors.collectorFunctionCalls(),
        )
        assertEquals(collectors, generateActualCollectors(commonAccessorsDir, jvmAccessorsDir))
    }

    /**
     * Creates a directory with one accessors file per given chunk (e.g. `String0`) for the given [sourceSetName].
     * The files only contain what the collectors generation looks at, which is the name of the collector function.
     */
    private fun fakeAccessorsDir(sourceSetName: String, vararg chunkNames: String): Path {
        val accessorsDir = createTempDirectory(tempDir, "accessors-$sourceSetName")
        chunkNames.forEach { chunkName ->
            val collectorFunctionName = "_collect${sourceSetName.replaceFirstChar { it.uppercase() }}${chunkName}Resources"
            (accessorsDir / "$chunkName.$sourceSetName.kt").writeText("internal fun $collectorFunctionName(map: Any) {}")
        }
        return accessorsDir
    }

    /**
     * Returns the names of the collector functions that this code of the collectors calls, in order.
     */
    private fun String.collectorFunctionCalls(): List<String> =
        Regex("""^\s+(_collect\w+)\(map\)$""", RegexOption.MULTILINE).findAll(this).map { it.groupValues[1] }.toList()

    private fun generateActualCollectors(vararg accessorDirectories: Path): String {
        val outputDir = createTempDirectory(tempDir, "actualCollectors")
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
