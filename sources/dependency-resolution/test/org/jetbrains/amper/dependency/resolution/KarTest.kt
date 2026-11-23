/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.dependency.resolution

import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics
import org.jetbrains.amper.dependency.resolution.diagnostics.Severity
import org.jetbrains.amper.dependency.resolution.diagnostics.SimpleMessage
import org.jetbrains.amper.test.dr.toMavenNode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.*
import java.util.zip.ZipFile
import kotlin.io.path.copyToRecursively
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.div
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Resolution of libraries published in the KAR (Kotlin Archive) format: the native, JS and Wasm klibs
 * of the library are packed into a single xz-compressed archive, and the root module declares
 * the variants of all platforms itself, there are no platform modules for them.
 *
 * The publication is real, produced by the Kotlin Gradle plugin from the fixture project in
 * `sources/libraries/kotlin-archive/testResources/kar-sample` and installed into a fresh
 * mavenLocal repository by each test.
 */
class KarTest : BaseDRTest() {

    /** The fixture publication of the KAR sample, see the README in this directory. */
    private val karFixtureRepositoryPath: Path = testDataPath / "kar" / "repository"

    @TempDir
    lateinit var tmpDir: Path

    /**
     * A variant of a KAR library declares the own capability of the root module next to the capability
     * of the platform module it replaces (`kar-sample-mingwx64` here). The two capabilities describe
     * the same library, so the variant is accepted, and the download stage replaces the archive
     * with the files of the platform extracted from it.
     */
    @Test
    fun `valid KAR publication is resolved from mavenLocal`() = runDrTest {
        val root = rootOfKarPublicationInMavenLocal(
            "org.jetbrains.amper.test:kar-sample:2.0",
            setOf(ResolutionPlatform.MINGW_X64),
        )

        doTest(
            root,
            transitive = false,
            expected = """
                root
                ╰─── org.jetbrains.amper.test:kar-sample:2.0
            """.trimIndent(),
        )

        downloadAndAssertFiles(
            [
                "kar-sample-2.0-mingwX64-kar-sample-cinterop-answer.klib",
                "kar-sample-2.0-mingwX64.klib",
                "kar-sample-2.0-mingwX64.kotlin_resources.zip",
            ],
            root,
        )

        // The variant with the KMP resources of the target points to the same archive
        // and declares the same pair of capabilities, so it is accepted too, and the resources
        // extracted from the archive replace it.
        val karSample = root.children.single() as MavenDependencyNode
        assertEquals(
            ["kar-sample-2.0-mingwX64.kotlin_resources.zip"],
            karSample.dependency.kmpResourcesFiles.mapNotNull { it.path?.name },
        )
    }

    /**
     * The same archive can be declared by several file entries, in one variant or in several of them:
     * the files extracted from it replace it once, not once per entry.
     */
    @Test
    fun `archive entries are replaced with extracted files once`() = runDrTest {
        val root = rootOfKarPublicationInMavenLocal(
            "org.jetbrains.amper.test:kar-sample:2.0",
            setOf(ResolutionPlatform.MINGW_X64),
            mutateModuleMetadata = {
                it.withDuplicatedArchiveFileOf("mingwX64ApiElements-published")
                    .withDuplicatedArchiveFileOf("mingwX64ResourcesElements-published")
            },
        )

        doTest(root, verifyMessages = false, transitive = false)
        val karSample = root.children.single() as MavenDependencyNodeWithContext
        karSample.downloadDependencies()

        // The files are asserted raw, not through a helper that deduplicates them.
        assertEquals(
            ["kar-sample-2.0-mingwX64.klib", "kar-sample-2.0-mingwX64-kar-sample-cinterop-answer.klib"],
            karSample.dependency.files().mapNotNull { it.path?.name },
        )
        assertEquals(
            ["kar-sample-2.0-mingwX64.kotlin_resources.zip"],
            karSample.dependency.kmpResourcesFiles.mapNotNull { it.path?.name },
        )
    }

    /**
     * The Kotlin Archive is an intermediate format: it never appears among the files of the library,
     * not even before the download stage, when there is nothing extracted yet to take its place.
     */
    @Test
    fun `archive never appears among the files`() = runDrTest {
        val root = rootOfKarPublicationInMavenLocal(
            "org.jetbrains.amper.test:kar-sample:2.0",
            setOf(ResolutionPlatform.MINGW_X64),
        )

        doTest(root, verifyMessages = false, transitive = false)

        val karSample = root.children.single() as MavenDependencyNode
        val files = karSample.dependency.files(withSources = true) + karSample.dependency.kmpResourcesFiles
        assertTrue(files.filterIsInstance<DependencyFileImpl>().none { it.fileName.endsWith(".kar.xz") })
    }

    /**
     * The compression attribute is what ties the capability pair to the KAR publication:
     * with the attribute stripped from the variant (the other variants keep theirs),
     * the pair it declares is a foreign capability, and the library is rejected.
     */
    @Test
    fun `variant without compression attribute is rejected`() = runDrTest {
        val root = rootOfKarPublicationInMavenLocal(
            "org.jetbrains.amper.test:kar-sample:2.0",
            setOf(ResolutionPlatform.IOS_ARM64),
            mutateModuleMetadata = { it.withoutCompressionAttributeOf("iosArm64ApiElements-published") },
        )

        doTest(root, verifyMessages = false, transitive = false)
        assertTheOnlyNonInfoMessage(root, DependencyResolutionDiagnostics.UnsupportedCapabilities)
    }

    /**
     * The pair is recognized by its shape alone: the second capability of the same publication,
     * named after the root module. Its suffix is not cross-checked against the platform of the variant,
     * so a capability not matching the platform still lets the library resolve.
     */
    @Test
    fun `capability with a non-platform suffix is accepted`() = runDrTest {
        val root = rootOfKarPublicationInMavenLocal(
            "org.jetbrains.amper.test:kar-sample:2.0",
            setOf(ResolutionPlatform.IOS_ARM64),
            mutateModuleMetadata = { it.withRenamedReplacedCapability("iosArm64ApiElements-published") },
        )

        doTest(
            root,
            transitive = false,
            expected = """
                root
                ╰─── org.jetbrains.amper.test:kar-sample:2.0
            """.trimIndent(),
        )
    }

    /**
     * The klibs of the resolved platform, with its cinterop klibs, are extracted from the archive and replace
     * it among the files. The KMP resources of the platform are extracted as the legacy resources archive,
     * the sources jar is published next to the archive and is used as is.
     */
    @Test
    fun `klibs of the platform are extracted from the archive`() = runDrTest {
        val root = rootOfKarPublicationInMavenLocal(
            "org.jetbrains.amper.test:kar-sample:2.0",
            setOf(ResolutionPlatform.LINUX_X64),
        )

        doTest(root, transitive = false)
        downloadAndAssertFiles(
            [
                "kar-sample-2.0-linuxX64-kar-sample-cinterop-answer.klib",
                "kar-sample-2.0-linuxX64.klib",
                "kar-sample-2.0-linuxX64.kotlin_resources.zip",
                "kar-sample-2.0-sources.jar",
            ],
            root,
            withSources = true,
        )

        val karSample = root.children.single() as MavenDependencyNode
        assertEquals(
            ["kar-sample-2.0-linuxX64.kotlin_resources.zip"],
            karSample.dependency.kmpResourcesFiles.mapNotNull { it.path?.name },
        )
    }

    /**
     * The sources of a KAR publication are published as one jar shared by the sources variants of all
     * platforms, with the sources of every source set of the library inside, also of the other
     * platforms. The single-platform resolution returns the jar as is, as it does for a legacy KMP
     * library: the sources of the resolved platform are picked up from it.
     */
    @Test
    fun `platform sources are picked up from the all-in-one jar`() = runDrTest {
        val root = rootOfKarPublicationInMavenLocal(
            "org.jetbrains.amper.test:kar-sample:2.0",
            setOf(ResolutionPlatform.LINUX_X64),
        )

        doTest(root, transitive = false)
        downloadAndAssertFiles(
            [
                "kar-sample-2.0-linuxX64-kar-sample-cinterop-answer.klib",
                "kar-sample-2.0-linuxX64.klib",
                "kar-sample-2.0-linuxX64.kotlin_resources.zip",
                "kar-sample-2.0-sources.jar",
            ],
            root,
            withSources = true,
        )

        val karSample = root.children.single() as MavenDependencyNode
        val sourcesJar = karSample.dependency.files(withSources = true)
            .filterIsInstance<DependencyFileImpl>()
            .single { it.fileName == "kar-sample-2.0-sources.jar" }
            .getPath()
        assertNotNull(sourcesJar)
        val entries = sourcesJar.entryNames()
        // The sources of the resolved platform are picked up from the jar of all of them:
        assertTrue("linuxX64Main/LinuxAnswer.kt" in entries)
        // The jar holds the sources of every platform, not only of the resolved one:
        assertTrue("mingwX64Main/MingwAnswer.kt" in entries)
        assertTrue("iosArm64Main/IosAnswer.kt" in entries)
        assertTrue("jsMain/JsAnswer.kt" in entries)
        assertTrue("wasmJsMain/WasmAnswer.kt" in entries)
    }

    /**
     * The klibs of JS and of Wasm are extracted from the archive the same way as the native ones.
     */
    @Test
    fun `js and wasm klibs are extracted from the archive`() = runDrTest {
        val jsRoot = rootOfKarPublicationInMavenLocal(
            "org.jetbrains.amper.test:kar-sample:2.0",
            setOf(ResolutionPlatform.JS),
        )
        val wasmRoot = rootOfKarPublicationInMavenLocal(
            "org.jetbrains.amper.test:kar-sample:2.0",
            setOf(ResolutionPlatform.WASM_JS),
        )

        doTest(jsRoot, transitive = false)
        doTest(wasmRoot, transitive = false)
        downloadAndAssertFiles(["kar-sample-2.0-js.klib", "kar-sample-2.0-js.kotlin_resources.zip"], jsRoot)
        downloadAndAssertFiles(["kar-sample-2.0-wasmJs.klib", "kar-sample-2.0-wasmJs.kotlin_resources.zip"], wasmRoot)
    }

    /**
     * The JVM target stays published as a separate module: the resolution goes through `available-at`
     * and the archive is not downloaded at all.
     */
    @Test
    fun `jvm library is resolved through available-at`() = runDrTest {
        val root = rootOfKarPublicationInMavenLocal(
            "org.jetbrains.amper.test:kar-sample:2.0",
            setOf(ResolutionPlatform.JVM),
        )

        doTest(root, transitive = false)
        downloadAndAssertFiles(["kar-sample-jvm-2.0.jar"], root)
    }

    /**
     * An archive published without the klibs of the resolved platform is incomplete:
     * the variant points to the archive, but there is nothing to extract,
     * so the library is reported and has no files.
     */
    @Test
    fun `incomplete archive is reported for the missing platform`() = runDrTest {
        val root = rootOfKarPublicationInMavenLocal(
            "org.jetbrains.amper.test:kar-incomplete-sample:1.0",
            setOf(ResolutionPlatform.IOS_ARM64),
        )

        doTest(root, verifyMessages = false, transitive = false)
        downloadAndAssertFiles([], root)
        assertTheOnlyNonInfoMessage(root, DependencyResolutionDiagnostics.IncompleteKotlinArchive)
    }

    /**
     * A publication has the single Kotlin Archive with the files of all its platforms, so every variant
     * points to the same file. A library resolving two distinct archives is malformed: it is reported
     * and has no files instead of being resolved with an arbitrary one of them.
     */
    @Test
    fun `several archives are rejected`() = runDrTest {
        val root = rootOfKarPublicationInMavenLocal(
            "org.jetbrains.amper.test:kar-sample:2.0",
            setOf(ResolutionPlatform.LINUX_X64),
            mutateModuleMetadata = { it.withRenamedArchiveUrlOf("linuxX64ResourcesElements-published") },
        )

        doTest(root, verifyMessages = false, transitive = false)
        downloadAndAssertFiles([], root)
        assertTheOnlyNonInfoMessage(root, DependencyResolutionDiagnostics.SeveralKotlinArchives)
    }

    /**
     * A failed download of the archive is attempted once: a later download cycle (the sources are
     * downloaded in a cycle of their own, the archive has nothing to do with them) doesn't try the
     * archive again, so the library is reported about it once and has no files.
     */
    @Test
    fun `failed archive download is attempted once`() = runDrTest {
        val root = rootOfKarPublicationInMavenLocal(
            "org.jetbrains.amper.test:kar-sample:2.0",
            setOf(ResolutionPlatform.LINUX_X64),
            mutateRepository = { repository ->
                repository.resolve("org/jetbrains/amper/test/kar-sample/2.0/kar-sample-2.0.kar.xz").deleteExisting()
            },
        )

        doTest(root, verifyMessages = false, transitive = false)

        val karSample = root.children.single() as MavenDependencyNodeWithContext
        karSample.downloadDependencies()
        val failures = karSample.messages.filter { it.severity > Severity.INFO }
        assertTrue(failures.isNotEmpty(), "The failed archive download must be reported")

        karSample.downloadDependencies(downloadSources = true)
        assertEquals(failures, karSample.messages.filter { it.severity > Severity.INFO })
    }

    /**
     * An archive that can't be decompressed, e.g., an error page saved by a repository in place of the file,
     * is reported as invalid: with the name of the archive and the reason of the failure, and the library
     * has no files.
     */
    @Test
    fun `invalid archive is reported with the reason`() = runDrTest {
        val root = rootOfKarPublicationInMavenLocal(
            "org.jetbrains.amper.test:kar-sample:2.0",
            setOf(ResolutionPlatform.LINUX_X64),
            mutateRepository = { repository ->
                repository.resolve("org/jetbrains/amper/test/kar-sample/2.0/kar-sample-2.0.kar.xz")
                    .writeText("not an xz file")
            },
        )

        doTest(root, verifyMessages = false, transitive = false)
        downloadAndAssertFiles([], root)
        val message = assertTheOnlyNonInfoMessage(root, DependencyResolutionDiagnostics.InvalidKotlinArchive)
        val simpleMessage = assertIs<SimpleMessage>(message)
        assertEquals("The Kotlin Archive kar-sample-2.0.kar.xz is invalid", simpleMessage.text)
        assertEquals(
            "reason: org.jetbrains.kotlin.archive.InvalidKotlinArchiveException: kar-sample-2.0.kar.xz: it isn't an xz file",
            simpleMessage.extra,
        )
    }

    /**
     * In the multiplatform context, the source sets of the library are repacked from the `metadata/`
     * directory of the archive: the source sets shared by the requested platforms, with the cinterop
     * metadata directory.
     */
    @Test
    fun `multiplatform source sets are repacked from the archive`() = runDrTest {
        val root = rootOfKarPublicationInMavenLocal(
            "org.jetbrains.amper.test:kar-sample:2.0",
            setOf(ResolutionPlatform.LINUX_X64, ResolutionPlatform.MINGW_X64),
        )

        doTest(root, verifyMessages = false, transitive = false)
        downloadAndAssertFiles(
            [
                "kar-sample-commonMain-2.0.klib",
                "kar-sample-desktopMain-2.0.klib",
                "kar-sample-nativeMain-2.0.klib",
                "org.jetbrains.amper.test_kar-sample-cinterop-answer.klib",
            ],
            root,
        )
    }

    /**
     * Creates the root of the resolution of the KAR publication with the given [coordinates] for the given
     * [platforms], with the fixture repository installed into a fresh mavenLocal.
     * With [mutateModuleMetadata], the installed Gradle module metadata is replaced with its result.
     * With [mutateRepository], the installed mavenLocal is modified, e.g., an artifact is removed from it.
     */
    private fun rootOfKarPublicationInMavenLocal(
        coordinates: String,
        platforms: Set<ResolutionPlatform>,
        mutateModuleMetadata: ((String) -> String)? = null,
        mutateRepository: (Path) -> Unit = {},
    ): RootDependencyNodeWithContext {
        val testCacheRoot = (tmpDir / UUID.randomUUID().toString().substring(0, 8)).createDirectories()
        val mavenLocal = MavenLocalRepository(testCacheRoot / ".m2.test")
        karFixtureRepositoryPath.copyToRecursively(
            mavenLocal.repository.createDirectories(),
            followLinks = false,
            overwrite = false,
        )
        mutateRepository(mavenLocal.repository)

        mutateModuleMetadata?.let { mutate ->
            val parts = coordinates.split(":")
            val moduleFile = mavenLocal.repository /
                    parts[0].split(".").joinToString("/") / parts[1] / parts[2] /
                    "${parts[1]}-${parts[2]}.module"
            moduleFile.writeText(mutate(moduleFile.readText()))
        }

        val context = context(
            platform = platforms,
            repositories = [MAVEN_LOCAL],
            cacheBuilder = mavenLocalCacheBuilder(testCacheRoot, mavenLocal),
        )
        return RootDependencyNodeWithContext(
            children = [coordinates.toMavenNode(context)],
            templateContext = context,
        )
    }

    /** The compression attribute entry in the fixture module metadata. */
    private val compressionMethodAttribute = "\"org.jetbrains.kotlin.kar.compression.method\": \"xz\","

    /**
     * Removes the compression attribute entry from the variant with the given [variantName]
     * in the module metadata text.
     */
    private fun String.withoutCompressionAttributeOf(variantName: String): String {
        val variantStart = indexOf("\"$variantName\"")
        require(variantStart >= 0) { "No variant $variantName in the fixture module metadata" }
        val attributeStart = indexOf(compressionMethodAttribute, variantStart)
        require(attributeStart >= 0) { "No compression attribute in the variant $variantName" }
        return removeRange(attributeStart, attributeStart + compressionMethodAttribute.length)
    }

    /**
     * Renames the platform-specific capability of the variant with the given [variantName]
     * in the module metadata text, so that it no longer matches the platform of the variant.
     */
    private fun String.withRenamedReplacedCapability(variantName: String): String {
        val variantStart = indexOf("\"$variantName\"")
        require(variantStart >= 0) { "No variant $variantName in the fixture module metadata" }
        val capability = "\"kar-sample-iosarm64\""
        val capabilityStart = indexOf(capability, variantStart)
        require(capabilityStart >= 0) { "No replaced capability in the variant $variantName" }
        return replaceRange(capabilityStart, capabilityStart + capability.length, "\"kar-sample-json\"")
    }

    /**
     * Renames the url of the Kotlin Archive in the variant with the given [variantName] in the module
     * metadata text, so that the library resolves two distinct archives instead of the single one
     * every variant points to.
     */
    private fun String.withRenamedArchiveUrlOf(variantName: String): String {
        val variantStart = indexOf("\"$variantName\"")
        require(variantStart >= 0) { "No variant $variantName in the fixture module metadata" }
        val url = "\"url\": \"kar-sample-2.0.kar.xz\""
        val urlStart = indexOf(url, variantStart)
        require(urlStart >= 0) { "No archive url in the variant $variantName" }
        return replaceRange(urlStart, urlStart + url.length, "\"url\": \"kar-sample-2.0-copy.kar.xz\"")
    }

    /**
     * Duplicates the file entry of the Kotlin Archive in the variant with the given [variantName]
     * in the module metadata text, so that several entries point to the same archive.
     */
    private fun String.withDuplicatedArchiveFileOf(variantName: String): String {
        val variantStart = indexOf("\"$variantName\"")
        require(variantStart >= 0) { "No variant $variantName in the fixture module metadata" }
        val filesStart = indexOf("\"files\"", variantStart)
        require(filesStart >= 0) { "No files in the variant $variantName" }
        val filesOpen = indexOf('[', filesStart)
        val filesClose = indexOf(']', filesOpen)
        val fileEntry = substring(filesOpen + 1, filesClose)
        require(fileEntry.contains("kar-sample-2.0.kar.xz")) { "No archive entry in the variant $variantName" }
        return substring(0, filesClose) + ",$fileEntry" + substring(filesClose)
    }

    private fun Path.entryNames(): Set<String> =
        ZipFile(toFile()).use { zip -> zip.entries().asSequence().map { it.name }.toSet() }

    /**
     * Amper-like configuration of repositories with a custom mavenLocal location.
     */
    private fun mavenLocalCacheBuilder(
        cacheRoot: Path,
        customMavenLocalRepository: MavenLocalRepository,
    ): FileCacheBuilder.() -> Unit = {
        amperCache = cacheRoot
        localRepository = MavenLocalRepository(cacheRoot / ".m2.cache.test")
        readOnlyExternalRepositories = []
        mavenLocalRepository = customMavenLocalRepository
    }
}
