/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.compose.resources

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.fail

/**
 * The `@ResourceContentHash` annotation lets Compose Hot Reload find out which resources changed in reloaded accessors.
 */
internal class ResourceContentHashGenerationTest : ResourcesGenerationTestBase() {

    @Test
    fun `does not annotate accessors with the content hash when not requested`() {
        stringsFile("values", "hello" to "Hello")
        resourceFile("drawable/icon.png")

        val accessors = generateAccessors(generateResourceContentHashAnnotation = false)

        accessors.values.forEach { assertFalse("ResourceContentHash" in it, "Unexpected content hash in:\n$it") }
    }

    @Test
    fun `annotates the delegates of the accessors with the content hash when requested`() {
        resourceFile("drawable/icon.png", content = "icon")

        val accessors = generateAccessors(generateResourceContentHashAnnotation = true)
        val drawableAccessors = accessors.getValue("Drawable0.commonMain.kt")

        assertContains(drawableAccessors, "import org.jetbrains.compose.resources.ResourceContentHash")
        assertContains(
            drawableAccessors,
            "@delegate:ResourceContentHash(4_150_266)\ninternal val Res.drawable.icon: DrawableResource by lazy {",
        )
        assertEquals("icon".encodeToByteArray().contentHashCode(), drawableAccessors.contentHashOf("icon"))
    }

    @Test
    fun `content hash of a file resource changes with the content of any of its qualified files`() {
        resourceFile("drawable/icon.png", content = "icon")
        resourceFile("drawable-dark/icon.png", content = "dark icon")
        resourceFile("drawable/other.png", content = "other")
        val initialHashes = generateDrawableAccessorsWithHashes()

        resourceFile("drawable-dark/icon.png", content = "darker icon")
        val newHashes = generateDrawableAccessorsWithHashes()

        assertNotEquals(initialHashes.contentHashOf("icon"), newHashes.contentHashOf("icon"))
        assertEquals(initialHashes.contentHashOf("other"), newHashes.contentHashOf("other"))
    }

    @Test
    fun `content hash of a value resource only changes with its own value`() {
        stringsFile("values", "hello" to "Hello", "bye" to "Bye")
        val initialHashes = generateStringAccessorsWithHashes()

        // the new value changes the place of the other values in the converted file, but not their hashes
        stringsFile("values", "a_new_one" to "New", "hello" to "Hello", "bye" to "Goodbye")
        val newHashes = generateStringAccessorsWithHashes()

        assertNotEquals(initialHashes.contentHashOf("bye"), newHashes.contentHashOf("bye"))
        assertEquals(initialHashes.contentHashOf("hello"), newHashes.contentHashOf("hello"))
    }

    private fun generateDrawableAccessorsWithHashes(): String =
        generateAccessors(generateResourceContentHashAnnotation = true).getValue("Drawable0.commonMain.kt")

    private fun generateStringAccessorsWithHashes(): String =
        generateAccessors(generateResourceContentHashAnnotation = true).getValue("String0.commonMain.kt")

    /**
     * Returns the content hash that annotates the accessor of the given [resourceName] in this accessors code.
     */
    private fun String.contentHashOf(resourceName: String): Int {
        val annotatedAccessor = Regex("""@delegate:ResourceContentHash\((-?[\d_]+)\)\n\w+ val Res\.\w+\.$resourceName:""")
        val match = annotatedAccessor.find(this) ?: fail("No content hash for the '$resourceName' accessor in:\n$this")
        return match.groupValues[1].replace("_", "").toInt()
    }
}
