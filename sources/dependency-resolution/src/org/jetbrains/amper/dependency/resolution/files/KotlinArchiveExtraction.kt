/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.dependency.resolution.files

import org.jetbrains.amper.concurrency.DelicateConcurrentApi
import org.jetbrains.amper.concurrency.FileMutexGroup
import org.jetbrains.amper.concurrency.getOrComputeWithDoubleLock
import org.jetbrains.amper.concurrency.withRetry
import org.jetbrains.amper.jar.copyZipDirectoryTo
import org.jetbrains.amper.jar.useZipFile
import org.jetbrains.kotlin.archive.ArchiveDirectory
import org.jetbrains.kotlin.archive.InvalidKotlinArchiveException
import org.jetbrains.kotlin.archive.KotlinArchive
import org.jetbrains.kotlin.archive.KotlinArchiveLayout
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteIfExists
import kotlin.io.path.deleteRecursively
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.moveTo
import kotlin.io.path.name
import kotlin.io.path.outputStream
import kotlin.io.path.readAttributes
import kotlin.io.path.readLines
import kotlin.io.path.writeText

/**
 * Produces the decompressed Kotlin Archive (`.kar`) of a compressed one (`.kar.xz`) once, and extracts
 * the files of one platform from it into a directory, once: the klibs of the platform and the archive
 * of its KMP resources.
 *
 * The files are extracted into `<directory>/<extraction version>/<platform>/`, so the caller should choose
 * a [directory] that identifies the content of the archive, e.g., by its hash.
 * Extracted files are reused without reading the archive while they are unchanged, and are extracted again otherwise.
 * Extraction is safe to run concurrently from several threads and processes.
 */
object KotlinArchiveExtraction {

    /**
     * The version of the extracted files and of the list of them, part of the path of the extracted files.
     * It must be incremented on any change of either, so that files extracted by another version are never read.
     */
    internal const val VERSION = 1

    /**
     * The list of the extracted files, written before the files are published: one [extractedFileLine] per file.
     */
    internal const val EXTRACTED_FILES = "extracted-files.txt"

    /**
     * Returns the decompressed Kotlin Archive (`.kar`) of the compressed archive [karXz] (`.kar.xz`),
     * produced once next to it and reused while unchanged.
     *
     * The `.kar` is recorded in a `.info` sidecar the way the files extracted from an archive are recorded
     * (see [extractedFileLine]): the sidecar is written after the move, so a `.kar` without a matching
     * sidecar counts as missing. The warm check compares the recorded size and modification time with
     * the actual file, without hashing. A changed or missing `.kar` is produced again under the lock.
     *
     * @throws org.jetbrains.kotlin.archive.InvalidKotlinArchiveException if [karXz] isn't a valid xz file
     */
    @OptIn(DelicateConcurrentApi::class)
    suspend fun decompressedArchive(karXz: Path): Path {
        val karName = karXz.name.removeSuffix(".${KotlinArchiveLayout.COMPRESSED_EXTENSION}") +
                ".${KotlinArchiveLayout.DECOMPRESSED_EXTENSION}"
        val kar = karXz.parent.resolve(karName)
        val karInfo = kar.resolveSibling("${kar.name}.info")
        return FileMutexGroup.Default.getOrComputeWithDoubleLock(
            lockFile = kar.resolveSibling("${kar.name}.lock"),
            getCached = { unchangedKotlinArchive(kar, karInfo) },
            computeUnderLock = { decompressAndMoveToTarget(karXz, kar, karInfo) },
        )
    }

    /**
     * Returns the files of the platform [platformName] extracted from the archive [kar] under [directory],
     * named as the Kotlin Gradle plugin names them: the klib of the platform
     * `<archive name>-<platformName>.klib` and its cinterop klibs
     * `<archive name>-<platformName>-<cinterop name>.klib`, and the archive of the KMP resources
     * `<archive name>-<platformName>.kotlin_resources.zip` as the legacy format publishes it.
     *
     * An archive without the klibs of the platform is published incomplete (the platform can't be built
     * on the publishing host): there are no files of the platform then, not even the KMP resources,
     * also remembered without reading the archive again.
     * The KMP resources of the platform are optional.
     *
     * @throws org.jetbrains.kotlin.archive.InvalidKotlinArchiveException if the archive is corrupted
     */
    suspend fun platformFiles(kar: Path, platformName: String, directory: Path): PlatformFiles = PlatformFiles(
        extractOnce(kar, directory.resolve("$VERSION/$platformName")) { archive, zip, output ->
            extractPlatformFiles(archive, zip, output, platformName)
        }
    )

    /**
     * Repacks the klibs of the platform and the archive of its KMP resources from the [zip] into [output].
     */
    private fun extractPlatformFiles(
        archive: KotlinArchive,
        zip: ZipFile,
        output: Path,
        platformName: String,
    ): List<Path> {
        val klibs = archive.platformKlibs(platformName)
            ?.let { [it.klib] + it.cinteropKlibs }
            .orEmpty()
        // An incomplete archive has no files of the platform, not even the KMP resources.
        if (klibs.isEmpty()) return emptyList()
        val repackedKlibs = klibs.map { zip.repackTo(it, output) }
        val resources = archive.platformResources(platformName)?.let { zip.repackTo(it, output) }
        return repackedKlibs + listOfNotNull(resources)
    }

    /**
     * Returns the files [extract] writes from the archive [kar] into [target],
     * reusing the files extracted before if they are unchanged.
     */
    @OptIn(DelicateConcurrentApi::class)
    private suspend fun extractOnce(
        kar: Path,
        target: Path,
        extract: (KotlinArchive, ZipFile, Path) -> List<Path>,
    ): List<Path> {
        target.parent.createDirectories()
        return FileMutexGroup.Default.getOrComputeWithDoubleLock(
            lockFile = target.resolveSibling("${target.name}.lock"),
            getCached = { unchangedExtractedFiles(target) },
            computeUnderLock = { extractToTempAndMoveToTarget(kar, target, extract) },
        )
    }

    /**
     * Extracts the files into a temporary directory and moves it to [target] at once,
     * so that [target] is never seen partially written. The archive is validated the way the Kotlin Archive
     * library reports an invalid one; all directories are repacked from one open zip.
     */
    private fun extractToTempAndMoveToTarget(kar: Path, target: Path, extract: (KotlinArchive, ZipFile, Path) -> List<Path>): List<Path> {
        val output = createTempDirectory(target.parent, ".${target.name}-")
        try {
            val archive = KotlinArchive.asDecompressed(kar)
            val files = try {
                kar.useZipFile { zip -> extract(archive, zip, output) }
            } catch (e: ZipException) {
                // The zip is opened here, so a zip damaged further than the first entry checked by
                // [KotlinArchive.asDecompressed] is reported by the zip layer, as invalid as the checks report it.
                throw InvalidKotlinArchiveException(kar.name, "its content isn't a zip file", e)
            }
            output.resolve(EXTRACTED_FILES).writeText(files.joinToString("") { it.extractedFileLine() })
            // The files changed since they were extracted, otherwise they would have been reused
            target.deleteRecursively()
            output.moveTo(target, StandardCopyOption.ATOMIC_MOVE)
            return files.map { target.resolve(it.name) }
        } finally {
            output.deleteRecursively()
        }
    }

    /**
     * Repacks the [directory] of the [zip] into the file of [directory.targetFileName] in [output].
     */
    private fun ZipFile.repackTo(directory: ArchiveDirectory, output: Path): Path {
        val target = output.resolve(directory.targetFileName)
        ZipOutputStream(target.outputStream().buffered()).use { zipStream ->
            copyZipDirectoryTo(directory.directory, zipStream)
        }
        return target
    }

    /**
     * Returns the files listed as extracted into [directory] if all of them are unchanged, and `null` otherwise.
     * The reads are retried while the access is briefly denied: the check runs without the lock,
     * and another process can still hold the just-published files (see [fileOperationWithRetry]).
     */
    private suspend fun unchangedExtractedFiles(directory: Path): List<Path>? {
        val lines = try {
            fileOperationWithRetry(directory.resolve(EXTRACTED_FILES)) { it.readLines() }
        } catch (_: IOException) {
            return null
        }
        return lines.map { unchangedExtractedFile(directory, it) ?: return null }
    }

    /**
     * Decompresses the [karXz] into a temporary file and moves it to [kar] at once, so that [kar] is
     * never seen partially written, then records it in the [karInfo] sidecar.
     */
    private suspend fun decompressAndMoveToTarget(karXz: Path, kar: Path, karInfo: Path): Path {
        val temp = createTempFile(kar.parent, ".${kar.name}-")
        try {
            withRetry(retryOnException = { it is AccessDeniedException }) {
                // The .kar.xz was just downloaded and can be inaccessible for a while.
                KotlinArchive.decompress(karXz, temp)
            }
            withRetry(retryOnException = { it is AccessDeniedException }) {
                temp.moveTo(kar, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }
            // The sidecar can exist from before and be inaccessible for a while.
            karInfo.writeText(fileOperationWithRetry(kar) { it.extractedFileLine() })
            return kar
        } finally {
            temp.deleteIfExists()
        }
    }

    /**
     * The [kar] if it is the unchanged file recorded in the [karInfo] sidecar, `null` otherwise.
     * The reads are retried while the access is briefly denied: the check runs without the lock,
     * and another process can still hold the just-moved `.kar` (see [fileOperationWithRetry]).
     */
    private suspend fun unchangedKotlinArchive(kar: Path, karInfo: Path): Path? = try {
        fileOperationWithRetry(karInfo) { it.readLines() }.singleOrNull()
            ?.let { line -> unchangedExtractedFile(kar.parent, line) }
            ?.takeIf { it == kar }
    } catch (_: IOException) {
        null
    }
}

/**
 * The files of a platform extracted from a Kotlin Archive: the klib of the platform with its cinterop klibs,
 * and the archive of its KMP resources.
 */
class PlatformFiles(files: List<Path>) {

    /** The klib of the platform and its cinterop klibs; empty when the archive has none, an incomplete publication. */
    val klibs: List<Path> = files.filter { it.name.endsWith(".klib") }

    /** The archive of the KMP resources of the platform, or `null` when the platform has none. */
    val resources: Path? = files.singleOrNull { it.name.endsWith(".kotlin_resources.zip") }
}

/**
 * The following info is collected and stored for every file produced during archive repackaging.
 * - the size,
 * - the modification time,
 * - and the name of the file.
 *
 * The result of repackaging is reused as long as actual files attributes match these stored values.
 */
internal fun Path.extractedFileLine(): String = "${fileSize()}\t${getLastModifiedTime().toMillis()}\t$name\n"

/**
 * Returns the file recorded by the [line] of the record of the extracted files, resolved in [directory],
 * if the file is unchanged since the line was written, and `null` otherwise: a missing or unreadable file
 * counts as changed.
 */
internal suspend fun unchangedExtractedFile(directory: Path, line: String): Path? {
    val parts = line.split('\t', limit = 3)
    if (parts.size != 3) return null
    val file = directory.resolve(parts[2])
    val attributes = try {
        fileOperationWithRetry(file) { it.readAttributes<BasicFileAttributes>() }
    } catch (_: IOException) {
        return null
    }
    val unchanged = attributes.size().toString() == parts[0]
            && attributes.lastModifiedTime().toMillis().toString() == parts[1]
    return if (unchanged) file else null
}
