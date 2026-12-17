/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.compose.resources

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.div
import kotlin.io.path.extension
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.walk
import kotlin.io.path.writeText
import kotlin.test.assertEquals

internal const val TEST_PACKAGE = "com.example.gen"
internal const val TEST_PACKAGING_DIR = "composeResources/com.example.gen/"

/**
 * Asserts that the [actual] generated code is the [expected] one, regardless of the trailing whitespace that the code
 * generator leaves at the end of some lines.
 */
internal fun assertGeneratedCodeEquals(expected: String, actual: String) {
    assertEquals(expected.withoutTrailingWhitespace(), actual.withoutTrailingWhitespace())
}

private fun String.withoutTrailingWhitespace(): String = lines().joinToString("\n") { it.trimEnd() }.trimEnd()

/**
 * Base class for the tests that run the code generation steps on the Compose resources of a single source set.
 */
internal abstract class ResourcesGenerationTestBase {

    @TempDir
    lateinit var tempDir: Path

    /**
     * The user resources directory (e.g. `composeResources/`).
     */
    protected val resourcesDir: Path get() = tempDir / "composeResources"

    /**
     * Creates the resource file at the given [relativePath] in the [resourcesDir] with the given [content].
     */
    protected fun resourceFile(relativePath: String, content: String = "content of $relativePath") {
        (resourcesDir / relativePath).createParentDirectories().writeText(content)
    }

    /**
     * Creates a `strings.xml` file declaring the given [strings] (name to value) in the given [valuesDirName].
     */
    protected fun stringsFile(valuesDirName: String, vararg strings: Pair<String, String>) {
        val declarations = strings.joinToString("\n") { [name, value] -> """    <string name="$name">$value</string>""" }
        resourceFile("$valuesDirName/strings.xml", "<resources>\n$declarations\n</resources>\n")
    }

    /**
     * Runs the [prepareResources] and [generateResourceAccessors] steps on the [resourcesDir] as the resources of the
     * given [sourceSetName], and returns the directory with the generated accessors.
     *
     * Each call generates the accessors from scratch into a new directory.
     */
    protected fun generateAccessorsDir(
        sourceSetName: String = "commonMain",
        resClassName: String = "Res",
        generateResourceContentHashAnnotation: Boolean = false,
    ): Path {
        val preparedDir = createTempDirectory(tempDir, "prepared-$sourceSetName")
        val accessorsDir = createTempDirectory(tempDir, "accessors-$sourceSetName")
        prepareResources(
            qualifier = sourceSetName,
            originalResourcesDir = resourcesDir,
            outputDirectory = preparedDir,
        )
        generateResourceAccessors(
            packageName = TEST_PACKAGE,
            qualifier = sourceSetName,
            packagingDir = TEST_PACKAGING_DIR,
            makeAccessorsPublic = false,
            generateResourceContentHashAnnotation = generateResourceContentHashAnnotation,
            preparedResourcesDirectory = preparedDir,
            outputSourceDirectory = accessorsDir,
            resClassName = resClassName,
        )
        return accessorsDir
    }

    /**
     * Runs the [prepareResources] and [generateResourceAccessors] steps on the [resourcesDir], and returns the
     * contents of the generated accessor files by file name.
     */
    protected fun generateAccessors(
        sourceSetName: String = "commonMain",
        resClassName: String = "Res",
        generateResourceContentHashAnnotation: Boolean = false,
    ): Map<String, String> =
        generateAccessorsDir(sourceSetName, resClassName, generateResourceContentHashAnnotation).readKotlinFiles()

    /**
     * Returns the contents of the Kotlin files of this directory (at any depth) by file name.
     */
    protected fun Path.readKotlinFiles(): Map<String, String> = walk()
        .filter { it.extension == "kt" }
        .associate { it.name to it.readText() }
        .toSortedMap()
}
