/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.kotlin.archive.fixtures

import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZInputStream
import org.tukaani.xz.XZOutputStream
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.io.path.inputStream
import kotlin.io.path.moveTo
import kotlin.io.path.name
import kotlin.io.path.outputStream
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Removes the klibs and the cinterop klibs of the [platform] from the Kotlin Archive [karXz].
 * It simulates the partial publication available though flag `kotlin.allowIncompleteKotlinArchivePublication`
 * (for instance, in case the publishing host can't build for such platforms).
 * The module metadata keeps declaring the variants of the platform pointing to the archive.
 */
internal fun removePlatformFromKarXz(karXz: Path, platform: String) {
    val entries = readKarEntries(karXz)
    val removedPrefixes = ["platform/$platform/", "cinterop/$platform/"]
    val kept = entries.filterNot { entry -> removedPrefixes.any { entry.first.startsWith(it) } }

    val stripped = karXz.resolveSibling("${karXz.name}.stripped")
    ZipOutputStream(XZOutputStream(stripped.outputStream().buffered(), LZMA2Options())).use { zip ->
        for (entry in kept) {
            val name = entry.first
            val content = entry.second
            val zipEntry = ZipEntry(name)
            // The entries of a Kotlin Archive are stored without zip compression, xz is applied to the whole zip
            zipEntry.method = ZipEntry.STORED
            zipEntry.size = (content?.size ?: 0).toLong()
            zipEntry.compressedSize = zipEntry.size
            zipEntry.crc = if (content != null) CRC32().apply { update(content) }.value else 0L
            zip.putNextEntry(zipEntry)
            if (content != null) {
                zip.write(content)
            }
            zip.closeEntry()
        }
    }
    stripped.moveTo(karXz, StandardCopyOption.REPLACE_EXISTING)
}

/**
 * Reads the entries of the zip file inside the xz-compressed Kotlin Archive [karXz]:
 *
 * @return the name of every entry in order, with the content of each file entry (`null` for a directory entry).
 */
private fun readKarEntries(karXz: Path): List<Pair<String, ByteArray?>> =
    ZipInputStream(XZInputStream(karXz.inputStream().buffered()).buffered()).use { zip ->
        generateSequence { zip.nextEntry }
            .map { entry -> entry.name to (if (entry.isDirectory) null else zip.readBytes()) }
            .toList()
    }

/**
 * Rewrites every file entry of the archive [karXz] in the Gradle module metadata [moduleMetadata]:
 * the size and the checksums of the entry describe the current bytes of the archive,
 * e.g., after the archive was rewritten by [removePlatformFromKarXz].
 * The entries of the other files are left as they are.
 */
internal fun updateArchiveChecksumsInModuleMetadata(moduleMetadata: Path, karXz: Path) {
    val archiveBytes = karXz.readBytes()
    val entryPattern = Regex("""\{[^{}]*"url": "[^"]*${Regex.escape(karXz.name)}"[^{}]*\}""")
    val metadata = moduleMetadata.readText()
    require(entryPattern.containsMatchIn(metadata)) {
        "No file entry of ${karXz.name} in ${moduleMetadata.name}: the module metadata of the fixture must describe the archive"
    }

    val checksums = [
        "sha256" to checksumOf("SHA-256", archiveBytes),
        "sha1" to checksumOf("SHA-1", archiveBytes),
        "md5" to checksumOf("MD5", archiveBytes),
        "sha512" to checksumOf("SHA-512", archiveBytes),
    ]
    entryPattern.replace(metadata) { match ->
        var entry = match.value.replace(Regex("\"size\": \\d+"), "\"size\": ${archiveBytes.size}")
        for (checksum in checksums) {
            entry = entry.replace(
                Regex("\"${checksum.first}\": \"[^\"]*\""),
                "\"${checksum.first}\": \"${checksum.second}\"",
            )
        }
        entry
    }.let(moduleMetadata::writeText)
}

private fun checksumOf(algorithm: String, bytes: ByteArray): String =
    MessageDigest.getInstance(algorithm).digest(bytes).toHex()

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
