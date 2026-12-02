/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.dependency.resolution.files

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.jetbrains.amper.dependency.resolution.BaseDRTest
import org.jetbrains.amper.dependency.resolution.KarPublications
import org.jetbrains.amper.test.TempDirTestClassExtension
import org.jetbrains.kotlin.archive.InvalidKotlinArchiveException
import org.jetbrains.kotlin.archive.KotlinArchive
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.extension.RegisterExtension
import java.nio.file.Path
import java.util.zip.ZipFile
import kotlin.io.path.appendText
import kotlin.io.path.copyTo
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Extraction of the files of one platform from a decompressed Kotlin Archive.
 *
 * Every test runs on its own instance with its own [tempDir] (JUnit's per-method lifecycle), so the
 * decompressed archive copy, the extraction directory and the lock files are per-test: a test
 * corrupts only its own files, and the class stays correct with its methods running concurrently.
 * The only shared thing is the repository of the KAR test publications resolved for the class (see
 * [KarPublications]), which is read-only. The publications are published once by the Gradle test
 * projects in `testData/kar-gradle`, see the README there for how to publish them again.
 */
class KotlinArchiveExtractionTest : BaseDRTest() {

    @TempDir
    lateinit var tempDir: Path

    private val cacheDir: Path
        get() = tempDir.resolve("cache")

    private val platformDir: Path
        get() = cacheDir.resolve("${KotlinArchiveExtraction.VERSION}/mingwX64")

    /**
     * Resolves the publications into the repository of the class before the tests, so the first test
     * doesn't pay the resolution.
     */
    @BeforeEach
    suspend fun resolvePublications() {
        KarPublications.repository(sharedTempDir.path)
    }

    private suspend fun compressedKarSampleFixture(): Path =
        KarPublications.repository(sharedTempDir.path)
            .resolve("org/jetbrains/amper/test/kar-sample/1.2.0/kar-sample-1.2.0.kar.xz")

    /**
     * The decompressed sample archive, produced once per test: a test can corrupt it to check
     * that it isn't read again.
     */
    private suspend fun karSample(): Path {
        val kar = tempDir.resolve("kar-sample-1.2.0.kar")
        if (!kar.exists()) {
            KotlinArchive.decompressKarXz(compressedKarSampleFixture(), kar)
        }
        return kar
    }

    private suspend fun platformFiles(platformName: String = "mingwX64"): PlatformFiles =
        KotlinArchiveExtraction.platformFiles(karSample(), platformName, cacheDir)

    /**
     * Copies the fixture compressed archive into [tempDir], since the decompressed archive
     * and its record are produced next to it.
     */
    private suspend fun compressedKarSample(): Path {
        val compressed = tempDir.resolve("kar-sample-1.2.0.kar.xz")
        compressedKarSampleFixture().copyTo(compressed)
        return compressed
    }

    /**
     * This test checks that the decompressed archive is produced next to the compressed one, once,
     * and is reused without decompressing again.
     */
    @Test
    fun `decompressed archive is reused without decompressing again`() = runDrTest {
        val compressed = compressedKarSample()

        val kar = KotlinArchiveExtraction.decompressedArchive(compressed)
        assertEquals(tempDir.resolve("kar-sample-1.2.0.kar"), kar)
        assertTrue("platform/mingwX64/default/manifest" in kar.entryNames())
        compressed.writeText("not an xz file anymore")

        assertEquals(kar, KotlinArchiveExtraction.decompressedArchive(compressed))
    }

    /**
     * This test checks that a changed decompressed archive doesn't match its record
     * and is decompressed again.
     */
    @Test
    fun `changed decompressed archive is decompressed again`() = runDrTest {
        val compressed = compressedKarSample()

        val kar = KotlinArchiveExtraction.decompressedArchive(compressed)
        kar.writeText("changed")

        assertEquals(kar, KotlinArchiveExtraction.decompressedArchive(compressed))
        assertTrue("platform/mingwX64/default/manifest" in kar.entryNames())
    }

    /**
     * This test checks that the files of a platform, its klibs with its cinterop klibs and the archive
     * of its KMP resources, are extracted from an archive into a directory of the extraction version
     * and the platform, next to the list of the extracted files.
     */
    @Test
    fun `platform files are extracted from compressed archive`() = runDrTest {
        val files = platformFiles()

        val klib = files.klibs.first()
        val cinteropKlib = files.klibs.single { it.name.endsWith("-kar-sample-cinterop-answer.klib") }
        val resources = files.resources!!
        assertEquals(platformDir.resolve("kar-sample-1.2.0-mingwX64.klib"), klib)
        assertTrue("default/manifest" in klib.entryNames())
        assertEquals(platformDir.resolve("kar-sample-1.2.0-mingwX64-kar-sample-cinterop-answer.klib"), cinteropKlib)
        assertEquals(platformDir.resolve("kar-sample-1.2.0-mingwX64.kotlin_resources.zip"), resources)
        assertEquals(
            setOf(klib, cinteropKlib, resources, platformDir.resolve(KotlinArchiveExtraction.EXTRACTED_FILES)),
            platformDir.listDirectoryEntries().toSet(),
        )
    }

    /**
     * This test pins the format of the list of extracted files: a file name with its size and modification time
     * per line, in the order of the result, the klibs first. A change of the format must come with a new
     * extraction version.
     */
    @Test
    fun `extracted files format`() = runDrTest {
        val files = platformFiles()

        assertEquals(
            (files.klibs + listOfNotNull(files.resources))
                .joinToString("") { "${it.fileSize()}\t${it.getLastModifiedTime().toMillis()}\t${it.name}\n" },
            platformDir.resolve(KotlinArchiveExtraction.EXTRACTED_FILES).readText(),
        )
    }

    /**
     * This test checks that extracted klibs are reused without reading the archive again, and aren't rewritten.
     */
    @Test
    fun `extracted klibs are reused without reading archive`() = runDrTest {
        val klibs = platformFiles().klibs
        val modificationTime = klibs.first().getLastModifiedTime()
        karSample().writeText("not an archive anymore")

        assertEquals(klibs, platformFiles().klibs)
        assertEquals(modificationTime, klibs.first().getLastModifiedTime())
    }

    /**
     * This test checks that a deleted extracted klib, which can't be noticed without the list of extracted files,
     * since cinterop names are known only from the archive, is extracted again.
     */
    @Test
    fun `deleted cinterop klib is extracted again`() = runDrTest {
        val cinteropKlib = platformFiles().klibs.single { it.name.endsWith("-kar-sample-cinterop-answer.klib") }
        val content = cinteropKlib.readBytes()
        cinteropKlib.deleteExisting()

        assertEquals([cinteropKlib], platformFiles().klibs.filter { it.name.endsWith("-kar-sample-cinterop-answer.klib") })
        assertContentEquals(content, cinteropKlib.readBytes())
    }

    /**
     * This test checks that an edited extracted klib is extracted again.
     */
    @Test
    fun `edited klib is extracted again`() = runDrTest {
        val klib = platformFiles().klibs.first()
        val content = klib.readBytes()
        klib.appendText("edited")

        assertEquals(klib, platformFiles().klibs.first())
        assertContentEquals(content, klib.readBytes())
    }

    /**
     * This test checks that a damaged list of extracted files leads to extracting the files again.
     */
    @Test
    fun `damaged extracted files list is extracted again`() = runDrTest {
        val klibs = platformFiles().klibs
        platformDir.resolve(KotlinArchiveExtraction.EXTRACTED_FILES).writeText("damaged")

        assertEquals(klibs, platformFiles().klibs)
    }

    /**
     * This test checks that concurrent extractions of the same platform get the same files
     * and leave no temporary files behind.
     */
    @Test
    fun `concurrent extractions get same files`() = runDrTest {
        val karSample = karSample()
        val results = coroutineScope {
            List(8) {
                async { KotlinArchiveExtraction.platformFiles(karSample, "mingwX64", cacheDir) }
            }.awaitAll()
        }

        assertEquals(1, results.map { (it.klibs + listOfNotNull(it.resources)).map { file -> file.name } }.distinct().size)
        assertEquals(
            setOf(
                platformDir.resolve("kar-sample-1.2.0-mingwX64.klib"),
                platformDir.resolve("kar-sample-1.2.0-mingwX64-kar-sample-cinterop-answer.klib"),
                platformDir.resolve("kar-sample-1.2.0-mingwX64.kotlin_resources.zip"),
                platformDir.resolve(KotlinArchiveExtraction.EXTRACTED_FILES),
            ),
            platformDir.listDirectoryEntries().toSet(),
        )
    }

    /**
     * This test checks that a platform absent from the archive is remembered, so the archive isn't
     * read again: there are no files of it, neither the klibs nor the KMP resources.
     */
    @Test
    fun `absent platform is remembered without reading archive`() = runDrTest {
        val absent = platformFiles("macosArm64")
        assertTrue(absent.klibs.isEmpty())
        assertNull(absent.resources)
        karSample().writeText("not an archive anymore")

        val remembered = platformFiles("macosArm64")
        assertTrue(remembered.klibs.isEmpty())
        assertNull(remembered.resources)
    }

    /**
     * This test checks that the KMP resources of a platform are repacked as the legacy resources archive
     * and reused without reading the archive again.
     */
    @Test
    fun `platform resources are repacked as the legacy archive`() = runDrTest {
        val resources = platformFiles().resources!!

        assertEquals(platformDir.resolve("kar-sample-1.2.0-mingwX64.kotlin_resources.zip"), resources)
        assertTrue("embed/kar-sample/mingwX64Main.txt" in resources.entryNames())
        karSample().writeText("not an archive anymore")
        assertEquals(resources, platformFiles().resources)
    }

    /**
     * This test checks that an invalid archive is reported on each extraction and nothing is published.
     */
    @Test
    fun `invalid archive isn't extracted`() = runDrTest {
        karSample().writeText("not an archive")

        repeat(2) {
            val exception = assertFailsWith<InvalidKotlinArchiveException> { platformFiles() }
            assertEquals("kar-sample-1.2.0.kar: its content isn't a zip file", exception.message)
        }
        assertFalse(platformDir.toFile().exists())
        assertEquals(setOf(platformDir.parent.resolve("mingwX64.lock")), platformDir.parent.listDirectoryEntries().toSet())
    }

    /**
     * This test checks that a zip damaged after its first entry, which passes the check of the decompressed
     * archive, is reported on each extraction as an invalid archive, like a zip that isn't a zip file at all.
     */
    @Test
    fun `zip damaged after the first entry is reported on each extraction`() = runDrTest {
        val karSample = karSample()
        val content = karSample.readBytes()
        karSample.writeBytes(content.copyOf(content.size / 2))

        repeat(2) {
            val exception = assertFailsWith<InvalidKotlinArchiveException> { platformFiles() }
            assertEquals("kar-sample-1.2.0.kar: its content isn't a zip file", exception.message)
        }
    }

    private fun Path.entryNames(): Set<String> =
        ZipFile(toFile()).use { zip -> zip.entries().asSequence().map { it.name }.toSet() }

    private companion object {
        @JvmStatic
        @RegisterExtension
        private val sharedTempDir = TempDirTestClassExtension()
    }
}
