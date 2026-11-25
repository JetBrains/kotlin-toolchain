/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.core

import org.jetbrains.amper.stdlib.hashing.sha256
import org.jetbrains.amper.stdlib.hashing.sha256String
import java.io.IOException
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.Path
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.moveTo
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * The size and the SHA-256 hash of an archive, as its metadata file records them.
 */
data class ArchiveMetadata(
    val size: Long,
    val sha256: String,
)

/**
 * The metadata file of this archive: the file named `<archive>.meta` in the same directory.
 *
 * Whoever writes or replaces an archive also writes this file, so the readers don't have to hash
 * the archive content on every check.
 */
val Path.archiveMetadataFile: Path
    get() = resolveSibling("$fileName.meta")

/**
 * Computes the size and the SHA-256 hash of this archive and writes them into its [archiveMetadataFile].
 * The write operation is atomic, so a concurrent reader sees the old or the new content of the file.
 *
 * After you write or replace an archive, call this function.
 */
fun Path.writeArchiveMetadata() {
    val content = "size:${fileSize()}\nsha256:${sha256().sha256String()}\n"
    val tempFile = createTempFile(
        prefix = "${archiveMetadataFile.fileName}-",
        suffix = ".tmp",
        directory = archiveMetadataFile.parent,
    )
    try {
        tempFile.writeText(content)
        tempFile.moveTo(archiveMetadataFile, ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        tempFile.deleteIfExists()
    }
}

/**
 * Reads the metadata file of this archive.
 * Returns null when the file is absent, unreadable, or has a wrong format.
 */
fun Path.readArchiveMetadata(): ArchiveMetadata? {
    val metadataFile = archiveMetadataFile
    if (!metadataFile.exists()) {
        return null
    }
    val lines = try {
        metadataFile.readText().lines()
    } catch (e: IOException) {
        return null
    }
    val size = lines.valueOf("size")?.toLongOrNull() ?: return null
    val sha256 = lines.valueOf("sha256") ?: return null
    return ArchiveMetadata(size, sha256)
}

private fun List<String>.valueOf(key: String): String? =
    firstNotNullOfOrNull { line -> line.takeIf { it.startsWith("$key:") }?.removePrefix("$key:") }
