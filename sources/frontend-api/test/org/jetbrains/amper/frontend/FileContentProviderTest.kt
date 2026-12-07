/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNull

internal class FileContentProviderTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `fromDisk provider returns the content of an existing file`() {
        val file = tempDir.resolve("existing.yaml")
        file.writeText("module: template\n")

        assertEquals("module: template\n", FileContentProvider.FromDisk.getContent(file))
    }

    @Test
    fun `fromDisk provider returns null for a missing file`() {
        assertNull(FileContentProvider.FromDisk.getContent(tempDir.resolve("missing.yaml")))
    }

    @Test
    fun `fromDisk provider returns null for a directory`() {
        assertNull(FileContentProvider.FromDisk.getContent(tempDir))
    }

    @Test
    fun `fromDisk provider returns null for an unreadable file`() {
        val file = tempDir.resolve("secret.yaml")
        file.writeText("module: template\n")

        val setUnreadable = file.toFile().setReadable(false)
        assumeTrue(setUnreadable, "File system doesn't support marking a file as unreadable")
        val readingRestricted = try {
            val _ = file.readText()
            false
        } catch (_: IOException) {
            true
        }
        assumeTrue(readingRestricted, "Setting readable to false didn't restrict reading the file")
        try {
            assertNull(FileContentProvider.FromDisk.getContent(file))
        } finally {
            file.toFile().setReadable(true)
        }
    }

    @Test
    fun `custom provider can override the content`() {
        val provider = FileContentProvider { "provided: content\n" }

        assertEquals("provided: content\n", provider.getContent(tempDir))
    }
}
