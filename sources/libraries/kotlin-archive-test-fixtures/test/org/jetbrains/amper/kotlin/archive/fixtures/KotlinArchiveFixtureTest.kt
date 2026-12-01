/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.kotlin.archive.fixtures

import org.junit.jupiter.api.io.TempDir
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZInputStream
import org.tukaani.xz.XZOutputStream
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.inputStream
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.outputStream
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.relativeTo
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class KotlinArchiveFixtureTest {

    @TempDir
    lateinit var tempDir: Path

    /**
     * The platform removed from an archive of an incomplete publication: the entries of the platform
     * and of its cinterops are gone, everything else is kept.
     */
    @Test
    fun `platform entries are removed from the archive`() {
        val karXz = tempDir.resolve("sample-1.0.kar.xz")
        writeKarXz(
            karXz,
            [
                "manifest.json" to "{}",
                "platform/js/" to "",
                "platform/js/default/manifest" to "js",
                "platform/iosArm64/default/manifest" to "iosArm64",
                "cinterop/iosArm64/answer/default/manifest" to "iosArm64 cinterop",
                "cinterop/linuxX64/answer/default/manifest" to "linuxX64 cinterop",
            ],
        )

        removePlatformFromKarXz(karXz, "iosArm64")

        assertEquals(
            ["cinterop/linuxX64/answer/default/manifest", "manifest.json", "platform/js/", "platform/js/default/manifest"],
            karXz.entries(),
        )
    }

    /**
     * Every file entry of the archive gets the size and the checksums of the stripped archive.
     * The entries of other files are not changed.
     */
    @Test
    fun `module metadata describes the stripped archive`() {
        val karXz = tempDir.resolve("sample-1.0.kar.xz")
        writeKarXz(karXz, ["platform/js/default/manifest" to "js"])
        val metadata = tempDir.resolve("sample-1.0.module")
        metadata.writeText(
            """
                {
                  "variants": [
                    {
                      "name": "jsApiElements-published",
                      "files": [
                        {
                          "name": "sample.kar.xz",
                          "url": "sample-1.0.kar.xz",
                          "size": 111,
                          "sha512": "old 512",
                          "sha256": "old 256",
                          "sha1": "old 1",
                          "md5": "old md5"
                        }
                      ]
                    },
                    {
                      "name": "iosArm64ApiElements-published",
                      "files": [
                        {
                          "name": "sample.kar.xz",
                          "url": "sample-1.0.kar.xz",
                          "size": 111,
                          "sha256": "old 256",
                          "sha1": "old 1"
                        }
                      ]
                    },
                    {
                      "name": "metadataApiElements",
                      "files": [
                        {
                          "name": "sample-1.0.ktdoc.jar",
                          "url": "sample-1.0.ktdoc.jar",
                          "size": 111,
                          "sha256": "old 256"
                        }
                      ]
                    }
                  ]
                }
            """.trimIndent(),
        )

        updateArchiveChecksumsInModuleMetadata(metadata, karXz)

        val text = metadata.readText()
        val archiveBytes = karXz.readBytes()

        /**
         * The metadata contains [entriesWithField] entries with the [field] checksum
         * of the stripped archive. An entry without the field is left without it.
         */
        fun assertChecksum(field: String, algorithm: String, entriesWithField: Int) {
            val checksum = MessageDigest.getInstance(algorithm).digest(archiveBytes).toHex()
            assertEquals(entriesWithField, Regex("\"$field\": \"$checksum\"").findAll(text).count(), field)
        }
        assertChecksum("sha256", "SHA-256", 2)
        assertChecksum("sha1", "SHA-1", 2)
        assertChecksum("md5", "MD5", 1)
        assertChecksum("sha512", "SHA-512", 1)
        assertEquals(2, Regex("\"size\": ${archiveBytes.size},").findAll(text).count())
        // The entries of the stripped archive are all rewritten, the entry of the other file is kept as it is.
        assertEquals(1, Regex("\"sha256\": \"old 256\"").findAll(text).count())
        assertEquals(0, Regex("\"md5\": \"old md5\"").findAll(text).count())
        assertTrue("\"size\": 111," in text)
    }

    /**
     * The tracked inputs of a fixture are the files of its directories, except the outputs of local
     * Gradle runs: a local Gradle run in a fixture project must not regenerate the fixture.
     */
    @Test
    fun `local Gradle outputs are not fixture inputs`() {
        val project = tempDir.resolve("project").createDirectories()
        project.resolve("build.gradle.kts").writeText("plugins { }")
        project.resolve("src").createDirectories().resolve("Answer.kt").writeText("fun answer() = 42")
        for (outputDirectory in ["build", ".gradle", ".kotlin"]) {
            project.resolve(outputDirectory).createDirectories().resolve("output.bin").writeBytes(ByteArray(4))
        }

        assertEquals(
            ["build.gradle.kts", "src/Answer.kt"],
            fixtureInputFiles([project])
                .map { it.relativeTo(project).invariantSeparatorsPathString }
                .sorted(),
        )
    }

    /**
     * Writes the zip file with the given [entries] compressed with xz, as a published Kotlin Archive is:
     * the zip entries are stored without compression. An entry whose name ends with `/` is a directory entry.
     */
    private fun writeKarXz(target: Path, entries: List<Pair<String, String>>) {
        ZipOutputStream(XZOutputStream(target.outputStream().buffered(), LZMA2Options())).use { zip ->
            for (entry in entries) {
                val isDirectory = entry.first.endsWith("/")
                val bytes = if (isDirectory) null else entry.second.encodeToByteArray()
                val zipEntry = ZipEntry(entry.first)
                zipEntry.method = ZipEntry.STORED
                zipEntry.size = (bytes?.size ?: 0).toLong()
                zipEntry.compressedSize = zipEntry.size
                zipEntry.crc = if (bytes != null) CRC32().apply { update(bytes) }.value else 0L
                zip.putNextEntry(zipEntry)
                if (bytes != null) {
                    zip.write(bytes)
                }
                zip.closeEntry()
            }
        }
    }

    private fun Path.entries(): List<String> =
        ZipInputStream(XZInputStream(inputStream().buffered())).use { zip ->
            generateSequence { zip.nextEntry }.map { it.name }.sorted().toList()
        }
}
