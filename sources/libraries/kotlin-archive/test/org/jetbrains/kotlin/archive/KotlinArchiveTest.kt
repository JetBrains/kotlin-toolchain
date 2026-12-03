/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.kotlin.archive

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.amper.jar.copyZipDirectoryTo
import org.jetbrains.amper.jar.useZipFile
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteExisting
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.outputStream
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The archives this class reads are the publications of the KAR test projects: `kar-sample` and
 * `kar-incomplete-sample` of the `org.jetbrains.amper.test` group, published once into the Maven
 * repository [PUBLICATIONS_REPOSITORY] by the Gradle projects in
 * `sources/dependency-resolution/testData/kar-gradle`, see the README there for how to publish them
 * again. Every test downloads the publications it reads from the repository.
 */
class KotlinArchiveTest {

    @TempDir
    lateinit var tempDir: Path

    /** The directory the published test publications are downloaded into for this test. */
    private lateinit var fixtureFilesDir: Path

    @BeforeEach
    fun createFixtureFilesDir() {
        fixtureFilesDir = createTempDirectory("kotlin-archive-test-publications")
    }

    @AfterEach
    fun deleteFixtureFilesDir() {
        fixtureFilesDir.toFile().deleteRecursively()
    }

    /**
     * This test checks that a compressed archive is decompressed into the given file, and nothing else is written.
     */
    @Test
    fun `compressed archive is decompressed`() {
        val decompressed = tempDir.resolve("decompressed.kar")

        KotlinArchive.decompressKarXz(fixtureFile(KAR_SAMPLE), decompressed)

        assertTrue("platform/mingwX64/default/manifest" in decompressed.entryNames())
        assertEquals([decompressed], tempDir.listDirectoryEntries())
    }

    /**
     * This test checks that a decompressed archive is named after its file `<name>.kar`,
     * as a published archive is named after its file `<name>.kar.xz`.
     */
    @Test
    fun `decompressed archive is named after its file`() {
        val archive = karSample()

        assertEquals(tempDir.resolve("kar-sample-1.2.0.kar"), archive.path)
        assertEquals("kar-sample-1.2.0-js.klib", archive.platformKlibs("js")!!.klib.targetFileName)
    }

    /**
     * This test checks that a decompressed file that isn't a plain zip file, e.g., a damaged cached file
     * or a file still compressed with xz, is rejected with a message for the user when it is opened.
     */
    @Test
    fun `decompressed file that isn't zip is invalid`() {
        for (content in ["not a zip".encodeToByteArray(), fixtureFile(KAR_SAMPLE).readBytes()]) {
            val decompressed = tempDir.resolve("broken.kar")
            decompressed.writeBytes(content)

            assertEquals(
                "broken.kar: its content isn't a zip file",
                assertFailsWith<InvalidKotlinArchiveException> { KotlinArchive(decompressed) }.message,
            )
        }
    }

    /**
     * This test checks that a decompressed file not named `<name>.kar` is rejected with a message for the user,
     * since the names of the repacked files are taken from it.
     */
    @Test
    fun `decompressed file without kar extension is invalid`() {
        val decompressed = tempDir.resolve("kar-sample-1.2.0.zip")
        KotlinArchive.decompressKarXz(fixtureFile(KAR_SAMPLE), decompressed)

        assertEquals(
            "kar-sample-1.2.0.zip: its name doesn't end with .kar",
            assertFailsWith<InvalidKotlinArchiveException> { KotlinArchive(decompressed) }.message,
        )
    }

    /**
     * This test checks that a decompressed zip file damaged after its start, e.g., cut short, is opened
     * and rejected with a message for the user when it is read.
     */
    @Test
    fun `decompressed zip damaged after its start is invalid when read`() {
        val sample = karSample().path.readBytes()
        val decompressed = tempDir.resolve("cut.kar")
        decompressed.writeBytes(sample.copyOf(sample.size / 2))
        val archive = KotlinArchive(decompressed)

        for (read in [{ archive.platformKlibs("js") }, { archive.platformResources("js") }]) {
            assertEquals(
                "cut.kar: its content isn't a zip file",
                assertFailsWith<InvalidKotlinArchiveException> { read() }.message,
            )
        }
    }

    /**
     * This test checks that a compressed archive cut short, e.g., by an interrupted upload, is rejected
     * with a message for the user.
     */
    @Test
    fun `truncated compressed archive is invalid`() {
        val sample = fixtureFile(KAR_SAMPLE).readBytes()

        assertEquals(
            "truncated.kar.xz: it is truncated",
            decompressionError("truncated.kar.xz", sample.copyOf(sample.size / 2)),
        )
    }

    /**
     * This test checks that a compressed archive that isn't an xz file at all, e.g., an error page saved by a
     * repository, is rejected with a message for the user.
     */
    @Test
    fun `compressed archive that isn't xz is invalid`() {
        assertEquals(
            "page.kar.xz: it isn't an xz file",
            decompressionError("page.kar.xz", "<html>Not Found</html>".encodeToByteArray()),
        )
    }

    /**
     * This test checks that a compressed archive using xz options the decoder doesn't support,
     * e.g., from a newer xz encoder, is rejected with a message for the user.
     */
    @Test
    fun `compressed archive with unsupported xz options is invalid`() {
        assertEquals(
            "unsupported.kar.xz: it uses unsupported xz options",
            // Check ID 2 is reserved and isn't supported by the decoder
            decompressionError("unsupported.kar.xz", xzStreamHeader(checkId = 2)),
        )
    }

    /**
     * This test checks that the klib of a native platform and its cinterop klibs are described with the names
     * the Kotlin Gradle plugin gives them, and that repacking the described directories gives klibs
     * with the layout of a klib published in the legacy format.
     */
    @Test
    fun `native platform klib is described with cinterop klibs`() {
        val archive = karSample()
        val klibs = archive.platformKlibs("mingwX64")!!

        assertEquals("kar-sample-1.2.0-mingwX64.klib", klibs.klib.targetFileName)
        assertTrue("default/manifest" in archive.repack(klibs.klib).entryNames())
        val cinteropKlib = klibs.cinteropKlibs.single()
        assertEquals("kar-sample-1.2.0-mingwX64-kar-sample-cinterop-answer.klib", cinteropKlib.targetFileName)
        assertTrue("default/targets/mingw_x64/native/cstubs.bc" in archive.repack(cinteropKlib).entryNames())
    }

    /**
     * This test checks that the klib of an Apple platform without cinterops, cross-compiled on a non-Apple host,
     * is described.
     */
    @Test
    fun `apple platform klib is described`() {
        val archive = karSample()
        val klibs = archive.platformKlibs("iosArm64")!!

        assertEquals("kar-sample-1.2.0-iosArm64.klib", klibs.klib.targetFileName)
        assertTrue("default/manifest" in archive.repack(klibs.klib).entryNames())
        assertEquals([], klibs.cinteropKlibs)
    }

    /**
     * This test checks that the klib of a JS platform, which has no cinterop klibs, is described.
     */
    @Test
    fun `js platform klib is described`() {
        val archive = karSample()
        val klibs = archive.platformKlibs("js")!!

        assertEquals("kar-sample-1.2.0-js.klib", klibs.klib.targetFileName)
        assertTrue("default/manifest" in archive.repack(klibs.klib).entryNames())
        assertEquals([], klibs.cinteropKlibs)
    }

    /**
     * This test checks that no klibs are described for a platform the archive doesn't contain.
     */
    @Test
    fun `absent platform has no klibs`() {
        assertNull(karSample().platformKlibs("macosArm64"))
    }

    /**
     * This test checks that the KMP resources of a platform, merged from all the source sets it is compiled from,
     * are described as the archive of resources a library publishes in the legacy format.
     */
    @Test
    fun `platform resources are described`() {
        val archive = karSample()
        val resources = archive.platformResources("mingwX64")!!

        assertEquals("kar-sample-1.2.0-mingwX64.kotlin_resources.zip", resources.targetFileName)
        assertEquals(
            setOf(
                "embed/kar-sample/commonMain.txt",
                "embed/kar-sample/nativeMain.txt",
                "embed/kar-sample/mingwX64Main.txt",
            ),
            archive.repack(resources).entryNames().filterNot { it.endsWith("/") }.toSet(),
        )
    }

    /**
     * This test checks that no resources are described for a platform the archive has no resources of.
     */
    @Test
    fun `absent platform has no resources`() {
        assertNull(karSample().platformResources("macosArm64"))
    }

    /**
     * This test checks an archive published with `kotlin.allowIncompleteKotlinArchivePublication`:
     * the root module declares a platform that can't be built on the publishing host,
     * but the archive has no klibs of it, while the klibs of the other platforms are described.
     */
    @Test
    fun `incomplete archive has no klibs of unbuilt platform`() {
        val rootModule = fixtureFile("kar-incomplete-sample/1.1.0/kar-incomplete-sample-1.1.0.module").readText()
        assertTrue("iosArm64ApiElements-published" in rootModule.variantsWithFile("kar-incomplete-sample-1.1.0.kar.xz"))

        val archive = decompressed("kar-incomplete-sample/1.1.0/kar-incomplete-sample-1.1.0.kar.xz")
        assertNull(archive.platformKlibs("iosArm64"))
        val linuxKlibs = archive.platformKlibs("linuxX64")!!
        assertEquals("kar-incomplete-sample-1.1.0-linuxX64.klib", linuxKlibs.klib.targetFileName)
        assertEquals(1, linuxKlibs.cinteropKlibs.size)
    }

    /**
     * This test checks that every character of a cinterop name other than Latin letters, digits, `.`, `-` and `_`
     * is replaced with `_` in the name of its klib, e.g., path separators, line breaks, `:` or spaces,
     * so that a klib can't be written outside the directory chosen by the caller, the names are the same on any host,
     * and a list of them can be stored line by line. The klibs are still read from their original directories.
     */
    @Test
    fun `cinterop klib names keep only safe characters`() {
        val archive = mingwX64Archive(
            "names",
            "cinterop/mingwX64/..\\..\\escaped/default/manifest",
            "cinterop/mingwX64/first\nsecond/default/manifest",
            "cinterop/mingwX64/a:b\u0000c/default/manifest",
            "cinterop/mingwX64/my lib-cinterop-ответ/default/manifest",
        )
        val cinteropKlibs = archive.platformKlibs("mingwX64")!!.cinteropKlibs

        assertEquals(
            [
                "names-mingwX64-.._.._escaped.klib",
                "names-mingwX64-first_second.klib",
                "names-mingwX64-a_b_c.klib",
                "names-mingwX64-my_lib-cinterop-_____.klib",
            ],
            cinteropKlibs.map { it.targetFileName },
        )
        assertEquals(setOf("default/manifest"), archive.repack(cinteropKlibs[3]).entryNames())
    }

    /**
     * This test checks that a cinterop klib is found by the paths of its entries, even when the archive has
     * no entry of its directory, and that a file directly inside the cinterop directory of a platform isn't a klib.
     */
    @Test
    fun `cinterop klibs are found by entry paths`() {
        val archive = mingwX64Archive(
            "paths",
            "cinterop/mingwX64/paths-cinterop-answer/default/manifest",
            "cinterop/mingwX64/stray-file",
        )
        val cinteropKlib = archive.platformKlibs("mingwX64")!!.cinteropKlibs.single()

        assertEquals("paths-mingwX64-paths-cinterop-answer.klib", cinteropKlib.targetFileName)
    }

    /**
     * The file [relativePath] of the published test publications, e.g. `kar-sample/1.2.0/kar-sample-1.2.0.kar.xz`,
     * downloaded into the directory of this test.
     */
    private fun fixtureFile(relativePath: String): Path {
        val file = fixtureFilesDir / groupDirectory / relativePath
        if (!file.exists()) {
            file.createParentDirectories()
            download("$PUBLICATIONS_REPOSITORY/$groupDirectory/$relativePath", file)
        }
        return file
    }

    /**
     * Downloads with redirects followed: the repository answers a download request with a redirect.
     */
    private val httpClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()

    /**
     * Downloads [url] into [file], and rejects the error page a repository returns instead of a
     * missing file.
     */
    private fun download(url: String, file: Path) {
        val request = HttpRequest.newBuilder(URI(url)).GET().build()
        val response = httpClient.send(request, HttpResponse.BodyHandlers.ofFile(file))
        if (response.statusCode() != 200) {
            file.deleteExisting()
            error("Downloading $url failed: HTTP ${response.statusCode()}")
        }
    }

    /**
     * Returns the archive decompressed from the fixture file [compressedResource] into `<name>.kar`,
     * as the published `<name>.kar.xz` is decompressed.
     */
    private fun decompressed(compressedResource: String): KotlinArchive {
        val name = compressedResource.substringAfterLast('/').removeSuffix(".kar.xz")
        val decompressed = tempDir.resolve("$name.kar")
        KotlinArchive.decompressKarXz(fixtureFile(compressedResource), decompressed)
        return KotlinArchive(decompressed)
    }

    private fun karSample(): KotlinArchive = decompressed(KAR_SAMPLE)

    /**
     * Returns the archive [name] with the `mingwX64` platform klib and the entries [cinteropEntries].
     */
    private fun mingwX64Archive(name: String, vararg cinteropEntries: String): KotlinArchive {
        val path = tempDir.resolve("$name.kar")
        ZipOutputStream(path.outputStream()).use { zip ->
            for (entry in ["platform/mingwX64/default/manifest"] + cinteropEntries) {
                zip.putNextEntry(ZipEntry(entry))
                zip.closeEntry()
            }
        }
        return KotlinArchive(path)
    }

    /**
     * Returns the message of the error of decompressing the file [fileName] with the content [content].
     */
    private fun decompressionError(fileName: String, content: ByteArray): String? {
        val compressed = tempDir.resolve(fileName)
        compressed.writeBytes(content)
        return assertFailsWith<InvalidKotlinArchiveException> {
            KotlinArchive.decompressKarXz(compressed, tempDir.resolve("decompressed.kar"))
        }.message
    }

    /**
     * Returns the header of an xz stream with the integrity check [checkId]:
     * the magic bytes, the stream flags (a zero byte and the check ID), and the CRC32 of the flags, little-endian.
     */
    private fun xzStreamHeader(checkId: Int): ByteArray {
        val streamFlags = byteArrayOf(0, checkId.toByte())
        val crc = CRC32().apply { update(streamFlags) }.value.toInt()
        return XZ_MAGIC + streamFlags + ByteArray(4) { (crc shr (8 * it)).toByte() }
    }

    /**
     * Writes the directory of [directory] into a new zip file named after its target file name.
     */
    private fun KotlinArchive.repack(directory: ArchiveDirectory): Path {
        val file = tempDir.resolve("repacked").createDirectories().resolve(directory.targetFileName)
        path.useZipFile { zip ->
            ZipOutputStream(file.outputStream()).use { zip.copyZipDirectoryTo(directory.directory, it) }
        }
        return file
    }

    private fun String.variantsWithFile(fileUrl: String): List<String> =
        Json.parseToJsonElement(this).jsonObject.getValue("variants").jsonArray
            .map { it.jsonObject }
            .filter { variant ->
                variant["files"]?.jsonArray.orEmpty().any { it.jsonObject["url"]?.jsonPrimitive?.content == fileUrl }
            }
            .map { it.getValue("name").jsonPrimitive.content }

    private fun Path.entryNames(): Set<String> = useZipFile { zip -> zip.entries().asSequence().map { it.name }.toSet() }

    private companion object {
        /** The group of the test publications, as a path inside the repository. */
        val groupDirectory = "org.jetbrains.amper.test".replace(".", "/")

        /**
         * The Maven repository the publications are published into by the Gradle test projects,
         * see the README of the test projects.
         */
        const val PUBLICATIONS_REPOSITORY = "https://cache-redirector.jetbrains.com/packages.jetbrains.team/maven/p/amper/amper"

        const val KAR_SAMPLE = "kar-sample/1.2.0/kar-sample-1.2.0.kar.xz"

        /**
         * The bytes an xz stream starts with: `FD`, `7zXZ` and `00`.
         */
        val XZ_MAGIC = byteArrayOf(0xFD.toByte()) + "7zXZ".encodeToByteArray() + byteArrayOf(0)
    }
}
