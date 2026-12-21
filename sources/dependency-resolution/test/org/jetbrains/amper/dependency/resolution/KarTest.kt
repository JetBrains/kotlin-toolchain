/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.dependency.resolution

import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics
import org.jetbrains.amper.dependency.resolution.diagnostics.Severity
import org.jetbrains.amper.dependency.resolution.diagnostics.SimpleMessage
import org.jetbrains.amper.dependency.resolution.files.extractedFileLine
import org.jetbrains.amper.test.TempDirTestClassExtension
import org.jetbrains.amper.test.dr.toMavenNode
import org.jetbrains.kotlin.archive.KotlinArchive
import org.jetbrains.kotlin.archive.KotlinArchiveLayout
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.*
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.io.path.copyToRecursively
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.outputStream
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Resolution of libraries published in the KAR (Kotlin Archive) format: the native, JS and Wasm klibs
 * of the library are packed into a single xz-compressed archive, and the root module declares
 * the variants of all platforms itself, there are no platform modules for them.
 *
 * The publications are published once by the Gradle test projects in `testData/kar-gradle`, see the
 * README there for how to publish them again, and resolved into the repository of the class before
 * the tests run, see [KarPublications].
 */
class KarTest : BaseDRTest() {

    /** The repository of the KAR test publications resolved for this class, see [KarPublications]. */
    private suspend fun karFixtureRepositoryPath(): Path = KarPublications.repository(sharedTempDir.path)

    /**
     * Resolves the publications into the repository of the class before the tests, so the first test
     * doesn't pay the resolution.
     */
    @BeforeEach
    suspend fun resolvePublications() {
        KarPublications.repository(sharedTempDir.path)
    }

    @TempDir
    lateinit var tmpDir: Path

    /**
     * A variant of a KAR library declares the own capability of the root module next to the capability
     * of the platform module it replaces (`kar-sample-mingwx64` here). The two capabilities describe
     * the same library, so the variant is accepted, and the download stage replaces the archive
     * with the files of the platform extracted from it.
     */
    @Test
    fun `valid KAR publication is resolved`() = runDrTest {
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.MINGW_X64),
        )

        doTest(
            root,
            transitive = false,
            expected = """
                root
                ╰─── org.jetbrains.amper.test:kar-sample:1.2.0
            """.trimIndent(),
        )

        downloadAndAssertFiles(
            [
                "kar-sample-1.2.0-mingwX64-kar-sample-cinterop-answer.klib",
                "kar-sample-1.2.0-mingwX64.klib",
                "kar-sample-1.2.0-mingwX64.kotlin_resources.zip",
            ],
            root,
        )

        // The variant with the KMP resources of the target points to the same archive
        // and declares the same pair of capabilities, so it is accepted too, and the resources
        // extracted from the archive replace it.
        val karSample = root.children.single() as MavenDependencyNode
        assertEquals(
            ["kar-sample-1.2.0-mingwX64.kotlin_resources.zip"],
            karSample.dependency.kmpResourcesFiles.mapNotNull { it.resolvedPath?.name },
        )
    }

    /**
     * The same archive can be declared by several file entries, in one variant or in several of them:
     * the files extracted from it replace it once, not once per entry.
     */
    @Test
    fun `archive entries are replaced with extracted files once`() = runDrTest {
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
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
            ["kar-sample-1.2.0-mingwX64.klib", "kar-sample-1.2.0-mingwX64-kar-sample-cinterop-answer.klib"],
            karSample.dependency.files().mapNotNull { it.resolvedPath?.name },
        )
        assertEquals(
            ["kar-sample-1.2.0-mingwX64.kotlin_resources.zip"],
            karSample.dependency.kmpResourcesFiles.mapNotNull { it.resolvedPath?.name },
        )
    }

    /**
     * The Kotlin Archive is an intermediate format: it never appears among the files of the library,
     * not even before the download stage, when there is nothing extracted yet to take its place.
     */
    @Test
    fun `archive never appears among the files`() = runDrTest {
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.MINGW_X64),
        )

        doTest(root, verifyMessages = false, transitive = false)

        val karSample = root.children.single() as MavenDependencyNode
        val files = karSample.dependency.files(withSources = true) + karSample.dependency.kmpResourcesFiles
        assertTrue(files.filterIsInstance<DependencyFileImpl>().none { it.fileName.endsWith(".kar.xz") })
    }

    /**
     * A LOCAL resolution of a fresh graph picks up the files that a previous full resolution extracted
     * from the Kotlin Archive: nothing is downloaded, and every file is reachable from the graph
     * with a resolved path to an existing local file.
     */
    @Test
    fun `local resolution picks up files extracted from the archive before`() = runDrTest {
        val testCacheRoot = (tmpDir / UUID.randomUUID().toString().substring(0, 8)).createDirectories()
        // Both resolutions share the repository and the local storage, like two resolutions of one project do.
        val repository = (testCacheRoot / ".m2.test").createDirectories()
        karFixtureRepositoryPath().copyToRecursively(repository, followLinks = false, overwrite = false)
        val mavenLocalRepository = MavenLocalRepository(repository)
        val coordinates = "org.jetbrains.amper.test:kar-sample:1.2.0"

        fun freshRoot(): RootDependencyNodeWithContext {
            val context = Context {
                scope = ResolutionScope.COMPILE
                platforms = setOf(ResolutionPlatform.MINGW_X64)
                repositories = [MAVEN_LOCAL]
                cache = mavenLocalCacheBuilder(testCacheRoot, mavenLocalRepository)
            }
            return RootDependencyNodeWithContext(
                children = [coordinates.toMavenNode(context)],
                templateContext = context,
            )
        }

        // The full resolution downloads the archive and extracts the files of the platform from it.
        val networkRoot = freshRoot()
        Resolver().buildGraph(networkRoot, transitive = false)
        Resolver().downloadDependencies(networkRoot)
        val networkKarSample = networkRoot.children.single() as MavenDependencyNode
        val networkFiles = networkKarSample.dependency.files() + networkKarSample.dependency.kmpResourcesFiles
        assertTrue(networkFiles.isNotEmpty())

        val localRoot = freshRoot()
        Resolver().buildGraph(localRoot, ResolutionLevel.LOCAL, transitive = false)
        Resolver().downloadDependencies(localRoot, ResolutionLevel.LOCAL)

        val karSample = localRoot.children.single() as MavenDependencyNode
        val localFiles = karSample.dependency.files() + karSample.dependency.kmpResourcesFiles
        assertEquals(
            networkFiles.mapNotNull { it.resolvedPath?.name }.sorted(),
            localFiles.mapNotNull { it.resolvedPath?.name }.sorted(),
            "The LOCAL resolution must pick up the files extracted by the full resolution",
        )
        assertTrue(localFiles.all { it.resolvedPath?.exists() == true },
            "Every file of the LOCAL resolution must be resolved to an existing local file")

        val errors = localRoot.distinctBfsSequence()
            .flatMap { it.messages }
            .filter { it.severity >= Severity.ERROR }
            .map { it.message }
            .toList()
        assertEquals([], errors)
    }

    /**
     * The compression attribute is what ties the capability pair to the KAR publication:
     * with the attribute stripped from the variant (the other variants keep theirs),
     * the pair it declares is a foreign capability, and the library is rejected.
     */
    @Test
    fun `variant without compression attribute is rejected`() = runDrTest {
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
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
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.IOS_ARM64),
            mutateModuleMetadata = { it.withRenamedReplacedCapability("iosArm64ApiElements-published") },
        )

        doTest(
            root,
            transitive = false,
            expected = """
                root
                ╰─── org.jetbrains.amper.test:kar-sample:1.2.0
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
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.LINUX_X64),
        )

        doTest(root, transitive = false)
        downloadAndAssertFiles(
            [
                "kar-sample-1.2.0-linuxX64-kar-sample-cinterop-answer.klib",
                "kar-sample-1.2.0-linuxX64.klib",
                "kar-sample-1.2.0-linuxX64.kotlin_resources.zip",
                "kar-sample-1.2.0-sources.jar",
            ],
            root,
            withSources = true,
        )

        val karSample = root.children.single() as MavenDependencyNode
        assertEquals(
            ["kar-sample-1.2.0-linuxX64.kotlin_resources.zip"],
            karSample.dependency.kmpResourcesFiles.mapNotNull { it.resolvedPath?.name },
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
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.LINUX_X64),
        )

        doTest(root, transitive = false)
        downloadAndAssertFiles(
            [
                "kar-sample-1.2.0-linuxX64-kar-sample-cinterop-answer.klib",
                "kar-sample-1.2.0-linuxX64.klib",
                "kar-sample-1.2.0-linuxX64.kotlin_resources.zip",
                "kar-sample-1.2.0-sources.jar",
            ],
            root,
            withSources = true,
        )

        val karSample = root.children.single() as MavenDependencyNode
        val sourcesJar = karSample.dependency.files(withSources = true)
            .filterIsInstance<DependencyFileImpl>()
            .single { it.fileName == "kar-sample-1.2.0-sources.jar" }
            .getOrResolvePath()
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
        val jsRoot = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.JS),
        )
        val wasmRoot = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.WASM_JS),
        )

        doTest(jsRoot, transitive = false)
        doTest(wasmRoot, transitive = false)
        downloadAndAssertFiles(["kar-sample-1.2.0-js.klib", "kar-sample-1.2.0-js.kotlin_resources.zip"], jsRoot)
        downloadAndAssertFiles(["kar-sample-1.2.0-wasmJs.klib", "kar-sample-1.2.0-wasmJs.kotlin_resources.zip"], wasmRoot)
    }

    /**
     * The JVM target stays published as a separate module: the resolution goes through `available-at`
     * and the archive is not downloaded at all.
     */
    @Test
    fun `jvm library is resolved through available-at`() = runDrTest {
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.JVM),
        )

        doTest(root, transitive = false)
        downloadAndAssertFiles(["kar-sample-jvm-1.2.0.jar"], root)
    }

    /**
     * An archive published without the klibs of the resolved platform is incomplete:
     * the variant points to the archive, but there is nothing to extract,
     * so the library is reported and has no files.
     */
    @Test
    fun `incomplete archive is reported for the missing platform`() = runDrTest {
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-incomplete-sample:1.1.0",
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
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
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
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.LINUX_X64),
            mutateRepository = { repository ->
                repository.resolve("org/jetbrains/amper/test/kar-sample/1.2.0/kar-sample-1.2.0.kar.xz").deleteExisting()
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
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.LINUX_X64),
            mutateRepository = { repository ->
                repository.resolve("org/jetbrains/amper/test/kar-sample/1.2.0/kar-sample-1.2.0.kar.xz")
                    .writeText("not an xz file")
            },
        )

        doTest(root, verifyMessages = false, transitive = false)
        downloadAndAssertFiles([], root)
        val message = assertTheOnlyNonInfoMessage(root, DependencyResolutionDiagnostics.InvalidKotlinArchive)
        val simpleMessage = assertIs<SimpleMessage>(message)
        assertEquals("The Kotlin Archive kar-sample-1.2.0.kar.xz is invalid", simpleMessage.text)
        assertEquals(
            "reason: org.jetbrains.kotlin.archive.InvalidKotlinArchiveException: kar-sample-1.2.0.kar.xz: it isn't an xz file",
            simpleMessage.extra,
        )
    }

    /**
     * DR extracts the files of the archive into a directory named after the sha1 hash of the archive.
     * DR ignores a sha1 in the module metadata that isn't a hex string, for example, a path outside of the cache.
     */
    @Test
    fun `archive with non-hex sha1 is extracted into cache`() = runDrTest {
        val outside = tmpDir / "outside of the cache with a name longer than a sha1 hash"
        val platformDirectory = (outside / "1/mingwX64").createDirectories()
        (platformDirectory / "marker.txt").writeText("marker")
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.MINGW_X64),
            mutateModuleMetadata = { it.withEverySha1ReplacedWith(outside.invariantSeparatorsPathString) },
        )

        doTest(root, verifyMessages = false, transitive = false)
        downloadAndAssertFiles(
            [
                "kar-sample-1.2.0-mingwX64-kar-sample-cinterop-answer.klib",
                "kar-sample-1.2.0-mingwX64.klib",
                "kar-sample-1.2.0-mingwX64.kotlin_resources.zip",
            ],
            root,
        )
        assertEquals(["marker.txt"], platformDirectory.listDirectoryEntries().map { it.name })
    }

    /**
     * DR names a repacked source set file after the source set.
     */
    @Test
    fun `source set name leading outside of cache is rejected`() = runDrTest {
        // In the path of the repacked file, `kar-sample-desktopMain` is 7 levels below the cache root.
        // 8 levels up is the parent of the cache root.
        val escapingName = "desktopMain/" + "../".repeat(8) + "outside/desktopMain"
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.LINUX_X64, ResolutionPlatform.MINGW_X64),
            mutateRepository = { repository ->
                repository.resolve("org/jetbrains/amper/test/kar-sample/1.2.0/kar-sample-1.2.0.kar.xz")
                    .renameMetadataDirectory("desktopMain", escapingName)
            },
        )

        doTest(root, verifyMessages = false, transitive = false)

        val message = assertTheOnlyNonInfoMessage(root, DependencyResolutionDiagnostics.InvalidValueInMetadata)
        assertContains(message.message, "'$escapingName'")
        assertFalse((tmpDir / "outside").exists(), "Nothing must be written outside of the cache")
    }

    /**
     * DR names a repacked cinterop file after its directory in the archive.
     */
    @Test
    fun `cinterop directory name leading outside of cache is rejected`() = runDrTest {
        // On Windows, `\` separates the segments of a path.
        // In the path of the repacked file, the directory of the cinterop files is 7 levels below the cache root.
        // The name adds 1 level, so 9 levels up is the parent of the cache root.
        val escapingName = "cinterop" + "\\..".repeat(9) + "\\outside\\cinterop"
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.LINUX_X64, ResolutionPlatform.MINGW_X64),
            mutateRepository = { repository ->
                repository.resolve("org/jetbrains/amper/test/kar-sample/1.2.0/kar-sample-1.2.0.kar.xz")
                    .renameMetadataDirectory("org.jetbrains.amper.test_kar-sample-cinterop-answer", escapingName)
            },
        )

        doTest(root, verifyMessages = false, transitive = false)

        val message = assertTheOnlyNonInfoMessage(root, DependencyResolutionDiagnostics.InvalidValueInMetadata)
        assertContains(message.message, "'$escapingName'")
        assertFalse((tmpDir / "outside").exists(), "Nothing must be written outside of the cache")
    }

    /**
     * In the multiplatform context, the source sets of the library are repacked from the `metadata/`
     * directory of the archive: the source sets shared by the requested platforms, with the cinterop
     * metadata directory.
     */
    @Test
    fun `multiplatform source sets are repacked from the archive`() = runDrTest {
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.LINUX_X64, ResolutionPlatform.MINGW_X64),
        )

        doTest(root, verifyMessages = false, transitive = false)
        downloadAndAssertFiles(
            [
                "kar-sample-commonMain-1.2.0.klib",
                "kar-sample-desktopMain-1.2.0.klib",
                "kar-sample-nativeMain-1.2.0.klib",
                "org.jetbrains.amper.test_kar-sample-cinterop-answer.klib",
            ],
            root,
        )
    }

    /**
     * The capabilities of the variants of a KAR publication describe the platform modules the publication
     * replaces. The library declares the module of the current platform as a child of itself, substituted
     * for the library, and the child carries the claim into the version selection of the module's key:
     * a legacy module met in the graph aligns to the claimed version and reuses the child from the
     * resolution cache, so it resolves as substituted. The claimed version of the module is never
     * published, so the node keeps the module and the version that were asked for, has no files of its
     * own, and its single child is the KAR library, which provides the files of the platform.
     */
    @Test
    fun `legacy js module is substituted by the KAR library`() = runDrTest {
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.JS),
            extraDependencies = ["org.jetbrains.amper.test:kar-sample-js:1.1.0" to setOf(ResolutionPlatform.JS)],
        )

        doTest(
            root,
            transitive = false,
            expected = """
                root
                ├─── org.jetbrains.amper.test:kar-sample:1.2.0
                ╰─── org.jetbrains.amper.test:kar-sample-js:1.1.0 -> 1.2.0 (substituted by org.jetbrains.amper.test:kar-sample:1.2.0)
                     ╰─── org.jetbrains.amper.test:kar-sample:1.2.0
            """.trimIndent(),
        )

        downloadAndAssertFiles(
            ["kar-sample-1.2.0-js.klib", "kar-sample-1.2.0-js.kotlin_resources.zip"],
            root,
        )
    }

    /**
     * The module name a KAR library claims is not published in the library's version: the name exists
     * for the library to take it over. A dependency on the claimed name at that version declares a
     * module that doesn't exist, and it takes the name before the library claims it, so the claim
     * withdraws, and the dependency is reported unresolved.
     */
    @Test
    fun `legacy js module of the same version is unresolved`() = runDrTest {
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.JS),
            extraDependencies = ["org.jetbrains.amper.test:kar-sample-js:1.2.0" to setOf(ResolutionPlatform.JS)],
        )

        doTest(root, verifyMessages = false, transitive = false)

        val legacyJsModule = root.children[1] as MavenDependencyNode
        assertNull(legacyJsModule.dependency.substitutedBy)
        assertTrue(legacyJsModule.dependency.messages.any { it.severity == Severity.ERROR })
    }

    /**
     * A build resolves every library in each of its contexts, like a library declared in a common
     * source set, resolved here for iOS and for JS. Each context claims the module of its own
     * platform: the legacy JS module of the JS context is substituted, while the iOS context has
     * no module to substitute. The files of both platforms are extracted from the archive.
     */
    @Test
    fun `legacy js module is substituted across contexts`() = runDrTest {
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.IOS_ARM64),
            extraDependencies = [
                "org.jetbrains.amper.test:kar-sample:1.2.0" to setOf(ResolutionPlatform.JS),
                "org.jetbrains.amper.test:kar-sample-js:1.1.0" to setOf(ResolutionPlatform.JS),
            ],
        )

        doTest(root, transitive = false)
        downloadAndAssertFiles(
            [
                "kar-sample-1.2.0-iosArm64.klib",
                "kar-sample-1.2.0-iosArm64.kotlin_resources.zip",
                "kar-sample-1.2.0-js.klib",
                "kar-sample-1.2.0-js.kotlin_resources.zip",
            ],
            root,
        )

        val legacyJsModule = root.children[2] as MavenDependencyNode
        assertEquals("org.jetbrains.amper.test:kar-sample:1.2.0", legacyJsModule.dependency.substitutedBy?.toPrettyString())
    }

    /**
     * A newer legacy module wins the whole library: it raises the library through the `component`
     * section of its module metadata, the library resolves as the legacy publication of that version,
     * and the claim of the KAR library disappears together with the library's archive identity.
     * The legacy module keeps its own files, no substitution happens.
     */
    @Test
    fun `newer legacy js module raises the library to its version`() = runDrTest {
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.JS),
            extraDependencies = ["org.jetbrains.amper.test:kar-sample-js:1.3.0" to setOf(ResolutionPlatform.JS)],
        )

        doTest(
            root,
            transitive = false,
            expected = """
                root
                ├─── org.jetbrains.amper.test:kar-sample:1.2.0 -> 1.3.0
                │    ╰─── org.jetbrains.amper.test:kar-sample-js:1.3.0
                │         ╰─── org.jetbrains.amper.test:kar-sample:1.3.0 (c)
                ╰─── org.jetbrains.amper.test:kar-sample-js:1.3.0 (*)
            """.trimIndent(),
        )

        downloadAndAssertFiles(["kar-sample-js-1.3.0.klib"], root)

        val library = root.children[0] as MavenDependencyNode
        assertEquals("1.3.0", library.dependency.version)
        val legacyJsModule = root.children[1] as MavenDependencyNode
        assertNull(legacyJsModule.dependency.substitutedBy)
        assertEquals(["kar-sample-js-1.3.0.klib"], legacyJsModule.dependency.files().mapNotNull { it.resolvedPath?.name })
    }

    /**
     * A standalone module that can't raise the library, since it is published with a pom only and points
     * at no root, keeps its version against the claim of the KAR library: the name it shares with the
     * library resolves at the version the archive doesn't provide, so the claim substitutes nothing.
     * The library is resolved with the JS files of both, and the defeated claim stays in the graph as
     * one more node of the name, aligned from the claimed version to the resolved one.
     */
    @Test
    fun `newer legacy js module is resolved next to the KAR library`() = runDrTest {
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.JS),
            extraDependencies = ["org.jetbrains.amper.test:kar-sample-js:1.3.0" to setOf(ResolutionPlatform.JS)],
            mutateRepository = { repository ->
                val legacyJsModule = repository.resolve("org/jetbrains/amper/test/kar-sample-js/1.3.0")
                (legacyJsModule / "kar-sample-js-1.3.0.module").deleteExisting()
                (legacyJsModule / "kar-sample-js-1.3.0.pom").writeText(
                    """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <project xmlns="http://maven.apache.org/POM/4.0.0">
                          <modelVersion>4.0.0</modelVersion>
                          <groupId>org.jetbrains.amper.test</groupId>
                          <artifactId>kar-sample-js</artifactId>
                          <version>1.3.0</version>
                          <packaging>klib</packaging>
                        </project>
                    """.trimIndent()
                )
            },
        )

        doTest(
            root,
            verifyMessages = false,
            transitive = false,
            expected = """
                root
                ├─── org.jetbrains.amper.test:kar-sample:1.2.0
                │    ╰─── org.jetbrains.amper.test:kar-sample-js:1.2.0 -> 1.3.0
                ╰─── org.jetbrains.amper.test:kar-sample-js:1.3.0
            """.trimIndent(),
        )

        downloadAndAssertFiles(
            [
                "kar-sample-1.2.0-js.klib",
                "kar-sample-1.2.0-js.kotlin_resources.zip",
                "kar-sample-js-1.3.0.klib",
            ],
            root,
        )
    }

    /**
     * A legacy root of the same library meets the KAR root as one more node of its key: the highest
     * version wins, the library is resolved as the KAR publication, and the legacy source sets are gone.
     */
    @Test
    fun `legacy root is aligned with the KAR root`() = runDrTest {
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.JS),
            extraDependencies = ["org.jetbrains.amper.test:kar-sample:1.1.0" to setOf(ResolutionPlatform.JS)],
        )

        doTest(
            root,
            transitive = false,
            expected = """
                root
                ├─── org.jetbrains.amper.test:kar-sample:1.2.0
                ╰─── org.jetbrains.amper.test:kar-sample:1.1.0 -> 1.2.0
            """.trimIndent(),
        )

        downloadAndAssertFiles(
            ["kar-sample-1.2.0-js.klib", "kar-sample-1.2.0-js.kotlin_resources.zip"],
            root,
        )
    }

    /**
     * A blocklisted module is not claimed: the KAR library declares no dependency on it,
     * so the legacy module keeps its version and its own files.
     */
    @Test
    fun `blocklisted legacy js module is not substituted`() = runDrTest {
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.JS),
            extraDependencies = ["org.jetbrains.amper.test:kar-sample-js:1.1.0" to setOf(ResolutionPlatform.JS)],
            blocklist = [MavenGroupAndArtifact("org.jetbrains.amper.test", "kar-sample-js")].toSet(),
        )

        doTest(root, transitive = false)
        downloadAndAssertFiles(
            [
                "kar-sample-1.2.0-js.klib",
                "kar-sample-1.2.0-js.kotlin_resources.zip",
                "kar-sample-js-1.1.0.klib",
            ],
            root,
        )
    }

    /**
     * A KMP library is published under its root coordinates, a platform-specific variant of it is
     * what a single-platform consumer declares. The KAR library serves its platform variant with
     * the files from its archive, so the coordinates for publishing stay the root ones.
     */
    @Test
    fun `publishing coordinates of a KAR dependency`() = runDrTest {
        val root = rootOfKarPublication(
            "org.jetbrains.amper.test:kar-sample:1.2.0",
            setOf(ResolutionPlatform.JS),
        )

        doTest(root, transitive = false)

        val karSample = root.children.single() as MavenDependencyNode
        assertEquals(
            MavenCoordinates("org.jetbrains.amper.test", "kar-sample", "1.2.0"),
            karSample.getMavenCoordinatesForPublishing(),
        )
    }

    /**
     * Creates the root of the resolution of the KAR publication with the given [coordinates] for the given
     * [platforms], against a fresh copy of the fixture repository.
     * With [mutateModuleMetadata], the Gradle module metadata of the copy is replaced with its result.
     * With [mutateRepository], the copy is modified, e.g., an artifact is removed from it.
     * Each of the [extraDependencies] is added to the root as one more dependency, resolved for its own
     * [platforms][Pair.second], e.g., the legacy module the KAR publication replaces.
     * The [blocklist] is the dependencies blocklist of every created context.
     */
    private suspend fun rootOfKarPublication(
        coordinates: String,
        platforms: Set<ResolutionPlatform>,
        mutateModuleMetadata: ((String) -> String)? = null,
        mutateRepository: ((Path) -> Unit)? = null,
        extraDependencies: List<Pair<String, Set<ResolutionPlatform>>> = emptyList(),
        blocklist: Set<MavenGroupAndArtifact> = emptySet(),
    ): RootDependencyNodeWithContext {
        val testCacheRoot = (tmpDir / UUID.randomUUID().toString().substring(0, 8)).createDirectories()
        // Every test resolves against its own copy of the fixture repository: the download stage
        // of a Kotlin Archive writes its decompression cache next to the archive, and a test that
        // corrupts the fixture must not touch the repository of the other tests.
        val repository = (testCacheRoot / ".m2.test").createDirectories()
        karFixtureRepositoryPath().copyToRecursively(repository, followLinks = false, overwrite = false)
        mutateRepository?.invoke(repository)
        val mavenLocalRepository = MavenLocalRepository(repository)

        mutateModuleMetadata?.let { mutate ->
            val parts = coordinates.split(":")
            val moduleFile = mavenLocalRepository.repository /
                    parts[0].split(".").joinToString("/") / parts[1] / parts[2] /
                    "${parts[1]}-${parts[2]}.module"
            moduleFile.writeText(mutate(moduleFile.readText()))
        }

        // The dependencies of one platform set share a single context, like the dependencies of one source set
        // do: a claim of a Kotlin Archive reaches the nodes of the same context through its resolution cache.
        val contexts = mutableMapOf<Set<ResolutionPlatform>, Context>()
        fun contextOf(platformsOfDependency: Set<ResolutionPlatform>) = contexts.getOrPut(platformsOfDependency) {
            Context {
                this.scope = ResolutionScope.COMPILE
                this.platforms = platformsOfDependency
                this.repositories = [MAVEN_LOCAL]
                this.cache = mavenLocalCacheBuilder(testCacheRoot, mavenLocalRepository)
                this.dependenciesBlocklist = blocklist
            }
        }

        val children = listOf(coordinates.toMavenNode(contextOf(platforms))) + extraDependencies.map { extraDependency ->
            extraDependency.first.toMavenNode(contextOf(extraDependency.second))
        }
        return RootDependencyNodeWithContext(
            children = children,
            templateContext = contextOf(platforms),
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
        val url = "\"url\": \"kar-sample-1.2.0.kar.xz\""
        val urlStart = indexOf(url, variantStart)
        require(urlStart >= 0) { "No archive url in the variant $variantName" }
        return replaceRange(urlStart, urlStart + url.length, "\"url\": \"kar-sample-1.2.0-copy.kar.xz\"")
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
        require(fileEntry.contains("kar-sample-1.2.0.kar.xz")) { "No archive entry in the variant $variantName" }
        return substring(0, filesClose) + ",$fileEntry" + substring(filesClose)
    }

    private fun String.withEverySha1ReplacedWith(value: String): String =
        replace(Regex("\"sha1\": \"[0-9a-fA-F]+\""), "\"sha1\": \"$value\"")

    /**
     * Renames the directory [directoryName] to [newDirectoryName] in the decompressed copy of the compressed archive
     * at this path.
     * The rename changes the paths of the entries in the directory and the names in the project structure metadata.
     * DR reads the decompressed copy instead of the compressed archive while the `.info` file next to the copy
     * matches it.
     */
    private fun Path.renameMetadataDirectory(directoryName: String, newDirectoryName: String) {
        val original = resolveSibling("original.kar")
        KotlinArchive.decompressKarXz(this, original)
        val kar = resolveSibling(name.removeSuffix(".xz"))
        ZipFile(original.toFile()).use { zip ->
            ZipOutputStream(kar.outputStream()).use { output ->
                for (entry in zip.entries()) {
                    val content = zip.getInputStream(entry).use { it.readBytes() }
                    output.putNextEntry(ZipEntry(entry.name.replace("/$directoryName/", "/$newDirectoryName/")))
                    if (entry.name == KotlinArchiveLayout.PROJECT_STRUCTURE_METADATA_PATH) {
                        val jsonName = newDirectoryName.replace("\\", "\\\\")
                        val metadata = content.decodeToString().replace("\"$directoryName\"", "\"$jsonName\"")
                        output.write(metadata.encodeToByteArray())
                    } else {
                        output.write(content)
                    }
                    output.closeEntry()
                }
            }
        }
        original.deleteExisting()
        kar.resolveSibling("${kar.name}.info").writeText(kar.extractedFileLine())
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

    private companion object {
        @JvmStatic
        @RegisterExtension
        private val sharedTempDir = TempDirTestClassExtension()
    }
}
