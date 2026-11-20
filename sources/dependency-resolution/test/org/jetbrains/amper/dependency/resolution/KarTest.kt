/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.dependency.resolution

import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics
import org.jetbrains.amper.test.dr.toMavenNode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.*
import kotlin.io.path.copyToRecursively
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals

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
     * the same library, so the variant is accepted, and the single-platform resolution takes
     * the archive file the variant points to, as the only file of the library.
     */
    @Test
    fun `valid KAR publication is resolved from mavenLocal`() = runDrTest {
        val root = rootOfKarSampleInMavenLocal(ResolutionPlatform.MINGW_X64)

        doTest(
            root,
            transitive = false,
            expected = """
                root
                ╰─── org.jetbrains.amper.test:kar-sample:2.0
            """.trimIndent(),
        )

        downloadAndAssertFiles(["kar-sample-2.0.kar.xz"], root)

        // The variant with the KMP resources of the target points to the same archive
        // and declares the same pair of capabilities, so it is accepted too.
        val karSample = root.children.single() as MavenDependencyNode
        assertEquals(
            ["kar-sample-2.0.kar.xz"],
            karSample.dependency.kmpResourcesFiles.mapNotNull { it.path?.name },
        )
    }

    /**
     * The compression attribute is what ties the capability pair to the KAR publication:
     * with the attribute stripped from the variant (the other variants keep theirs),
     * the pair it declares is a foreign capability, and the library is rejected.
     */
    @Test
    fun `variant without compression attribute is rejected`() = runDrTest {
        val root = rootOfKarSampleInMavenLocal(
            ResolutionPlatform.IOS_ARM64,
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
        val root = rootOfKarSampleInMavenLocal(
            ResolutionPlatform.IOS_ARM64,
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
     * Creates the root of the resolution of the KAR sample for the given [platform],
     * with its publication installed into a fresh mavenLocal repository.
     * With [mutateModuleMetadata], the installed Gradle module metadata is replaced with its result.
     */
    private fun rootOfKarSampleInMavenLocal(
        platform: ResolutionPlatform,
        mutateModuleMetadata: ((String) -> String)? = null,
    ): RootDependencyNodeWithContext {
        val testCacheRoot = (tmpDir / UUID.randomUUID().toString().substring(0, 8)).createDirectories()
        val mavenLocal = MavenLocalRepository(testCacheRoot / ".m2.test")
        karFixtureRepositoryPath.copyToRecursively(
            mavenLocal.repository.createDirectories(),
            followLinks = false,
            overwrite = false,
        )

        mutateModuleMetadata?.let { mutate ->
            val moduleFile = mavenLocal.repository / "org/jetbrains/amper/test/kar-sample/2.0/kar-sample-2.0.module"
            moduleFile.writeText(mutate(moduleFile.readText()))
        }

        val context = context(
            platform = setOf(platform),
            repositories = [MAVEN_LOCAL],
            cacheBuilder = mavenLocalCacheBuilder(testCacheRoot, mavenLocal),
        )
        return RootDependencyNodeWithContext(
            children = ["org.jetbrains.amper.test:kar-sample:2.0".toMavenNode(context)],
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
