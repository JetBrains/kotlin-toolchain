/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.core.extract

import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinNT
import kotlinx.coroutines.runBlocking
import org.jetbrains.amper.core.AmperUserCacheRoot
import org.jetbrains.amper.core.archiveMetadataFile
import org.jetbrains.amper.core.writeArchiveMetadata
import org.jetbrains.amper.system.info.OsFamily
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.div
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.outputStream
import kotlin.io.path.readText
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ExtractTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `archive replaced at the same path is extracted again`() = runBlocking {
        val archive = tempDir / "lib.aar"
        val target = tempDir / "lib"

        archive.writeZipWithClassesJar("old")
        extractFileToLocation(archive, target)
        assertEquals("old", (target / "classes.jar").readText())

        archive.writeZipWithClassesJar("new content")
        extractFileToLocation(archive, target)
        assertEquals("new content", (target / "classes.jar").readText())
    }

    @Test
    fun `archive replaced with the same size is extracted again`() = runBlocking {
        val archive = tempDir / "lib.aar"
        val target = tempDir / "lib"

        archive.writeZipWithClassesJar("old")
        extractFileToLocation(archive, target)
        assertEquals("old", (target / "classes.jar").readText())
        val size = archive.fileSize()

        archive.writeZipWithClassesJar("new")
        assertEquals(size, archive.fileSize(), "the test needs a replacement of the same size")
        extractFileToLocation(archive, target)
        assertEquals("new", (target / "classes.jar").readText())
    }

    @Test
    fun `archive mtime change does not re-extract`() = runBlocking {
        val archive = tempDir / "lib.aar"
        val target = tempDir / "lib"

        archive.writeZipWithClassesJar("content")
        extractFileToLocation(archive, target)

        val extractionTime = FileTime.from(Instant.EPOCH)
        (target / "classes.jar").setLastModifiedTime(extractionTime)

        // the downloader refreshes the archive mtime on every cache hit
        archive.setLastModifiedTime(FileTime.from(Instant.now()))

        extractFileToLocation(archive, target)

        assertEquals(extractionTime, (target / "classes.jar").getLastModifiedTime())
    }

    @Test
    fun `metadata file change triggers re-extraction`() = runBlocking {
        val archive = tempDir / "lib.aar"
        val target = tempDir / "lib"

        archive.writeZipWithClassesJar("content")
        archive.writeArchiveMetadata()
        extractFileToLocation(archive, target)

        val extractionTime = FileTime.from(Instant.EPOCH)
        (target / "classes.jar").setLastModifiedTime(extractionTime)

        // the size matches the archive, so the metadata is trusted, but the hash is wrong
        archive.archiveMetadataFile.writeText("size:${archive.fileSize()}\nsha256:00")

        extractFileToLocation(archive, target)

        assertNotEquals(extractionTime, (target / "classes.jar").getLastModifiedTime())
    }

    @Test
    fun `stale metadata file does not prevent re-extraction`() = runBlocking {
        val archive = tempDir / "lib.aar"
        val target = tempDir / "lib"

        archive.writeZipWithClassesJar("old")
        archive.writeArchiveMetadata()
        extractFileToLocation(archive, target)
        assertEquals("old", (target / "classes.jar").readText())

        // the archive is replaced the way a build that doesn't know about the metadata file does it
        archive.writeZipWithClassesJar("new content, different size")

        extractFileToLocation(archive, target)
        assertEquals("new content, different size", (target / "classes.jar").readText())
    }

    @Test
    fun `tool archive replaced at the same path is extracted again in the cache`() = runBlocking {
        val cacheRoot = AmperUserCacheRoot(tempDir)
        val archive = tempDir / "jdk.zip"

        archive.writeZipWithClassesJar("old")
        archive.writeArchiveMetadata()
        val extracted = extractFileToCacheLocation(archive, cacheRoot)
        assertEquals("old", (extracted / "classes.jar").readText())

        // the downloader rewrites the archive and its metadata file when the content behind the URL changes
        archive.writeZipWithClassesJar("new classes, different size")
        archive.writeArchiveMetadata()
        val extractedAgain = extractFileToCacheLocation(archive, cacheRoot)

        assertEquals(extracted, extractedAgain)
        assertEquals("new classes, different size", (extractedAgain / "classes.jar").readText())
    }

    @Test
    fun `cache extraction writes the target and the flag into the extract cache`() = runBlocking {
        val cacheRoot = AmperUserCacheRoot(tempDir)
        val archive = tempDir / "jdk.zip"

        archive.writeZipWithClassesJar("content")
        val extracted = extractFileToCacheLocation(archive, cacheRoot)

        assertEquals(cacheRoot.extractCache, extracted.parent)
        assertTrue(
            extracted.name.startsWith("jdk.zip.") && extracted.name.endsWith(".d"),
            "unexpected extract directory name: ${extracted.name}",
        )
        assertTrue(
            extracted.resolveSibling("${extracted.name}.flag").isRegularFile(),
            "the flag file is missing next to the extract directory",
        )
    }

    @Test
    fun `re-extraction fails with a clear error when the old files are in use`() = runBlocking {
        // only Windows refuses to delete the files that another process holds open
        assumeTrue(OsFamily.current == OsFamily.Windows)

        val archive = tempDir / "lib.aar"
        val target = tempDir / "lib"

        archive.writeZipWithClassesJar("old")
        extractFileToLocation(archive, target)

        archive.writeZipWithClassesJar("new content, different size")

        // the handle has no FILE_SHARE_DELETE, so the file can't be deleted while it is open.
        // a running JVM holds the files of its runtime image the same way
        val handle = Kernel32.INSTANCE.CreateFile(
            "${target / "classes.jar"}",
            WinNT.GENERIC_READ,
            WinNT.FILE_SHARE_READ,
            null,
            WinNT.OPEN_EXISTING,
            0,
            null,
        )
        assertNotEquals(WinNT.INVALID_HANDLE_VALUE, handle)

        try {
            val error = assertFailsWith<DirectoryInUseException> { extractFileToLocation(archive, target) }
            assertTrue(
                "classes.jar" in (error.message ?: ""),
                "The error message must name the file in use, but was: ${error.message}",
            )
        } finally {
            Kernel32.INSTANCE.CloseHandle(handle)
        }

        extractFileToLocation(archive, target)
        assertEquals("new content, different size", (target / "classes.jar").readText())
    }

    private fun Path.writeZipWithClassesJar(content: String) {
        ZipOutputStream(outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("classes.jar"))
            zip.write(content.toByteArray())
            zip.closeEntry()
        }
    }
}
