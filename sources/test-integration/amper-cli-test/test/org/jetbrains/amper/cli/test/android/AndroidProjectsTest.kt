/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.cli.test.android

import com.android.tools.apk.analyzer.BinaryXmlParser
import com.google.devrel.gmscore.tools.apk.arsc.ArscBlamer
import com.google.devrel.gmscore.tools.apk.arsc.BinaryResourceFile
import com.google.devrel.gmscore.tools.apk.arsc.BinaryResourceIdentifier
import com.google.devrel.gmscore.tools.apk.arsc.ResourceTableChunk
import org.gradle.tooling.internal.consumer.ConnectorServices
import org.jetbrains.amper.cli.test.CliTestBase
import org.jetbrains.amper.cli.test.utils.assertStderrContains
import org.jetbrains.amper.cli.test.utils.assertStderrDoesNotContain
import org.jetbrains.amper.cli.test.utils.assertStdoutContains
import org.jetbrains.amper.cli.test.utils.getTaskOutputPath
import org.jetbrains.amper.cli.test.utils.runSlowTest
import org.jetbrains.amper.core.extract.extractFileToLocation
import org.jetbrains.amper.frontend.schema.DefaultVersions
import org.jetbrains.amper.jar.useZipEntryStream
import org.jetbrains.amper.jar.useZipFile
import org.jetbrains.amper.test.AmperCliResult
import org.jetbrains.amper.test.Dirs
import org.jetbrains.amper.test.TempDirExtension
import org.jetbrains.amper.test.android.AndroidTools
import org.jetbrains.amper.test.processes.checkExitCodeIsZero
import org.jf.dexlib2.DexFileFactory
import org.jf.dexlib2.Opcodes
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.nio.file.Path
import kotlin.io.path.PathWalkOption
import kotlin.io.path.absolutePathString
import kotlin.io.path.copyTo
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.walk
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

@Tag("cli-test-group-android")
class AndroidProjectsTest : CliTestBase() {

    @RegisterExtension
    val tempDirExt = TempDirExtension()
    val tempDir: Path
        get() = tempDirExt.path

    @Test
    fun `simple tests debug`() = runSlowTest {
        val result = runCli(
            projectDir = testProject("android/simple"),
            "task", ":simple:testAndroidDebug",
            configureAndroidHome = true,
        )
        result.assertStdoutContains("1 tests successful")
    }

    /**
     * This test checks that compile-only AAR dependencies are correctly transformed and passed to the compiler
     */
    @Test
    fun `android compile only aar dependency`() = runSlowTest {
        runCli(
            projectDir = testProject("android/compile-only-aar-dependency"),
            "build",
            configureAndroidHome = true,
        )
    }

    @Test
    fun `simple tests release`() = runSlowTest {
        val result = runCli(
            projectDir = testProject("android/simple"),
            "task", ":simple:testAndroidRelease",
            configureAndroidHome = true,
        )
        result.assertStdoutContains("1 tests successful")
    }

    @Test
    fun `apk contains dependencies`() = runSlowTest {
        val taskName = ":simple:buildAndroidDebug"
        val result = runCli(
            projectDir = testProject("android/simple"),
            "task", taskName,
            configureAndroidHome = true,
        )
        val apkPath = result.getArtifactPath(taskName)
        assertClassContainsInApk("Lcom/google/common/collect/Synchronized\$SynchronizedBiMap;", apkPath)
    }

    @Test
    fun `AAR libs jars are available on the Android compile classpath`() = runSlowTest {
        val taskName = ":aar-libs-only:buildAndroidDebug"
        val result = runCli(
            projectDir = testProject("android/aar-libs-only"),
            "task", taskName,
            configureAndroidHome = true,
        )
        val apkPath = result.getArtifactPath(taskName)
        assertClassContainsInApk("Lcom/netease/nrtc/engine/rawapi/RtcConfig;", apkPath)
    }

    /**
     * The project enables core library desugaring and depends on play-services-nearby, whose AAR metadata requires
     * desugaring, so the build fails unless the setting reaches the delegated AGP build (KTC-6110).
     */
    @Test
    fun `desugared classes are packaged into the apk`() = runSlowTest {
        val taskName = ":desugaring:buildAndroidDebug"
        val result = runCli(
            projectDir = testProject("android/desugaring"),
            "task", taskName,
            configureAndroidHome = true,
        )
        val apkPath = result.getArtifactPath(taskName)
        // java.time references are rewritten by D8 to the j$/time classes of the desugared library,
        // which AGP packages as a separate dex only when desugaring is enabled.
        assertClassContainsInApk("Lj\$/time/LocalDate;", apkPath)
    }

    /**
     * The library requires core library desugaring, which must be recorded in its AAR metadata, so AGP rejects
     * applications that consume the library without enabling desugaring themselves.
     */
    @Test
    fun `library desugaring requirement is propagated to the app`() = runSlowTest {
        val taskName = ":app:buildAndroidDebug"
        val failedResult = runCli(
            projectDir = testProject("android/desugaring-library"),
            "task", taskName,
            configureAndroidHome = true,
            expectedExitCode = 1,
            assertEmptyStdErr = false,
        )
        failedResult.assertStderrContains("requires core library desugaring to be enabled")

        val appModuleYaml = failedResult.projectDir / "app" / "module.yaml"
        appModuleYaml.writeText(
            appModuleYaml.readText().replace(
                "applicationId: com.jetbrains.sample.app",
                "applicationId: com.jetbrains.sample.app\n    desugaring: enabled",
            )
        )

        val result = runCli(
            projectDir = failedResult.projectDir,
            "task", taskName,
            configureAndroidHome = true,
        )
        assertClassContainsInApk("Lj\$/time/LocalDate;", result.getArtifactPath(taskName))
    }

    @Test
    fun `appcompat compiles successfully and contains dependencies`() = runSlowTest {
        val taskName = ":appcompat:buildAndroidDebug"
        val result = runCli(
            projectDir = testProject("android/appcompat"),
            "task",
            taskName,
            configureAndroidHome = true,
        )
        val apkPath = result.getArtifactPath(taskName)
        assertClassContainsInApk("Landroidx/appcompat/app/AppCompatActivity;", apkPath)
    }

    @Test
    fun `AAR dependencies are not passed to the Kotlin compiler classpath`() = runSlowTest {
        val result = runCli(
            projectDir = testProject("android/appcompat"),
            "task", ":appcompat:compileAndroidDebug",
            configureAndroidHome = true,
        )
        val aarSnapshotWarnings = result.debugLogs.map { it.message }.filter { "for classpath snapshotting" in it }
        assertEquals(emptyList(), aarSnapshotWarnings)
    }

    @Test
    fun `it's possible to use AppCompat theme from appcompat library in AndroidManifest`() = runSlowTest {
        val taskName = ":appcompat:buildAndroidDebug"
        val result = runCli(
            projectDir = testProject("android/appcompat"),
            "task",
            taskName,
            configureAndroidHome = true,
        )
        val apkPath = result.getArtifactPath(taskName)
        val extractedApkPath = apkPath.parent.resolve("extractedApk")
        extractFileToLocation(apkPath, extractedApkPath)
        val themeReference = getThemeReferenceFromAndroidManifest(extractedApkPath)
        assertThemeContainsInResources(extractedApkPath / "resources.arsc", themeReference)
    }

    @Test
    fun `should fail when license is not accepted`() = runSlowTest {
        val androidSdkHome = (Dirs.tempDir / "empty-android-sdk").also { it.createDirectories() }
        val result = runCli(
            projectDir = testProject("android/simple"),
            "build",
            configureAndroidHome = false,
            configureEnvironment = { put("ANDROID_HOME", androidSdkHome.absolutePathString()) },
            expectedExitCode = 1,
            assertEmptyStdErr = false,
        )

        val match = result.assertStderrContains(unacceptedLicensesErrorMessage)
        val unacceptedLicenses = unacceptedLicenseLine.findAll(match.value)
            .flatMap { match ->
                val licenseName = match.groups["licenseName"]!!.value
                match.groups["packages"]!!.value.split(", ").map {
                    UnacceptedLicense(licenseName, it)
                }
            }
            .toList()

        // There could also be "android-sdk-preview-license" sometimes if some components become preview,
        // This is why we don't check too strictly here.
        assertContains(unacceptedLicenses.map { it.licenseName }, "android-sdk-license")

        val expectedComponents = [
            "build-tools;37.0.0",
            "cmdline-tools;latest",
            "platform-tools",
            "platforms;android-37.2",
        ]
        assertEquals(unacceptedLicenses.map { it.requiredBy }.sorted(), expectedComponents)
    }

    @Test
    fun `should fail with a user-readable error when ANDROID_HOME cannot be created`() = runSlowTest {
        val regularFile = (tempDir / "file-instead-of-dir").also {
            it.writeText("this is a file, not a directory")
        }
        // broken situation, can happen with /home on macOS being a system-managed link to /System/Volumes/Data/home
        val androidHome = regularFile / "sdk"
        val result = runCli(
            projectDir = testProject("android/simple"),
            "build",
            configureAndroidHome = false,
            configureEnvironment = { put("ANDROID_HOME", androidHome.absolutePathString()) },
            expectedExitCode = 1,
            assertEmptyStdErr = false,
        )

        result.assertStderrContains("Could not create the Android SDK directory at '${androidHome.absolutePathString()}'")
        result.assertStderrContains("Make sure the ANDROID_HOME (or ANDROID_SDK_ROOT) environment variable points to a valid, writable location")
        result.assertStderrDoesNotContain("Internal error")
    }

    @Test
    fun `should build a project without android targets even when ANDROID_HOME cannot be created`() = runSlowTest {
        val regularFile = (tempDir / "file-instead-of-dir").also {
            it.writeText("this is a file, not a directory")
        }
        val androidHome = regularFile / "sdk"
        runCli(
            projectDir = testProject("jvm-hello-world"),
            "build",
            configureAndroidHome = false,
            configureEnvironment = { put("ANDROID_HOME", androidHome.absolutePathString()) },
        )
    }

    private val unacceptedLicenseLine = Regex("""• (?<licenseName>\S+) \(required by: \[(?<packages>[^]]+)]\)""")
    private val unacceptedLicensesErrorMessage = Regex("""ERROR: Some licenses have not been accepted in the Android SDK:\s+(${unacceptedLicenseLine.pattern}\s+)+These licenses are required to proceed with the command.""")

    private data class UnacceptedLicense(val licenseName: String, val requiredBy: String)

    @Test
    fun `bundle without signing enabled has no signature`() = runSlowTest {
        val taskName = ":simple:bundleAndroid"
        val result = runCli(
            projectDir = testProject("android/simple"),
            "task",
            taskName,
            configureAndroidHome = true,
        )
        val bundlePath = result.getArtifactPath(taskName, "aab")
        assertFileWithExtensionDoesNotContainInBundle("RSA", bundlePath)
    }

    @Test
    fun `bundle with signing enabled and properties file has signature`() = runSlowTest {
        val taskName = ":signed:bundleAndroid"
        val result = runCli(
            projectDir = testProject("android/signed"),
            "task",
            taskName,
            configureAndroidHome = true,
        )
        val bundlePath = result.getArtifactPath(taskName, "aab")
        assertFileContainsInBundle("ALIAS.RSA", bundlePath)
    }

    @Test
    fun `task graph is correct for downloading and installing android sdk components`() = runSlowTest {
        val result = runCli(
            projectDir = testProject("android/simple"),
            "show", "tasks",
            configureAndroidHome = true,
        )
        // debug
        result.assertStdoutContains("task :simple:buildAndroidDebug -> :simple:runtimeClasspathAndroidDebug, provideJdk25-auto-distributions-any, installGradleDistribution")
        result.assertStdoutContains("task :simple:compileAndroidDebug -> provideJdk25-auto-distributions-any, provideKotlinToolchains${DefaultVersions.kotlin}, :simple:downloadCompilerPluginsMain, :simple:installPlatformAndroid, :simple:transformDependenciesAndroid, :simple:resolveDependenciesAndroid, :simple:prepareAndroidDebug")
        result.assertStdoutContains("task :simple:prepareAndroidDebug -> :simple:installBuildToolsAndroid, installCmdlineTools, installPlatformTools, :simple:installPlatformAndroid, :simple:resolveDependenciesAndroid, provideJdk25-auto-distributions-any, installGradleDistribution")
        result.assertStdoutContains("task :simple:runAndroidDebug -> :simple:installSystemImageAndroid, installEmulator, :simple:buildAndroidDebug")
        // release
        result.assertStdoutContains("task :simple:buildAndroidRelease -> :simple:runtimeClasspathAndroidRelease, provideJdk25-auto-distributions-any, installGradleDistribution")
        result.assertStdoutContains("task :simple:compileAndroidRelease -> provideJdk25-auto-distributions-any, provideKotlinToolchains${DefaultVersions.kotlin}, :simple:downloadCompilerPluginsMain, :simple:installPlatformAndroid, :simple:transformDependenciesAndroid, :simple:resolveDependenciesAndroid, :simple:prepareAndroidRelease")
        result.assertStdoutContains("task :simple:prepareAndroidRelease -> :simple:installBuildToolsAndroid, installCmdlineTools, installPlatformTools, :simple:installPlatformAndroid, :simple:resolveDependenciesAndroid, provideJdk25-auto-distributions-any, installGradleDistribution")
        result.assertStdoutContains("task :simple:runAndroidRelease -> :simple:installSystemImageAndroid, installEmulator, :simple:buildAndroidRelease")

        // transform dependencies
        // main
        result.assertStdoutContains("task :simple:transformDependenciesAndroid -> :simple:resolveDependenciesAndroid")
        // test
        result.assertStdoutContains("task :simple:transformDependenciesAndroidTest -> :simple:resolveDependenciesAndroidTest")
    }

    @Test
    fun `package command produce aab bundle`() = runSlowTest {
        val taskName = ":signed:bundleAndroid"
        val result = runCli(
            projectDir = testProject("android/signed"),
            "package",
            configureAndroidHome = true,
        )
        val bundlePath = result.getArtifactPath(taskName, "aab")
        assertFileContainsInBundle("ALIAS.RSA", bundlePath)
    }

    @Test
    fun `mockable jar unit tests`() = runSlowTest {
        val result = runCli(
            projectDir = testProject("android/mockable-jar"),
            "test",
            configureAndroidHome = true,
        )
        result.assertStdoutContains("5 tests successful")
    }

    @Test
    fun `mockable jar unit tests in multi-module setup`() = runSlowTest {
        val result = runCli(
            projectDir = testProject("android/multi-module-mockable-jar"),
            "test",
            configureAndroidHome = true,
        )
        result.assertStdoutContains("5 tests successful")
    }

    @Test
    fun `apk contains jniLibs`() = runSlowTest {
        val taskName = ":jni-libs:buildAndroidDebug"
        val result = runCli(
            projectDir = testProject("android/jni-libs"),
            "task", taskName,
            configureAndroidHome = true,
        )
        val apkPath = result.getArtifactPath(taskName)
        val extractedApkPath = apkPath.parent.resolve("extractedApk")
        extractFileToLocation(apkPath, extractedApkPath)

        // AGP packages jniLibs/<abi>/libfoo.so into lib/<abi>/libfoo.so in the APK
        assertTrue(
            (extractedApkPath / "lib" / "arm64-v8a" / "libtest.so").exists(),
            "Expected lib/arm64-v8a/libtest.so in APK",
        )
        assertTrue(
            (extractedApkPath / "lib" / "x86_64" / "libtest.so").exists(),
            "Expected lib/x86_64/libtest.so in APK",
        )
    }

    @Test
    fun `abiFilters restricts the jniLibs packaged into the apk`() = runSlowTest {
        val taskName = ":jni-libs-abi-filter:buildAndroidDebug"
        val result = runCli(
            projectDir = testProject("android/jni-libs-abi-filter"),
            "task", taskName,
            configureAndroidHome = true,
        )
        val apkPath = result.getArtifactPath(taskName)
        val extractedApkPath = apkPath.parent.resolve("extractedApk")
        extractFileToLocation(apkPath, extractedApkPath)

        // The module has jniLibs for both arm64-v8a and x86_64, but only lists arm64-v8a in abiFilters,
        // so the x86_64 variant must not be packaged.
        assertTrue(
            (extractedApkPath / "lib" / "arm64-v8a" / "libtest.so").exists(),
            "Expected lib/arm64-v8a/libtest.so in APK",
        )
        assertFalse(
            (extractedApkPath / "lib" / "x86_64" / "libtest.so").exists(),
            "Expected lib/x86_64/libtest.so to be filtered out of the APK by abiFilters",
        )
    }

    @Test
    fun `packaging abis with inconsistent jniLibs warns`() = runSlowTest {
        val result = runCli(
            projectDir = testProject("android/jni-libs-abi-mismatch"),
            "task", ":jni-libs-abi-mismatch:buildAndroidDebug",
            configureAndroidHome = true,
        )
        // arm64-v8a has libtest.so and libextra.so, x86_64 only has libtest.so
        result.assertStdoutContains("x86_64 is missing libextra.so")
        result.assertStdoutContains("abiFilters: [ arm64-v8a ]")
    }

    /**
     * Selecting ABIs explicitly says nothing about whether the native libraries are consistent across them, so the
     * check must still report. Otherwise, adding a dependency that lacks one of the selected ABIs would silently
     * break a package that used to be fine.
     */
    @Test
    fun `explicitly selected abis with inconsistent jniLibs also warn`() = runSlowTest {
        val result = runCli(
            projectDir = testProject("android/jni-libs-abi-filter-mismatch"),
            "task", ":jni-libs-abi-filter-mismatch:buildAndroidDebug",
            configureAndroidHome = true,
        )
        result.assertStdoutContains("x86_64 is missing libextra.so")
    }

    @Test
    fun `robolectric unit tests`() = runSlowTest {
        val result = runCli(
            projectDir = testProject("android/robolectric"),
            "test",
            configureAndroidHome = true,
        )
        result.assertStdoutContains("2 tests successful")
    }

    @Test
    fun `Android resources are regenerated on changes`() = runSlowTest {
        val result = runCli(
            projectDir = testProject("android/simple"),
            "build",
            configureAndroidHome = true,
        )

        val stringsFile = result.projectDir / "res" / "values" / "strings.xml"
        stringsFile.writeText(stringsFile.readText().replace("custom_string", "new_string"))

        // Should fail because source usage is not renamed
        runCli(
            projectDir = result.projectDir,
            "build",
            configureAndroidHome = true,
            expectedExitCode = 1,
            assertEmptyStdErr = false,
        )

        val sourceFile = result.projectDir / "src" / "com" / "jetbrains" / "sample" / "app" / "MainActivity.kt"
        sourceFile.writeText(sourceFile.readText().replace("custom_string", "new_string"))

        // Should succeed
        runCli(
            projectDir = result.projectDir,
            "build",
            configureAndroidHome = true,
        )
    }

    @ParameterizedTest(name = "{displayName}; packaging={0}")
    @EnumSource(Packaging::class)
    fun `artifact is rebuilt when Android assets change`(packaging: Packaging) = runSlowTest {
        val taskName = packaging.taskName("simple")
        val result = runCli(
            projectDir = testProject("android/simple"),
            packaging.command,
            configureAndroidHome = true,
        )
        val assetEntry = "${packaging.contentRoot}assets/new-asset.txt"
        assertFalse(
            zipEntryExists(result.getArtifactPath(taskName, packaging.extension), assetEntry),
            "Unexpected $assetEntry before assets change",
        )
        val assetsDir = (result.projectDir / "assets").createDirectories()
        (assetsDir / "new-asset.txt").writeText("hello")
        val rebuiltResult = runCli(
            projectDir = result.projectDir,
            packaging.command,
            configureAndroidHome = true,
        )
        assertTrue(
            zipEntryExists(rebuiltResult.getArtifactPath(taskName, packaging.extension), assetEntry),
            "Expected $assetEntry after assets change",
        )
    }

    @ParameterizedTest(name = "{displayName}; packaging={0}")
    @EnumSource(Packaging::class)
    fun `artifact is rebuilt when AndroidManifest changes`(packaging: Packaging) = runSlowTest {
        val taskName = packaging.taskName("simple")
        val result = runCli(
            projectDir = testProject("android/simple"),
            packaging.command,
            configureAndroidHome = true,
        )
        val permission = "android.permission.INTERNET"
        assertFalse(
            declaresPermission(result.getArtifactPath(taskName, packaging.extension), packaging, permission),
            "Unexpected $permission before manifest change",
        )
        val manifest = result.projectDir / "src" / "AndroidManifest.xml"
        manifest.writeText(
            manifest.readText().replace(
                "<application",
                "<uses-permission android:name=\"$permission\" />\n    <application",
            )
        )
        val rebuiltResult = runCli(
            projectDir = result.projectDir,
            packaging.command,
            configureAndroidHome = true,
        )
        assertTrue(
            declaresPermission(rebuiltResult.getArtifactPath(taskName, packaging.extension), packaging, permission),
            "Expected $permission after manifest change",
        )
    }

    @ParameterizedTest(name = "{displayName}; packaging={0}")
    @EnumSource(Packaging::class)
    fun `artifact is rebuilt when jniLibs change`(packaging: Packaging) = runSlowTest {
        val taskName = packaging.taskName("jni-libs")
        val result = runCli(
            projectDir = testProject("android/jni-libs"),
            packaging.command,
            configureAndroidHome = true,
        )
        val newAbiLib = "${packaging.contentRoot}lib/armeabi-v7a/libtest.so"
        assertFalse(
            zipEntryExists(result.getArtifactPath(taskName, packaging.extension), newAbiLib),
            "Unexpected $newAbiLib before jniLibs change",
        )
        val jniLibs = result.projectDir / "jniLibs"
        val newAbiDir = (jniLibs / "armeabi-v7a").createDirectories()
        (jniLibs / "arm64-v8a" / "libtest.so").copyTo(newAbiDir / "libtest.so")
        val rebuiltResult = runCli(
            projectDir = result.projectDir,
            packaging.command,
            configureAndroidHome = true,
        )
        assertTrue(
            zipEntryExists(rebuiltResult.getArtifactPath(taskName, packaging.extension), newAbiLib),
            "Expected $newAbiLib after jniLibs change",
        )
    }

    /**
     * Regression test for KTC-5751.
     *
     * The runtime classpath of this project contains several pairs of artifacts that share the exact same file
     * name in different directories (e.g. `lifecycle-runtime-android-2.11.0.aar` published under both
     * `androidx.lifecycle` and `org.jetbrains.androidx.lifecycle`).
     *
     * AGP names its Java resource merger inputs after the Gradle component identifier of each runtime classpath
     *  entry and persists those names in the incremental merger state. Before the fix, the entries were passed to Gradle as
     * coordinate-less file dependencies, their identifiers only carried the file name, so these pairs become
     * indistinguishable, and the second (incremental) build fails with "Unknown file: META-INF/...".
     */
    @Test
    fun `incremental build succeeds when dependency artifacts share file names`() = runSlowTest {
        val taskName = ":duplicate-dependency-file-names:buildAndroidDebug"
        val result = runCli(
            projectDir = testProject("android/duplicate-dependency-file-names"),
            "task", taskName,
            configureAndroidHome = true,
        )

        // The runtime dependencies must reach Gradle with an identity that distinguishes same-named artifacts,
        // which their file name alone does not.
        val generatedSettings = result.getTaskOutputPath(taskName) / "gradle-project" / "settings.gradle.kts"
        val generatedSettingsText = generatedSettings.readText()
        val ids = Regex(""""id":"([^"]*)"""").findAll(generatedSettingsText).map { it.groupValues[1] }.toList()
        assertTrue(ids.isNotEmpty(), "No runtime dependency identities found in $generatedSettings")
        assertEquals(
            ids.size,
            ids.distinct().size,
            "Runtime dependencies were passed to Gradle with colliding identities: " +
                    ids.groupBy { it }.filterValues { it.size > 1 }.keys,
        )
        // Sanity check that this project does exercise the same-file-name case in the first place: the androidx and
        // the org.jetbrains.androidx flavours of this artifact are both on the runtime classpath.
        val sameNamedArtifact = "lifecycle-runtime-android-2.11.0.aar"
        assertEquals(
            2,
            ids.count { it.endsWith("/$sameNamedArtifact") },
            "Expected two distinct artifacts named $sameNamedArtifact among $ids",
        )

        val sourceFile = result.projectDir / "src" / "com" / "jetbrains" / "sample" / "app" / "MainActivity.kt"
        sourceFile.writeText(sourceFile.readText().replace("Hello", "Hello again"))

        // The incremental Gradle build must not fail on the colliding Java resource merger inputs.
        runCli(
            projectDir = result.projectDir,
            "task", taskName,
            configureAndroidHome = true,
        )
    }

    // KTC-5434
    @Test
    fun `Android APK does not contain legacy storage or phone permissions`() = runSlowTest {
        val taskName = ":simple:buildAndroidDebug"
        val result = runCli(
            projectDir = testProject("android/simple"),
            "task", taskName,
            configureAndroidHome = true,
        )
        val permissions = apkPermissions(result.getArtifactPath(taskName))

        [
            "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.READ_PHONE_STATE",
        ].forEach { permission ->
            assertTrue(permission !in permissions, "$permission must not be declared by the APK")
        }
    }

    @AfterTest
    fun tearDown() {
        ConnectorServices.reset()
    }

    private fun assertThemeContainsInResources(resourcesPath: Path, themeReference: Int) {
        val res = BinaryResourceFile((resourcesPath).readBytes())
        val chunk = res.chunks[0] as ResourceTableChunk
        val blamer = ArscBlamer(chunk)
        blamer.blame()
        val a = BinaryResourceIdentifier.create(themeReference)
        assertTrue(blamer.typeChunks.any { it.containsResource(a) })
    }

    private fun getThemeReferenceFromAndroidManifest(extractedApkPath: Path): Int {
        val decodedXml = BinaryXmlParser.decodeXml(
            "AndroidManifest.xml",
            (extractedApkPath / "AndroidManifest.xml").readBytes()
        )
        val decodedXmlString = decodedXml.decodeToString()
        val groups = "android:theme=\"@ref/(.*)\"".toRegex().find(decodedXmlString)
        val hex = groups?.groupValues?.get(1) ?: fail("There is no android theme reference in AndroidManifest.xml")
        val themeReference = hex.removePrefix("0x").toInt(16)
        return themeReference
    }

    enum class Packaging(val extension: String, val contentRoot: String, val command: String) {
        Apk("apk", "", "build"),
        Bundle("aab", "base/", "package");

        fun taskName(module: String) = when (this) {
            Apk -> ":$module:buildAndroidDebug"
            Bundle -> ":$module:bundleAndroid"
        }
    }

    private suspend fun declaresPermission(artifact: Path, packaging: Packaging, permission: String): Boolean =
        when (packaging) {
            Packaging.Apk -> permission in apkPermissions(artifact)
            // The bundle manifest is protobuf-encoded, so the permission name is stored as plain UTF-8 text
            Packaging.Bundle -> artifact.useZipFile { zip ->
                zip.useZipEntryStream("base/manifest/AndroidManifest.xml") {
                    it?.readBytes()?.decodeToString()?.contains(permission) ?: false
                }
            }
        }

    private suspend fun apkPermissions(apkPath: Path): String = AndroidTools.prepareForTests()
        .aapt2("dump", "permissions", apkPath.toString())
        .checkExitCodeIsZero().stdout

    private fun zipEntryExists(zipPath: Path, entryName: String): Boolean =
        zipPath.useZipFile { it.getEntry(entryName) != null }

    private fun AmperCliResult.getArtifactPath(taskName: String, extension: String = "apk"): Path =
        getTaskOutputPath(taskName)
            .walk(PathWalkOption.BREADTH_FIRST)
            .firstOrNull { it.extension.equals(extension, ignoreCase = true) }
            ?: fail("artifact not found")

    private suspend fun assertClassContainsInApk(dalvikFqn: String, apkPath: Path) {
        val extractedApkPath = apkPath.parent.resolve("extractedApk")
        extractFileToLocation(apkPath, extractedApkPath)
        val typesInDexes = extractedApkPath
            .walk()
            .filter { it.extension == "dex" }
            .flatMap { dex ->
                val dexFile = DexFileFactory.loadDexFile(dex.toFile(), Opcodes.forApi(34))
                dexFile.classes
            }
            .map { it.type }
        assertContains(typesInDexes.toList(), dalvikFqn)
    }

    private suspend fun assertFileContainsInBundle(fileName: String, bundlePath: Path) {
        val extractedAabPath = bundlePath.parent.resolve("extractedBundle")
        extractFileToLocation(bundlePath, extractedAabPath)
        val files = extractedAabPath
            .walk()
            .map { it.name }
        assertContains(files.toList(), fileName)
    }

    private suspend fun assertFileWithExtensionDoesNotContainInBundle(extension: String, bundlePath: Path) {
        val extractedApkPath = bundlePath.parent.resolve("extractedBundle")
        extractFileToLocation(bundlePath, extractedApkPath)
        val typesInDexes = extractedApkPath
            .walk()
            .map { it.extension }
            .filter { it.equals(extension, ignoreCase = true) }
        assertEquals(0, typesInDexes.toList().size)
    }
}
