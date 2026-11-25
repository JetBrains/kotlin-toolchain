/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.core.downloader

import kotlinx.coroutines.runBlocking
import org.jetbrains.amper.core.AmperUserCacheRoot
import org.jetbrains.amper.core.archiveMetadataFile
import org.jetbrains.amper.core.readArchiveMetadata
import org.jetbrains.amper.core.writeArchiveMetadata
import org.jetbrains.amper.events.sink.NoopEventSink
import org.jetbrains.amper.stdlib.hashing.sha256
import org.jetbrains.amper.stdlib.hashing.sha256String
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import kotlin.io.path.createDirectories
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class DownloaderTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `cache hit creates a missing archive metadata file`() = runBlocking {
        val cacheRoot = AmperUserCacheRoot(tempDir)
        val url = "https://example.com/lib.zip"
        val target = Downloader.getTargetFile(cacheRoot, url)
        target.writeText("cached archive")

        with(NoopEventSink) {
            Downloader.downloadFileToCacheLocation(url, cacheRoot)
        }

        val metadata = target.readArchiveMetadata()
        assertNotNull(metadata)
        assertEquals(target.fileSize(), metadata.size)
        assertEquals(target.sha256().sha256String(), metadata.sha256)
    }

    @Test
    fun `cache hit keeps an existing archive metadata file`() = runBlocking {
        val cacheRoot = AmperUserCacheRoot(tempDir)
        val url = "https://example.com/lib.zip"
        val target = Downloader.getTargetFile(cacheRoot, url)
        target.writeText("cached archive")
        target.writeArchiveMetadata()
        target.archiveMetadataFile.setLastModifiedTime(FileTime.from(Instant.EPOCH))

        with(NoopEventSink) {
            Downloader.downloadFileToCacheLocation(url, cacheRoot)
        }

        assertEquals(FileTime.from(Instant.EPOCH), target.archiveMetadataFile.getLastModifiedTime())
    }

    @Test
    fun `cache hit rewrites a metadata file of an older archive`() = runBlocking {
        val cacheRoot = AmperUserCacheRoot(tempDir)
        val url = "https://example.com/lib.zip"
        val target = Downloader.getTargetFile(cacheRoot, url)
        target.writeText("cached archive")
        target.writeArchiveMetadata()

        // the archive was replaced without updating the metadata file
        target.writeText("cached archive with a different size")

        with(NoopEventSink) {
            Downloader.downloadFileToCacheLocation(url, cacheRoot)
        }

        val metadata = target.readArchiveMetadata()
        assertNotNull(metadata)
        assertEquals(target.fileSize(), metadata.size)
        assertEquals(target.sha256().sha256String(), metadata.sha256)
    }

    @Test
    fun `cache hit does not fail on a broken metadata file`() = runBlocking {
        val cacheRoot = AmperUserCacheRoot(tempDir)
        val url = "https://example.com/lib.zip"
        val target = Downloader.getTargetFile(cacheRoot, url)
        target.writeText("cached archive")

        // a directory in place of the metadata file makes it unreadable and unwritable
        target.archiveMetadataFile.createDirectories()

        with(NoopEventSink) {
            assertEquals(target, Downloader.downloadFileToCacheLocation(url, cacheRoot))
        }
    }
}
