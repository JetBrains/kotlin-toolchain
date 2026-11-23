/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.kotlin.archive

import org.jetbrains.amper.jar.listDirectSubdirectoriesOf
import org.jetbrains.amper.jar.useZipFile
import org.tukaani.xz.UnsupportedOptionsException
import org.tukaani.xz.XZFormatException
import org.tukaani.xz.XZIOException
import org.tukaani.xz.XZInputStream
import java.io.EOFException
import java.nio.file.Path
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.inputStream
import kotlin.io.path.name
import kotlin.io.path.outputStream

/**
 * This class represents a Kotlin Archive (KAR),
 * a single file in which a KMP library publishes the klibs of all its native, JS and Wasm targets
 * together with the metadata of its source sets (JVM and Android targets are still published as separate modules).
 *
 * The published file `<module>-<version>.kar.xz` has two layers:
 * a zip file whose entries are stored as is, without zip compression,
 * and xz compression applied once to that whole zip file.
 * [decompress] removes the xz layer, and [asDecompressed] returns this class, which reads the resulting plain
 * zip file at [path].
 *
 * The zip contains:
 * - `manifest.json`: the format version, reserved for future use; it isn't read, as by the Kotlin Gradle plugin;
 * - `metadata/<source set>/`: the unpacked metadata klib of a shared source set;
 * - `metadata/<source set>-cinterop/`: its commonized cinterop klibs;
 * - `metadata/kotlin-project-structure-metadata.json`: the source sets each variant of the library is compiled from,
 *   and the `dependsOn` relations and module dependencies of the source sets;
 * - `platform/<platform>/`: the unpacked klib of a platform, e.g., `platform/iosArm64/`;
 * - `cinterop/<platform>/<cinterop>/`: the unpacked cinterop klibs of a platform;
 * - `resources/<platform>/`: the KMP resources of a platform.
 *
 * `<platform>` is the name of the Kotlin platform, e.g., `iosArm64`, `js` or `wasmJs`, regardless of the target name
 * in the library build.
 * Other entries, e.g., `swift-export/`, aren't read by this class.
 *
 * This class only describes the content of the archive: each [ArchiveDirectory] is to be repacked by the caller
 * from the zip file at [path] into a zip file of its own. Nothing is written.
 */
class KotlinArchive private constructor(val path: Path) {

    /**
     * The name of the archive, `<module>-<version>` for the published `<module>-<version>.kar.xz`, taken from
     * the file `<module>-<version>.kar` at [path].
     * The names of the repacked files start with it.
     */
    private val name: String = path.name.removeSuffix(".${KotlinArchiveLayout.DECOMPRESSED_EXTENSION}")

    /**
     * Returns the klib of the platform [platformName] (e.g., `iosArm64`, `js`, `wasmJs`) and its cinterop klibs,
     * named `<name>-<platformName>.klib` and `<name>-<platformName>-<cinterop name>.klib`
     * as the Kotlin Gradle plugin names them when it unpacks a Kotlin Archive.
     * The names don't matter for compilation, since the compiler tells klibs apart by the unique name in their
     * manifest; they only show up in file paths and messages.
     * So in the cinterop name, which comes from the archive, every character other than Latin letters, digits, `.`,
     * `-` and `_` is replaced with `_`, e.g., path separators, line breaks or spaces.
     *
     * Returns `null` if the archive has no klib of this platform.
     *
     * @throws InvalidKotlinArchiveException if the archive isn't a zip file
     */
    fun platformKlibs(platformName: String): PlatformKlibs? {
        val platformDirectory = "${KotlinArchiveLayout.PLATFORM_DIRECTORY}/$platformName"
        val cinteropsDirectory = "${KotlinArchiveLayout.CINTEROP_DIRECTORY}/$platformName"
        val cinteropNames = readZip { zip ->
            if (!zip.hasEntriesInside(platformDirectory)) return null
            zip.listDirectSubdirectoriesOf(Path(cinteropsDirectory))
        }

        val klibName = "$name-$platformName"
        val cinteropKlibs = cinteropNames.map { cinteropName ->
            ArchiveDirectory("$cinteropsDirectory/$cinteropName", "$klibName-${cinteropName.fileNameSafe()}.klib")
        }
        return PlatformKlibs(ArchiveDirectory(platformDirectory, "$klibName.klib"), cinteropKlibs)
    }

    /**
     * Returns the KMP resources of the platform [platformName], named `<name>-<platformName>.kotlin_resources.zip`
     * as the archive of resources the Kotlin Gradle plugin publishes in the legacy format.
     *
     * Returns `null` if the archive has no resources of this platform.
     *
     * @throws InvalidKotlinArchiveException if the archive isn't a zip file
     */
    fun platformResources(platformName: String): ArchiveDirectory? {
        val resourcesDirectory = "${KotlinArchiveLayout.RESOURCES_DIRECTORY}/$platformName"
        if (!readZip { it.hasEntriesInside(resourcesDirectory) }) return null

        return ArchiveDirectory(resourcesDirectory, "$name-$platformName.kotlin_resources.zip")
    }

    /**
     * Runs [block] on the zip file at [path]. Opening the file reads only its central directory.
     *
     * @throws InvalidKotlinArchiveException if the file isn't a zip file
     */
    private inline fun <T> readZip(block: (ZipFile) -> T): T = try {
        path.useZipFile(block)
    } catch (e: ZipException) {
        throw notZip(e)
    }

    /**
     * Checks that the file at [path] is named `<name>.kar` and starts as a plain zip file,
     * reading only its first entry.
     *
     * @throws InvalidKotlinArchiveException if it isn't
     */
    private fun checkIsDecompressed() {
        val extension = ".${KotlinArchiveLayout.DECOMPRESSED_EXTENSION}"
        if (!path.name.endsWith(extension)) throw invalid("its name doesn't end with $extension")
        val firstEntry = try {
            ZipInputStream(path.inputStream()).use { it.nextEntry }
        } catch (e: ZipException) {
            throw notZip(e)
        }
        if (firstEntry == null) throw notZip()
    }

    private fun notZip(cause: Throwable? = null) = invalid("its content isn't a zip file", cause)

    private fun invalid(problem: String, cause: Throwable? = null) =
        InvalidKotlinArchiveException(path.name, problem, cause)

    companion object {
        /**
         * Removes the xz layer of the `.kar.xz` file [compressed], writing the plain zip file into [decompressed],
         * which is read with [asDecompressed].
         * If it fails, [decompressed] may be left partially written.
         *
         * @throws InvalidKotlinArchiveException if [compressed] isn't a valid xz file, e.g., it is truncated
         */
        fun decompress(compressed: Path, decompressed: Path) {
            decompressed.parent?.createDirectories()
            // Only the xz input reports the caught exceptions, other I/O errors, e.g., of writing, are thrown as is.
            // The subclasses of XZIOException are caught before it.
            try {
                XZInputStream(compressed.inputStream().buffered()).use { input ->
                    decompressed.outputStream().buffered().use { input.copyTo(it) }
                }
            } catch (e: EOFException) {
                throw InvalidKotlinArchiveException(compressed.name, "it is truncated", e)
            } catch (e: XZFormatException) {
                throw InvalidKotlinArchiveException(compressed.name, "it isn't an xz file", e)
            } catch (e: UnsupportedOptionsException) {
                throw InvalidKotlinArchiveException(compressed.name, "it uses unsupported xz options", e)
            } catch (e: XZIOException) {
                throw InvalidKotlinArchiveException(compressed.name, "it is corrupted", e)
            }
        }

        /**
         * Returns the archive decompressed by [decompress] into the file [path] named `<name>.kar`,
         * named `<name>` as the published `<name>.kar.xz` is.
         * Nothing is kept open, so there is nothing to close.
         *
         * Only the first entry of the file is checked here, a zip damaged further is reported when it is read.
         *
         * @throws InvalidKotlinArchiveException if the name of [path] doesn't end with `.kar`
         * or [path] isn't a plain zip file, e.g., it is still compressed with xz
         */
        fun asDecompressed(path: Path): KotlinArchive {
            val archive = KotlinArchive(path)
            archive.checkIsDecompressed()
            return archive
        }
    }
}

/**
 * Paths inside a [KotlinArchive].
 */
object KotlinArchiveLayout {
    const val COMPRESSED_EXTENSION = "kar.xz"
    const val DECOMPRESSED_EXTENSION = "kar"

    /**
     * The directory with the metadata klibs of the source sets, laid out as in the legacy `all-metadata.jar`.
     */
    const val METADATA_DIRECTORY = "metadata"
    const val PROJECT_STRUCTURE_METADATA_PATH = "$METADATA_DIRECTORY/kotlin-project-structure-metadata.json"

    internal const val PLATFORM_DIRECTORY = "platform"
    internal const val CINTEROP_DIRECTORY = "cinterop"
    internal const val RESOURCES_DIRECTORY = "resources"
}

/**
 * The klib of a platform in a [KotlinArchive] and its cinterop klibs.
 */
class PlatformKlibs(val klib: ArchiveDirectory, val cinteropKlibs: List<ArchiveDirectory>)

/**
 * The directory [directory] of a [KotlinArchive] to be repacked into a zip file of its own named [targetFileName],
 * with the entries of the directory at its root.
 */
class ArchiveDirectory internal constructor(val directory: String, val targetFileName: String)

/**
 * Thrown when a Kotlin Archive is invalid: its file [archiveFileName], either the compressed `.kar.xz`
 * or the decompressed `.kar`, doesn't follow the format, described by [problem].
 */
class InvalidKotlinArchiveException(archiveFileName: String, problem: String, cause: Throwable? = null) :
    Exception("$archiveFileName: $problem", cause)

/**
 * Replaces with `_` every character other than Latin letters, digits, `.`, `-` and `_`,
 * which are safe in a file name on any host.
 */
private fun String.fileNameSafe(): String = replace(Regex("[^a-zA-Z0-9._-]"), "_")

/**
 * Whether this zip file has entries inside the directory [directory], not counting the entry of the directory itself.
 */
private fun ZipFile.hasEntriesInside(directory: String): Boolean =
    entries().asSequence().any { it.name.startsWith("$directory/") && it.name != "$directory/" }
