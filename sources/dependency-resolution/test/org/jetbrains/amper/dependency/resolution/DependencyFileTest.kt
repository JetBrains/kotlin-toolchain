/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.dependency.resolution

import org.jetbrains.amper.dependency.resolution.diagnostics.Message
import org.jetbrains.amper.dependency.resolution.diagnostics.PlatformsAreNotSupported
import org.jetbrains.amper.dependency.resolution.diagnostics.Severity
import org.jetbrains.amper.dependency.resolution.diagnostics.detailedMessage
import org.jetbrains.amper.stdlib.hashing.hash
import org.jetbrains.amper.test.dr.toMavenNode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.*
import java.util.jar.JarFile
import java.util.zip.ZipEntry
import kotlin.io.path.Path
import kotlin.io.path.appendText
import kotlin.io.path.copyTo
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DependencyFileTest: BaseDRTest() {
    @TempDir
    lateinit var temp: Path

    private val amperPath: Path
        get() = temp / ".amper"

    private val gradleLocalPath: Path
        get() = temp / ".gradle"

    private val mavenLocalPath: Path
        get() = temp / ".m2.cache"

    private fun gradleLocalRepository() = GradleLocalRepository(gradleLocalPath)
    private fun mavenLocalRepository() = MavenLocalRepository(mavenLocalPath)

    @Test
    fun `kotlin-test-1_9_20 module hash`() = runDrTest {
        val gradleLocalRepository = gradleLocalRepository()
        Context {
            cache = {
                amperCache = amperPath
                localRepository = gradleLocalRepository()
                readOnlyExternalRepositories = emptyList()
            }
        }.also { context ->
            val dependency = MavenDependencyImpl(context.settings, "org.jetbrains.kotlin", "kotlin-test", "1.9.20")
            val extension = "module"
            val name = "${dependency.coordinates.getNameWithoutExtension()}.$extension"
            val target = gradleLocalRepository.getPath(dependency, name, "3bf4b49eb37b4aca302f99bd99769f6e310bdb2")
            target.parent.createDirectories()
            Path("testData/metadata/json/module/$name").copyTo(target)

            val dependencyFile = dependency.getDependencyFile(extension = extension)
            assertTrue(dependencyFile.getOrResolvePath()!!.startsWith(gradleLocalPath) )

            val downloaded = dependencyFile.getOrResolvePath()?.exists() == true
            val hasMatchingChecksum = dependencyFile.isDownloadedWithVerification(settings = context.settings)
            assertTrue(dependency.messages.isEmpty(), "There must be no messages: ${dependency.messages}")
            assertTrue(downloaded, "File must be downloaded as it was created above")
            assertTrue(hasMatchingChecksum, "File must have matching checksum as it was created above")
        }
    }

    @Test
    fun `jackson-module-kotlin-2_15_2_jar hash`() = runDrTest {
        Context {
            cache = {
                amperCache = amperPath
                localRepository = mavenLocalRepository()
                readOnlyExternalRepositories = emptyList()
            }
        }.also { context ->
            val dependency = MavenDependencyImpl(
                context.settings,
                "com.fasterxml.jackson.module", "jackson-module-kotlin", "2.15.2"
            )
            dependency.resolveChildren(context, ResolutionLevel.NETWORK)
            dependency.downloadDependencies(context, ResolutionLevel.NETWORK)

            dependency.verifyOwnMessages()
        }
    }

    /**
     * Gradle stores an artifact under the name declared in Gradle metadata, that name is used both for storing
     * and for resolving files in this layout, even if DR uses the Gradle layout as its primary local storage.
     */
    @Test
    fun `file with a name that differs from the file name in a repository is stored in gradle layout`() = runDrTest {
        val gradleLocalRepository = gradleLocalRepository()
        Context {
            cache = {
                amperCache = amperPath
                localRepository = gradleLocalRepository
                readOnlyExternalRepositories = emptyList()
            }
        }.also { context ->
            val dependency = MavenDependencyImpl(context.settings, "org.jetbrains.kotlin", "kotlin-test", "1.9.20")

            val content = "KMP metadata jar content"
            val bytes = content.toByteArray()
            val nameInMetadata = "kotlin-test-metadata-1.9.20.jar"
            val fileNameInRepository = "kotlin-test-1.9.20.jar"
            val variantFile = org.jetbrains.gradle.module.metadata.format.File(
                name = nameInMetadata,
                fileNameInRepository,
                0,
                computeHash("sha512", bytes).hash,
                computeHash("sha256", bytes).hash,
                sha1 = computeHash("sha1", bytes).hash,
                computeHash("md5", bytes).hash,
            )
            dependency.variants = listOf(
                org.jetbrains.gradle.module.metadata.format.Variant("", files = listOf(variantFile))
            )

            val dependencyFile = getDependencyFile(dependency, variantFile)
            assertEquals(
                fileNameInRepository, dependencyFile.fileName,
                "DR names files after the name they have in a repository"
            )

            // store the file the same way downloading of it does
            val target = gradleLocalRepository.getPath(dependency, dependencyFile.fileName, computeHash("sha1", bytes).hash)
            assertEquals(
                nameInMetadata, target.name,
                "A file must be stored under the name declared in Gradle metadata"
            )
            target.parent.createDirectories()
            target.writeText(content)

            assertEquals(
                target, dependencyFile.getOrResolvePath(),
                "The stored file must be resolved from the gradle layout afterwards"
            )
            assertTrue(
                dependencyFile.isDownloadedWithVerification(settings = context.settings),
                "The stored file must be resolved with a matching checksum, no re-download is expected"
            )
        }
    }

    @Test
    fun `org_junit_jupiter junit-jupiter-api 9999 diagnostic error message NETWORK level`() = runDrTest {
        Context {
            repositories = listOf(REDIRECTOR_MAVEN_CENTRAL, REDIRECTOR_COMPOSE_DEV)
            cache = {
                amperCache = amperPath
                localRepository = mavenLocalRepository()
                readOnlyExternalRepositories = emptyList()
            }
        }.also { context ->
            val dependency = MavenDependencyImpl(
                context.settings,
                "org.junit.jupiter", "junit-jupiter-api", "9999"
            )
            dependency.resolveChildren(context, ResolutionLevel.NETWORK)
            dependency.downloadDependencies(context, ResolutionLevel.NETWORK)
            val messages = dependency.messages.defaultFilterMessages()
            assertEquals(
                setOf("Unable to resolve dependency org.junit.jupiter:junit-jupiter-api:9999"),
                messages.map { it.message }.toSet(),
                "Unexpected diagnostic messages")

            assertEquals(
                setOf("""
                    Unable to resolve dependency org.junit.jupiter:junit-jupiter-api:9999
                      Unable to download checksums of file junit-jupiter-api-9999.pom
                      Unable to download checksums of file junit-jupiter-api-9999.module
                    Repositories used for resolution:
                      - https://cache-redirector.jetbrains.com/repo1.maven.org/maven2
                      - https://cache-redirector.jetbrains.com/maven.pkg.jetbrains.space/public/p/compose/dev
                """.trimIndent()),
                messages.map{ it.detailedMessage }.toSet(),
                "Unexpected diagnostic messages")
        }
    }

    @Test
    fun `org_junit_jupiter junit-jupiter-api 9999 diagnostic error message LOCAL level`() = runDrTest {
        Context {
            repositories = listOf(REDIRECTOR_MAVEN_CENTRAL, REDIRECTOR_COMPOSE_DEV)
            cache = {
                amperCache = amperPath
                localRepository = mavenLocalRepository()
                readOnlyExternalRepositories = emptyList()
            }
        }.also { context ->
            val dependency = MavenDependencyImpl(
                context.settings,
                "org.junit.jupiter", "junit-jupiter-api", "9999"
            )
            dependency.resolveChildren(context, ResolutionLevel.LOCAL)
            dependency.downloadDependencies(context, ResolutionLevel.LOCAL)
            val messages = dependency.messages.defaultFilterMessages().map { it.message }.toSet()
            assertEquals(
                setOf("Unable to resolve dependency org.junit.jupiter:junit-jupiter-api:9999"),
                messages,
                "Unexpected diagnostic messages")
        }
    }

    /**
     * Test checks that DR fails if the library doesn't declare a variant for a required platform
     * 'org.jetbrains.skiko:skiko-awt-runtime-macos-arm64:0.8.22' depends on 'org.jetbrains.skiko:skiko-awt:0.8.22'
     * that define jvm-related variants only
     */
    @Test
    fun `skiko-awt-runtime-macos-arm64-0_8_22_jar hash`() = runDrTest {
        Context {
            cache = {
                amperCache = amperPath
                localRepository = mavenLocalRepository()
                readOnlyExternalRepositories = emptyList()
            }
            repositories = listOf(REDIRECTOR_COMPOSE_DEV)
            platforms = setOf(ResolutionPlatform.MACOS_ARM64)
        }.also { context ->
            val dependency = MavenDependencyImpl(
                context.settings,
                "org.jetbrains.skiko", "skiko-awt-runtime-macos-arm64", "0.8.22"
            )
            val root = MavenDependencyNodeWithContext(context, dependency)
            val resolver = Resolver()
            resolver.buildGraph(root)
            resolver.downloadDependencies(root)

            // The declared JVM-only library doesn't support macosArm64
            assertMacosArm64IsNotSupported(root.messages)

            // Its JVM-only dependency org.jetbrains.skiko:skiko-awt published with Gradle metadata
            // doesn't support macosArm64 either, it is reported even though it is a transitive dependency (as in Gradle)
            val skikoAwt = root.distinctBfsSequence()
                .filterIsInstance<MavenDependencyNode>()
                .single { it.module == "skiko-awt" }
            assertMacosArm64IsNotSupported(skikoAwt.messages)

            root.distinctBfsSequence()
                .filter { it != root && it != skikoAwt }
                .forEach { it.verifyOwnMessages() }
        }
    }

    private fun assertMacosArm64IsNotSupported(messages: List<Message>) {
        val errors = messages.defaultFilterMessages()
        val error = assertIs<PlatformsAreNotSupported>(errors.singleOrNull(), "Expected exactly one error message: $errors")
        assertEquals(setOf(ResolutionPlatform.MACOS_ARM64), error.requestedUnsupportedPlatforms)
        assertEquals(setOf(ResolutionPlatform.JVM, ResolutionPlatform.ANDROID), error.supportedPlatforms)
    }

    @Test
    fun `skiko-0_8_4_jar macOS platforms`() = runDrTest {
        Context {
            cache = {
                amperCache = amperPath
                localRepository = mavenLocalRepository()
                readOnlyExternalRepositories = emptyList()
            }
            repositories = listOf(
                REDIRECTOR_MAVEN_CENTRAL,
                REDIRECTOR_MAVEN_GOOGLE,
                REDIRECTOR_COMPOSE_DEV
            )
            platforms = setOf(ResolutionPlatform.IOS_SIMULATOR_ARM64, ResolutionPlatform.IOS_ARM64)
        }.also { context ->
            val dependency = MavenDependencyImpl(
                context.settings,
                "org.jetbrains.skiko", "skiko", "0.8.4"
            )
            val root = MavenDependencyNodeWithContext(context, dependency)
            val resolver = Resolver()
            resolver.buildGraph(root)
            resolver.downloadDependencies(root)
            root.verifyMessages()
        }
    }

    @Test
    fun `compose-multiplatform iosSimulatorArm64`() = runDrTest {
        Context {
            cache = {
                amperCache = amperPath
                localRepository = MavenLocalRepository(mavenLocalPath.resolve(UUID.randomUUID().toString()))
                readOnlyExternalRepositories = emptyList()
            }
            repositories = listOf(
                REDIRECTOR_MAVEN_CENTRAL,
                REDIRECTOR_MAVEN_GOOGLE,
                REDIRECTOR_COMPOSE_DEV
            )
            platforms = setOf(ResolutionPlatform.IOS_SIMULATOR_ARM64)
        }.also { context ->
            val root = RootDependencyNodeWithContext(
                children = listOf(
                    MavenCoordinates(
                        "org.jetbrains.compose.foundation", "foundation", "1.6.10"
                    ).toMavenNode(context),
                    MavenCoordinates(
                        "org.jetbrains.compose.material3", "material3", "1.6.10"
                    ).toMavenNode(context),
                    MavenCoordinates(
                        "org.jetbrains.kotlin", "kotlin-stdlib", "2.0.0"
                    ).toMavenNode(context)
                ),
                templateContext = context
            )
            val resolver = Resolver()
            resolver.buildGraph(root)
            resolver.downloadDependencies(root)

            root.verifyMessages()
        }
    }

    @Test
    fun `skiko-0_8_4_jar iosSimulatorArm64`() = runDrTest {
        Context {
            cache = {
                amperCache = amperPath
                localRepository = mavenLocalRepository()
                readOnlyExternalRepositories = emptyList()
            }
            repositories = listOf(REDIRECTOR_MAVEN_CENTRAL, REDIRECTOR_MAVEN_GOOGLE, REDIRECTOR_COMPOSE_DEV)
            platforms = setOf(ResolutionPlatform.IOS_SIMULATOR_ARM64)
            scope = ResolutionScope.RUNTIME
        }.also { context ->
            val dependency = MavenDependencyImpl(
                context.settings,
                "org.jetbrains.skiko", "skiko", "0.8.4"
            )
            val root = MavenDependencyNodeWithContext(context, dependency)
            val resolver = Resolver()
            resolver.buildGraph(root)
            resolver.downloadDependencies(root)
            root.verifyMessages()
        }
    }

    @Test
    fun `org_jetbrains_kotlinx kotlinx-datetime 0_5_0 with extra slash`() = runDrTest {
        Context {
            platforms = setOf(ResolutionPlatform.MACOS_X64)
            repositories = listOf(REDIRECTOR_MAVEN_CENTRAL.copy(url = "${REDIRECTOR_MAVEN_CENTRAL.url}/"))
            cache = {
                amperCache = amperPath
                localRepository = mavenLocalRepository()
                readOnlyExternalRepositories = emptyList()
            }
        }.also { context ->
            val dependency = MavenDependencyImpl(
                context.settings,
                "org.jetbrains.kotlinx", "kotlinx-datetime", "0.5.0"
            )
            dependency.resolveChildren(context, ResolutionLevel.NETWORK)

            val errors = dependency.messages.filter { it.severity == Severity.ERROR }
            assertTrue(errors.isEmpty(), "There must be no errors: $errors")
        }
    }

    @Test
    fun `org_jetbrains_kotlinx kotlinx_coroutines_core 1_9_0 check metadata`() = runDrTest {
        Context {
            platforms = setOf(ResolutionPlatform.JVM, ResolutionPlatform.ANDROID, ResolutionPlatform.JS)
            repositories = listOf(REDIRECTOR_MAVEN_CENTRAL)
            cache = {
                amperCache = amperPath
                localRepository = mavenLocalRepository()
                readOnlyExternalRepositories = emptyList()
            }
        }.also { context ->
            val dependency = MavenDependencyImpl(
                context.settings,
                "org.jetbrains.kotlinx", "kotlinx-coroutines-core", "1.9.0"
            )
            dependency.resolveChildren(context, ResolutionLevel.NETWORK)

            val errors = dependency.messages.filter { it.severity == Severity.ERROR }
            assertTrue(errors.isEmpty(), "There must be no errors: $errors")

            val dependencyFile = dependency.getDependencyFile(extension = "jar")
            assertTrue(dependencyFile.getOrResolvePath()!!.startsWith(mavenLocalPath))

            val downloaded = dependencyFile.getOrResolvePath()?.exists() == true
            val hasMatchingChecksum = dependencyFile.isDownloadedWithVerification(settings = context.settings)
            assertTrue(downloaded, "File must be downloaded as it was created above")
            assertTrue(hasMatchingChecksum, "File must have matching checksum as it was created above")
        }
    }

    @Test
    fun `artifact is re-downloaded if it has incorrect checksum`() = runDrTest {
        fun getDependencyNode() = Context {
            platforms = setOf(ResolutionPlatform.JVM)
            repositories = listOf(REDIRECTOR_MAVEN_CENTRAL)
            cache = {
                amperCache = amperPath
                localRepository = mavenLocalRepository()
                readOnlyExternalRepositories = emptyList()
            }
        }.let {
            MavenCoordinates("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.8.0").toMavenNode(it)
        }

        // 1. check that dependencies are resolved and downloaded successfully
        val dependencyNode = getDependencyNode()

        Resolver().buildGraph(dependencyNode)

        val errors = dependencyNode.dependency.messages.filter { it.severity == Severity.ERROR }
        assertTrue(errors.isEmpty(), "There must be no errors: $errors")

        Resolver().downloadDependencies(dependencyNode)

        val dependencyFile = dependencyNode.dependency.getDependencyFile(extension = "jar")
        val path = dependencyFile.getOrResolvePath()!!
        assertTrue(path.startsWith(mavenLocalPath))

        val downloaded = dependencyFile.getOrResolvePath()?.exists() == true
        val hasMatchingChecksum = dependencyFile.isDownloadedWithVerification(settings = dependencyNode.context.settings)
        assertTrue(downloaded, "File must have been downloaded")
        assertTrue(hasMatchingChecksum, "File must have matching checksum as it was just downloaded")

        // 2. Update the locally stored file so that its checksum is no longer correct
        path.appendText("Now artifact from local storage have incorrect checksum and should be re-downloaded")
        val hasMatchingChecksumAfterCorruption =  dependencyFile.isDownloadedWithVerification(settings = dependencyNode.context.settings)
        assertFalse (hasMatchingChecksumAfterCorruption, "File was corrupted, checksum check should have failed")

        // 3. Check that the previous downloading result is cached for the dependency
        Resolver().downloadDependencies(dependencyNode)
        assertTrue(dependencyNode.dependency.messages.none { it.severity == Severity.ERROR },
            "There must be no errors because downloading result must have been cached: ${dependencyNode.dependency.messages}")
        val hasMatchingChecksumAfterCachedReDownloading = dependencyFile.isDownloadedWithVerification(settings = dependencyNode.context.settings)
        assertFalse(hasMatchingChecksumAfterCachedReDownloading, "Downloading result (the error) was cached for the MavenDependency, file was not re-downloaded")

        // 4. Check that the artifact was successfully re-downloaded for a new independent node
        val dependencyNode2 = getDependencyNode()
        Resolver().buildGraph(dependencyNode2)
        Resolver().downloadDependencies(dependencyNode2)
        assertTrue(dependencyNode2.dependency.messages.none { it.severity == Severity.ERROR }, "There must be no errors: ${dependencyNode2.dependency.messages}")
        val hasMatchingChecksumAfterReDownloading = dependencyFile.isDownloadedWithVerification(settings = dependencyNode2.context.settings)
        assertTrue(hasMatchingChecksumAfterReDownloading, "File must have been re-downloaded and should have valid checksum")
    }

    @Test
    fun `obsolete diagnostic errors from LOCAL run are suppressed after artifact is re-downloaded`() = runDrTest {
        Context {
            platforms = setOf(ResolutionPlatform.JVM)
            repositories = listOf(REDIRECTOR_MAVEN_CENTRAL)
            cache = {
                amperCache = amperPath
                localRepository = mavenLocalRepository()
                readOnlyExternalRepositories = emptyList()
            }
        }.also { context ->
            val dependencyNode = MavenDependencyNodeWithContext(
                context,
                MavenDependencyImpl(context.settings, "org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.7.3")
            )

            Resolver().buildGraph(dependencyNode)

            val errors = dependencyNode.dependency.messages.filter { it.severity == Severity.ERROR }
            assertTrue(errors.isEmpty(), "There must be no errors: $errors")

            Resolver().downloadDependencies(dependencyNode)

            val dependencyFile = dependencyNode.dependency.getDependencyFile(extension = "module")
            val path = dependencyFile.getOrResolvePath()!!
            assertTrue(path.startsWith(mavenLocalPath))

            val downloaded = dependencyFile.getOrResolvePath()?.exists() == true
            val hasMatchingChecksum = dependencyFile.isDownloadedWithVerification(settings = context.settings)
            assertTrue(downloaded, "File must have be downloaded")
            assertTrue(hasMatchingChecksum, "File must have matching checksum as it was just downloaded")

            // Update the locally stored file so that its checksum is no longer correct
            path.appendText("Now artifact from local storage have incorrect checksum and should be re-downloaded")
            val hasMatchingChecksumAfterCorruption = dependencyFile.isDownloadedWithVerification(settings = context.settings)
            assertFalse (hasMatchingChecksumAfterCorruption, "File was corrupted, checksum check should have failed")

            val dependencyNodeDuplicate = MavenDependencyNodeWithContext(context,
                MavenDependencyImpl(context.settings, "org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.7.3")
            )
            val dependencyFileDuplicate = dependencyNodeDuplicate.dependency.getDependencyFile(extension = "module")

            // Check that the artifact was not successfully re-downloaded during LOCAL run
            Resolver().buildGraph(dependencyNodeDuplicate, level = ResolutionLevel.LOCAL)
            assertTrue(dependencyNodeDuplicate.dependency.messages.any{ it.severity >= Severity.WARNING }, "There must be an errors about incorrect module file: ${dependencyNodeDuplicate.dependency.messages}")

            // Check that the artifact was successfully re-downloaded after NETWORK run and no errors are left
            Resolver().buildGraph(dependencyNodeDuplicate, level = ResolutionLevel.NETWORK)
            assertTrue(dependencyNodeDuplicate.dependency.messages.none { it.severity == Severity.ERROR }, "There must be no errors: ${dependencyNodeDuplicate.dependency.messages}")
            val hasMatchingChecksumAfterReDownloading = dependencyFileDuplicate.isDownloadedWithVerification(settings = context.settings)
            assertTrue(hasMatchingChecksumAfterReDownloading, "File must have been re-downloaded and should have valid checksum")
        }
    }

    @Test
    fun `org_jetbrains_kotlinx kotlinx_datetime 0_4_0`() = runDrTest {
        Context {
            platforms = setOf(ResolutionPlatform.JVM, ResolutionPlatform.ANDROID, ResolutionPlatform.JS)
            repositories = listOf(REDIRECTOR_MAVEN_CENTRAL)
            cache = {
                amperCache = amperPath
                localRepository = mavenLocalRepository()
                readOnlyExternalRepositories = emptyList()
            }
        }.also { context ->
            val dependency = MavenDependencyImpl(
                context.settings,
                "org.jetbrains.kotlinx", "kotlinx-datetime", "0.4.0"
            )
            dependency.resolveChildren(context, ResolutionLevel.NETWORK)
            val errors = dependency.messages.filter { it.severity == Severity.ERROR }
            assertTrue(errors.isEmpty(), "There must be no errors: $errors")

            val dependencyFile = dependency.getDependencyFile("${dependency.coordinates.getNameWithoutExtension()}-all", "jar")
            assertTrue(dependencyFile.getOrResolvePath()!!.startsWith(mavenLocalPath))

            val downloaded = dependencyFile.getOrResolvePath()?.exists() == true
            val hasMatchingChecksum = dependencyFile.isDownloadedWithVerification(settings = context.settings)
            assertTrue(downloaded, "File must be downloaded as it was created above")
            assertTrue(hasMatchingChecksum, "File must have matching checksum as it was created above")
        }
    }

    @Test
    fun `org_jetbrains_kotlinx kotlinx_coroutines_core 1_7_3 check sourceSets`() = runDrTest {
        Context {
            platforms = setOf(
                ResolutionPlatform.JVM,
                ResolutionPlatform.ANDROID,
                ResolutionPlatform.IOS_ARM64,
                ResolutionPlatform.IOS_SIMULATOR_ARM64,
                ResolutionPlatform.IOS_X64,
            )
            scope = ResolutionScope.RUNTIME
            repositories = listOf(REDIRECTOR_MAVEN_CENTRAL)
            cache = {
                amperCache = amperPath
                localRepository = mavenLocalRepository()
                readOnlyExternalRepositories = emptyList()
            }
        }.also { context ->
            val dependency = MavenDependencyImpl(
                context.settings,
                "org.jetbrains.kotlinx", "kotlinx-coroutines-core", "1.7.3"
            )
            dependency.resolveChildren(context, ResolutionLevel.NETWORK)
            val errors = dependency.messages.filter { it.severity == Severity.ERROR }
            assertTrue(errors.isEmpty(), "There must be no errors: $errors")

            assertEquals(
                setOf("commonMain", "concurrentMain"),
                dependency.files().map { it.kmpSourceSet }.toSet(),
                "Unexpected list of resolved source sets"
            )

            val sourceSetFiles = dependency.files().associate { it.kmpSourceSet!! to it.getOrResolvePath()!! }

            // check sourceSet files content validity
            sourceSetFiles.forEach {
                val expectedSourceSetContent = expectedSourceSetsContent_KotlinCoroutine_1_7_3[it.key]!!
                JarFile(it.value.toFile()).use { jarFile ->
                    val entries: Enumeration<out ZipEntry?> = jarFile.entries()
                    entries.asIterator().forEach {
                        it?.let {
                            val size = expectedSourceSetContent[it.name]
                            assertNotNull(size, "Unexpected entry ${it.name}")
                            assertEquals(size, it.size, "Unexpected entry size")
                        }
                    }
                }
            }

            // check sha1 hash existence and validity
            sourceSetFiles.map { it.value }.forEach { sourceSetFile ->
                val sha1 = sourceSetFile.parent.resolve("${sourceSetFile.name}.sha1")
                assertTrue(sha1.exists(), "sha1 hash file is not found, it should be stored near the file for further validation")

                val calculatedHash = sourceSetFile.hash("sha1").toHexString()
                val storedHash = sha1.readText()
                assertEquals(calculatedHash, storedHash, "Wrong sha1 hash was stored")
            }

            // check source set platforms
            val commonPlatforms = setOf(
                ResolutionPlatform.ANDROID_ARM32,
                ResolutionPlatform.ANDROID_ARM64,
                ResolutionPlatform.ANDROID_X64,
                ResolutionPlatform.ANDROID_X86,
                ResolutionPlatform.IOS_ARM64,
                ResolutionPlatform.IOS_SIMULATOR_ARM64,
                ResolutionPlatform.IOS_X64,
                ResolutionPlatform.JS,
                ResolutionPlatform.JVM,
                ResolutionPlatform.LINUX_ARM64,
                ResolutionPlatform.LINUX_X64,
                ResolutionPlatform.MACOS_ARM64,
                ResolutionPlatform.MACOS_X64,
                ResolutionPlatform.MINGW_X64,
                ResolutionPlatform.TVOS_ARM64,
                ResolutionPlatform.TVOS_SIMULATOR_ARM64,
                ResolutionPlatform.TVOS_X64,
                ResolutionPlatform.WATCHOS_ARM32,
                ResolutionPlatform.WATCHOS_ARM64,
                ResolutionPlatform.WATCHOS_DEVICE_ARM64,
                ResolutionPlatform.WATCHOS_SIMULATOR_ARM64,
            )
            val expectedPlatforms = mapOf(
                "commonMain" to commonPlatforms,
                "concurrentMain" to commonPlatforms - ResolutionPlatform.JS,
            )
            dependency.files().forEach { file ->
                val sourceSetName = file.kmpSourceSet
                val platforms = expectedPlatforms[sourceSetName]
                assertNotNull(platforms, "Unexpected source set: $sourceSetName")
                assertEquals(platforms, file.kmpPlatforms, "Wrong set of supported platforms for $sourceSetName")
            }
        }
    }

    private val expectedSourceSetsContent_KotlinCoroutine_1_7_3: Map<String, Map<String, Long>> = mapOf(
        "commonMain" to mapOf(
            "default/" to 0,
            "default/manifest" to 112,
            "default/linkdata/" to 0,
            "default/linkdata/module" to 281,
            "default/linkdata/package_kotlinx/" to 0,
            "default/linkdata/package_kotlinx/0_kotlinx.knm" to 19,
            "default/linkdata/package_kotlinx.coroutines/" to 0,
            "default/linkdata/package_kotlinx.coroutines/0_coroutines.knm" to 24021,
            "default/linkdata/package_kotlinx.coroutines/1_coroutines.knm" to 5302,
            "default/linkdata/package_kotlinx.coroutines/2_coroutines.knm" to 7048,
            "default/linkdata/package_kotlinx.coroutines/3_coroutines.knm" to 889,
            "default/linkdata/package_kotlinx.coroutines.channels/" to 0,
            "default/linkdata/package_kotlinx.coroutines.channels/0_channels.knm" to 16293,
            "default/linkdata/package_kotlinx.coroutines.channels/1_channels.knm" to 8985,
            "default/linkdata/package_kotlinx.coroutines.flow/" to 0,
            "default/linkdata/package_kotlinx.coroutines.flow/0_flow.knm" to 8693,
            "default/linkdata/package_kotlinx.coroutines.flow/1_flow.knm" to 12942,
            "default/linkdata/package_kotlinx.coroutines.flow/2_flow.knm" to 9138,
            "default/linkdata/package_kotlinx.coroutines.flow.internal/" to 0,
            "default/linkdata/package_kotlinx.coroutines.flow.internal/0_internal.knm" to 5284,
            "default/linkdata/package_kotlinx.coroutines.flow.internal/1_internal.knm" to 1975,
            "default/linkdata/package_kotlinx.coroutines.internal/" to 0,
            "default/linkdata/package_kotlinx.coroutines.internal/0_internal.knm" to 10331,
            "default/linkdata/package_kotlinx.coroutines.internal/1_internal.knm" to 3604,
            "default/linkdata/package_kotlinx.coroutines.intrinsics/" to 0,
            "default/linkdata/package_kotlinx.coroutines.intrinsics/0_intrinsics.knm" to 1319,
            "default/linkdata/package_kotlinx.coroutines.selects/" to 0,
            "default/linkdata/package_kotlinx.coroutines.selects/0_selects.knm" to 6805,
            "default/linkdata/package_kotlinx.coroutines.selects/1_selects.knm" to 1880,
            "default/linkdata/package_kotlinx.coroutines.sync/" to 0,
            "default/linkdata/package_kotlinx.coroutines.sync/0_sync.knm" to 4532,
            "default/linkdata/package_kotlinx.coroutines.sync/1_sync.knm" to 1053,
            "default/linkdata/root_package/" to 0,
            "default/linkdata/root_package/0_.knm" to 12,
            "default/resources/" to 0),
        "concurrentMain" to mapOf(
            "default/" to 0,
            "default/manifest" to 116,
            "default/linkdata/" to 0,
            "default/linkdata/module" to 142,
            "default/linkdata/package_kotlinx/" to 0,
            "default/linkdata/package_kotlinx/0_kotlinx.knm" to 19,
            "default/linkdata/package_kotlinx.coroutines/" to 0,
            "default/linkdata/package_kotlinx.coroutines/0_coroutines.knm" to 503,
            "default/linkdata/package_kotlinx.coroutines/1_coroutines.knm" to 1090,
            "default/linkdata/package_kotlinx.coroutines.channels/" to 0,
            "default/linkdata/package_kotlinx.coroutines.channels/0_channels.knm" to 655,
            "default/linkdata/package_kotlinx.coroutines.internal/" to 0,
            "default/linkdata/package_kotlinx.coroutines.internal/0_internal.knm" to 2251,
            "default/linkdata/package_kotlinx.coroutines.internal/1_internal.knm" to 573,
            "default/linkdata/root_package/" to 0,
            "default/linkdata/root_package/0_.knm" to 12,
            "default/resources/" to 0,
        )
    )

    @Test
    fun `org_jetbrains_compose_ui ui 1_5_10 kmp library resolution`() = runDrTest {
        Context {
            platforms = setOf(
                ResolutionPlatform.JVM,
                ResolutionPlatform.ANDROID,
                ResolutionPlatform.IOS_ARM64,
                ResolutionPlatform.IOS_SIMULATOR_ARM64,
                ResolutionPlatform.IOS_X64,
            )
            scope = ResolutionScope.RUNTIME
            repositories = listOf(REDIRECTOR_MAVEN_CENTRAL)
            cache = {
                amperCache = amperPath
                localRepository = mavenLocalRepository()
                readOnlyExternalRepositories = emptyList()
            }
        }.also { context ->
            val dependency = MavenDependencyImpl(
                context.settings,
                "org.jetbrains.compose.ui", "ui", "1.5.10"
            )
            dependency.resolveChildren(context, ResolutionLevel.NETWORK)

            val errors = dependency.messages.filter { it.severity == Severity.ERROR }
            assertTrue(errors.isEmpty(), "There must be no errors: $errors")

            assertEquals(setOf("commonMain"),
                dependency.files().map { it.kmpSourceSet }.toSet(),
                "Unexpected list of resolved source sets"
            )
        }
    }

    /**
     * KMP resources are published as a separate variant for native, JS, and Wasm targets,
     * they are resolved along with the main artifacts but are not a part of [MavenDependency.files].
     */
    @Test
    fun `kmp resources of a library are resolved`() = runDrTest {
        val kmpResourcesFileName = "calf-cupertino-icons-iosarm64-0.13.0-kotlin_resources.kotlin_resources.zip"
        Context {
            platforms = setOf(ResolutionPlatform.IOS_ARM64)
            repositories = listOf(REDIRECTOR_MAVEN_CENTRAL)
            cache = {
                amperCache = amperPath
                localRepository = mavenLocalRepository()
                readOnlyExternalRepositories = emptyList()
            }
        }.also { context ->
            val dependency = MavenDependencyImpl(
                context.settings,
                "com.mohamedrejeb.calf", "calf-cupertino-icons-iosarm64", "0.13.0"
            )
            dependency.resolveChildren(context, ResolutionLevel.NETWORK)
            dependency.downloadDependencies(context, ResolutionLevel.NETWORK)
            dependency.verifyOwnMessages()

            assertEquals(
                listOf(kmpResourcesFileName),
                dependency.kmpResourcesFiles.map { it.fileName },
                "KMP resources of the library must be resolved"
            )
            assertTrue(
                dependency.kmpResourcesFiles.all { it.getOrResolvePath()?.exists() == true },
                "KMP resources of the library must be downloaded"
            )
            assertTrue(
                dependency.files().none { it.fileName == kmpResourcesFileName },
                "KMP resources must not be returned among the files of the library"
            )
        }
    }

    /**
     * A LOCAL resolution of a fresh dependency picks up the KMP resources archive downloaded by a previous
     * full resolution: the archive is resolved to the existing local file.
     */
    @Test
    fun `local resolution picks up kmp resources downloaded before`() = runDrTest {
        fun freshDependency(context: Context) = MavenDependencyImpl(
            context.settings,
            "com.mohamedrejeb.calf", "calf-cupertino-icons-iosarm64", "0.13.0",
        )

        fun freshContext() = Context {
            platforms = setOf(ResolutionPlatform.IOS_ARM64)
            repositories = listOf(REDIRECTOR_MAVEN_CENTRAL)
            cache = {
                amperCache = amperPath
                localRepository = mavenLocalRepository()
                readOnlyExternalRepositories = emptyList()
            }
        }

        val networkContext = freshContext()
        val networkDependency = freshDependency(networkContext)
        networkDependency.resolveChildren(networkContext, ResolutionLevel.NETWORK)
        networkDependency.downloadDependencies(networkContext, ResolutionLevel.NETWORK)
        val networkResources = networkDependency.kmpResourcesFiles.single().resolvedPath
        assertNotNull(networkResources, "The KMP resources must be resolved by the full resolution")
        assertTrue(networkResources.exists(), "The KMP resources must be downloaded by the full resolution")

        val localContext = freshContext()
        val localDependency = freshDependency(localContext)
        localDependency.resolveChildren(localContext, ResolutionLevel.LOCAL)
        localDependency.downloadDependencies(localContext, ResolutionLevel.LOCAL)
        val localResources = localDependency.kmpResourcesFiles.single().resolvedPath
        assertEquals(
            networkResources,
            localResources,
            "The LOCAL resolution must resolve the KMP resources to the file downloaded before",
        )
        assertTrue(localResources?.exists() == true,
            "The LOCAL resolution must resolve the KMP resources to an existing local file")
    }
}
