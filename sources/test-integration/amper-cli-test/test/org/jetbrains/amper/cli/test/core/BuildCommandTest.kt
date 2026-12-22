/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.cli.test.core

import org.jetbrains.amper.cli.test.CliTestBase
import org.jetbrains.amper.cli.test.utils.assertJavaIncrementalCompilationState
import org.jetbrains.amper.cli.test.utils.assertStderrContains
import org.jetbrains.amper.cli.test.utils.assertStderrDoesNotContain
import org.jetbrains.amper.cli.test.utils.assertStdoutContains
import org.jetbrains.amper.cli.test.utils.assertStdoutDoesNotContain
import org.jetbrains.amper.cli.test.utils.getTaskOutputPath
import org.jetbrains.amper.cli.test.utils.readTelemetrySpans
import org.jetbrains.amper.cli.test.utils.runSlowTest
import org.jetbrains.amper.cli.test.utils.withTelemetrySpans
import org.jetbrains.amper.frontend.schema.MinVersions
import org.jetbrains.amper.test.AmperCliResult
import org.jetbrains.amper.test.MacOnly
import org.jetbrains.amper.test.MacOrLinuxOnly
import org.jetbrains.amper.test.WindowsOnly
import org.jetbrains.amper.test.assertEqualsWithDiff
import org.jetbrains.amper.test.spans.assertEachKotlinNativeCompilationSpan
import org.jetbrains.amper.test.spans.assertSingleKotlinCompilation
import org.jetbrains.amper.test.spans.assertSingleKotlinJvmCompilationSpan
import org.jetbrains.amper.test.spans.kotlinJvmCompilationSpans
import org.jetbrains.amper.test.spans.withAmperModule
import org.jetbrains.amper.test.spans.withFragment
import org.junit.jupiter.api.Tag
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import java.nio.file.Path
import java.util.jar.Attributes
import java.util.jar.JarFile
import kotlin.io.path.Path
import kotlin.io.path.deleteExisting
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.pathString
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.walk
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

@ParameterizedTest(name = "{displayName}; jps={0}")
@ValueSource(booleans = [true, false])
@Target(AnnotationTarget.FUNCTION)
private annotation class RunWithAndWithoutJic

@Tag("cli-test-group-core")
class AmperBuildTest : CliTestBase() {

    @RunWithAndWithoutJic
    fun `build command succeeds in jvm-default-compiler-settings`(compileJavaIncrementally: Boolean) = runSlowTest {
        runCliWithOrWithoutJps(
            projectDir = testProject("jvm-default-compiler-settings"),
            "build",
            compileJavaIncrementally = compileJavaIncrementally,
        )
    }

    @Test
    fun `build command produces a jar for jvm in kmp project`() = runSlowTest {
        val result = runCli(
            projectDir = testProject("multiplatform-input"),
            "build", "-p", "jvm",
        )

        assertTrue {
            val file = result.getTaskOutputPath(":shared:jarJvm") / "shared-jvm.jar"
            file.exists()
        }
    }

    // KTC-5893
    @Test
    fun `build fails when the selected module does not support the selected platform`() = runSlowTest {
        val result = runCli(
            projectDir = testProject("multiplatform-input"),
            "build", "-m", "jvm-app", "-p", "linuxX64",
            expectedExitCode = 1,
            assertEmptyStdErr = false,
        )
        result.assertStderrContains(
            """
            ERROR: Requested module(s) do not support the requested platform(s).

            Requested modules: jvm-app
            Requested unsupported platforms: linuxX64
            Platforms supported by all requested modules: jvm
            """.trimIndent()
        )
    }

    // KTC-5893
    @Test
    fun `build fails when the selected modules do not support the selected platforms`() = runSlowTest {
        val result = runCli(
            projectDir = testProject("multiplatform-input"),
            "build", "-m", "shared", "-m", "jvm-app", "-p", "linuxX64", "-p", "mingwX64",
            expectedExitCode = 1,
            assertEmptyStdErr = false,
        )
        result.assertStderrContains(
            """
            ERROR: Requested module(s) do not support the requested platform(s).

            Requested modules: jvm-app shared
            Requested unsupported platforms: linuxX64 mingwX64
            Platforms supported by all requested modules: jvm
            """.trimIndent()
        )
    }

    // KTC-5893
    @Test
    fun `build fails when no selected module supports the selected platform and the modules share no platforms`() = runSlowTest {
        val result = runCli(
            projectDir = testProject("multiplatform-input"),
            "build", "-m", "jvm-app", "-m", "macos-app", "-p", "linuxX64",
            expectedExitCode = 1,
            assertEmptyStdErr = false,
        )
        result.assertStderrContains(
            """
            ERROR: Requested module(s) do not support the requested platform(s).

            Requested modules: jvm-app macos-app
            Requested unsupported platforms: linuxX64
            Platforms supported by all requested modules: none
            """.trimIndent()
        )
    }

    // KTC-5395
    @Test
    fun `internal declarations are accessible in native test source sets`() = runSlowTest {
        runCli(
            projectDir = testProject("simple-mp-test"),
            "build", "--platform=linuxX64",
        )
    }

    @Test
    @MacOnly
    fun `KTC-5816 hides zcm linker warning`() = runSlowTest {
        val projectDir = testProject("ios/interop")
        val moduleFile = projectDir.resolve("module.yaml")
        moduleFile.writeText(
            moduleFile.readText() + """

            dependencies@iosSimulatorArm64:
              - org.jetbrains.compose.ui:ui-uikit-iossimulatorarm64:1.11.1
            """.trimIndent()
        )

        val result = runCli(
            projectDir = projectDir,
            "build", "-p", "iosSimulatorArm64",
            assertEmptyStdErr = false,
        )

        val unexpectedOutput = "'+zcm' is not a recognized feature for this target (ignoring feature)"
        result.assertStdoutDoesNotContain(unexpectedOutput)
        result.assertStderrDoesNotContain(unexpectedOutput)
    }

    @Test
    fun `explicit api mode is applied to production sources but ignored for test sources`() = runSlowTest {
        val result = runCli(projectDir = testProject("jvm-explicit-api"), "build")

        with(result.readTelemetrySpans()) {
            kotlinJvmCompilationSpans.withFragment("main").assertSingleKotlinCompilation {
                hasCompilerArgument("-Xexplicit-api=strict")
            }
            kotlinJvmCompilationSpans.withFragment("test").assertSingleKotlinCompilation {
                doesNotHaveCompilerArgument("-Xexplicit-api")
            }
        }
    }

    @Test
    fun `explicit api mode strict reports violations as errors`() = runSlowTest {
        val result = runCli(
            projectDir = testProject("jvm-explicit-api-violations"),
            "build",
            expectedExitCode = 1,
            assertEmptyStdErr = false,
        )

        result.readTelemetrySpans().assertSingleKotlinJvmCompilationSpan {
            hasCompilerArgument("-Xexplicit-api=strict")
        }
        explicitApiViolationDiagnostics(severity = "ERROR").forEach { result.assertStderrContains(it) }
    }

    @Test
    fun `explicit api mode warning reports violations as warnings`() = runSlowTest {
        val projectDir = testProject("jvm-explicit-api-violations")
        projectDir.resolve("module.yaml").replaceInText("explicitApi: strict", "explicitApi: warning")

        val result = runCli(projectDir = projectDir, "build")

        result.readTelemetrySpans().assertSingleKotlinJvmCompilationSpan {
            hasCompilerArgument("-Xexplicit-api=warning")
        }
        explicitApiViolationDiagnostics(severity = "WARNING").forEach { result.assertStdoutContains(it) }
    }

    @Test
    fun `explicit api mode disable doesn't add any compiler option`() = runSlowTest {
        val projectDir = testProject("jvm-explicit-api-violations")
        projectDir.resolve("module.yaml").replaceInText("explicitApi: strict", "explicitApi: disable")

        val result = runCli(projectDir = projectDir, "build")

        result.readTelemetrySpans().assertSingleKotlinJvmCompilationSpan {
            doesNotHaveCompilerArgument("-Xexplicit-api")
        }
    }

    /**
     * The diagnostics expected for the violations of the `jvm-explicit-api-violations` test project, reported with the
     * given [severity].
     */
    private fun explicitApiViolationDiagnostics(severity: String): List<String> {
        val filePath = Path("src/lib.kt").pathString
        return [
            """
               |    ╭─ $severity: Visibility must be specified in explicit API mode.
               |    │ → $filePath:3:1 (jvm-explicit-api-violations)
               |    │
               |  3 │ class Lib {
               |    │ ⌃⌃⌃⌃⌃⌃⌃⌃⌃
               |    ╰─
            """.trimMargin(),
            """
               |    ╭─ $severity: Visibility must be specified in explicit API mode.
               |    │ → $filePath:4:5 (jvm-explicit-api-violations)
               |    │
               |  4 │     fun greeting() = "Hello, World!"
               |    │     ⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃
               |    ╰─
            """.trimMargin(),
            """
               |    ╭─ $severity: Return type must be specified in explicit API mode.
               |    │ → $filePath:4:9 (jvm-explicit-api-violations)
               |    │
               |  4 │     fun greeting() = "Hello, World!"
               |    │         ⌃⌃⌃⌃⌃⌃⌃⌃
               |    ╰─
            """.trimMargin(),
        ]
    }

    @Test
    fun `incremental jvm build`() = runSlowTest {
        val projectDir = testProject("incremental-compilation")
        val result1 = runCli(projectDir = projectDir, "build")
        result1.withTelemetrySpans {
            kotlinJvmCompilationSpans.withAmperModule("shared").assertTimes(2) // main & test
            kotlinJvmCompilationSpans.withAmperModule("app").assertSingle() // no tests
        }

        val result2 = runCli(projectDir = projectDir, "build")
        result2.withTelemetrySpans {
            kotlinJvmCompilationSpans.assertNone() // no recompilation (avoidance)
        }

        val resultRun = runCli(projectDir = projectDir, "run")
        resultRun.assertStdoutContains("Hello, World!")

        val appClasses = resultRun.buildDir / "artifacts/CompiledJvmArtifact/appjvm/kotlin-output"
        val appClassesState = computeFileStates(appClasses)

        projectDir.resolve("shared/src/World.kt").replaceInText("\"World\"", "\"New World\"")

        val resultModifiedRun = runCli(projectDir = projectDir, "run")
        resultModifiedRun.withTelemetrySpans {
            kotlinJvmCompilationSpans.withAmperModule("shared").assertSingle() // tests don't need recompilation
            // we still have a span for the main compilation because IC operates inside it
            kotlinJvmCompilationSpans.withAmperModule("app").assertSingle()
        }
        resultModifiedRun.assertStdoutContains("Hello, New World!")
        assertEquals(appClassesState, computeFileStates(appClasses), "Classes in 'app' module shouldn't have changed thanks to incremental compilation")

        val worldClass = resultModifiedRun.buildDir / "artifacts/CompiledJvmArtifact/sharedjvm/kotlin-output/World.class"
        assertEquals(65 /* for Java 21 */, majorClassVersion(worldClass), "Classes should initially target bytecode 21 (major version 65)")

        projectDir.resolve("common.module-template.yaml").replaceInText("release: 21", "release: 17")
        runCli(projectDir = projectDir, "build")
        assertEquals(61 /* for Java 17 */, majorClassVersion(worldClass), "Classes should be recompiled to bytecode 17 (major version 61)")
    }

    // KTC-6080
    @Test
    @WindowsOnly
    fun `build cache copied from macOS`() = runSlowTest {
        assertBuildWithCorruptedCache(corruptedPath = "/Users/someone/project/build")
    }

    // KTC-6080
    @Test
    @MacOrLinuxOnly
    fun `build cache copied from Windows`() = runSlowTest {
        assertBuildWithCorruptedCache(corruptedPath = """C:\Users\someone\project\build""")
    }

    // KTC-6080
    @Test
    fun `build cache with relative paths`() = runSlowTest {
        assertBuildWithCorruptedCache(corruptedPath = "./relative/build")
    }

    /**
     * Builds the project, replaces its build directory in the incremental state files with the given [corruptedPath],
     * and checks the next build.
     *
     * If the [corruptedPath] is absolute on the current OS (e.g. macOS <-> Linux), the cache is just invalidated and the
     * build succeeds. Otherwise, the corrupted cache is reported as a user error.
     */
    private suspend fun assertBuildWithCorruptedCache(corruptedPath: String) {
        val projectDir = testProject("jvm-default-compiler-settings")
        val buildDir = runCli(projectDir = projectDir, "build").buildDir
        replacePathInStateFiles(buildDir, originalPath = buildDir.pathString, corruptedPath = corruptedPath)
        val result = runCli(projectDir = projectDir, "build", expectedExitCode = 1, assertEmptyStdErr = false)
        result.assertStderrContains("The build cache seems to have been moved or copied from another OS")
    }

    /**
     * Replaces the [originalPath] prefix of the paths recorded in the incremental state files with [corruptedPath].
     *
     * The state files are JSON, so both paths are JSON-escaped (e.g. backslashes in Windows paths) before replacing.
     */
    private fun replacePathInStateFiles(buildDir: Path, originalPath: String, corruptedPath: String) {
        (buildDir / "incremental.state").listDirectoryEntries().forEach { stateFile ->
            stateFile.writeText(
                stateFile.readText().replace(
                    originalPath.jsonEscaped(),
                    corruptedPath.jsonEscaped(),
                )
            )
        }
    }

    private fun String.jsonEscaped(): String = Json.encodeToString(this).removeSurrounding("\"")

    @Test
    fun `incremental jvm build restores deleted output class files`() = runSlowTest {
        val projectDir = testProject("incremental-compilation")
        val resultRun = runCli(projectDir = projectDir, "run")
        resultRun.assertStdoutContains("Hello, World!")

        val appClasses = resultRun.buildDir / "artifacts/CompiledJvmArtifact/appjvm/kotlin-output"
        val sharedClasses = resultRun.buildDir / "artifacts/CompiledJvmArtifact/sharedjvm/kotlin-output"

        // Simulate an external deletion of compiler outputs (e.g. a user cleaning up files by hand)
        val mainClass = appClasses / "MainKt.class"
        val worldClass = sharedClasses / "World.class"
        assertTrue(mainClass.exists(), "Expected '$mainClass' to exist after the initial build")
        assertTrue(worldClass.exists(), "Expected '$worldClass' to exist after the initial build")
        mainClass.deleteExisting()
        worldClass.deleteExisting()

        val resultAfterDeletion = runCli(projectDir = projectDir, "run")
        assertTrue(mainClass.exists(), "Deleted output file '$mainClass' should have been restored by recompilation")
        assertTrue(worldClass.exists(), "Deleted output file '$worldClass' should have been restored by recompilation")
        resultAfterDeletion.assertStdoutContains("Hello, World!")
    }

    @Test
    fun `incremental jvm build snapshots a module dependency once for all its dependents`() = runSlowTest {
        val projectDir = testProject("incremental-compilation")
        val result = runCli(projectDir = projectDir, "build")

        val kotlinOutputSnapshots = (result.buildDir / "ic-cache/classpath-snapshots")
            .listDirectoryEntries("*kotlin-output-*.abi")
            .map { it.name }
        // 'shared' main classes are on the classpath of both 'app' and 'shared' tests, so we should have a single module ABI
        assertEquals(1, kotlinOutputSnapshots.size, "Expected a single snapshot of 'shared' classes, got: $kotlinOutputSnapshots")
        assertTrue(
            kotlinOutputSnapshots.single().startsWith("shared"),
            "Snapshot should be named after the dependency module, got: ${kotlinOutputSnapshots.single()}",
        )
    }

    @Test
    fun `incremental jvm build snapshots the same classpath entry separately per Kotlin version`() = runSlowTest {
        val projectDir = testProject("incremental-compilation-multiple-kotlin-versions")
        val result = runCli(projectDir = projectDir, "build")

        val datetimeSnapshots = (result.buildDir / "ic-cache/classpath-snapshots")
            .listDirectoryEntries("kotlinx-datetime-jvm-*.abi")
        assertEquals(2, datetimeSnapshots.size, "Expected one snapshot per Kotlin version, got: $datetimeSnapshots")
    }

    @Test
    fun `incremental java build restores deleted output class files`() = runSlowTest {
        val projectDir = testProject("java-incremental-compilation")
        val resultRun = runCli(projectDir = projectDir, "run")
        resultRun.assertStdoutContains("Hello, World!")
        resultRun.assertJavaIncrementalCompilationState(compileJavaIncrementally = true, moduleName = "app")
        resultRun.assertJavaIncrementalCompilationState(compileJavaIncrementally = true, moduleName = "shared")

        val appClasses = resultRun.buildDir / "artifacts/CompiledJvmArtifact/appjvm/java-output"
        val sharedClasses = resultRun.buildDir / "artifacts/CompiledJvmArtifact/sharedjvm/java-output"

        // Simulate an external deletion of compiler outputs (e.g. a user cleaning up files by hand)
        val mainClass = appClasses / "apkg/Main.class"
        val worldClass = sharedClasses / "spkg/World.class"
        assertTrue(mainClass.exists(), "Expected '$mainClass' to exist after the initial build")
        assertTrue(worldClass.exists(), "Expected '$worldClass' to exist after the initial build")
        mainClass.deleteExisting()
        worldClass.deleteExisting()

        val resultAfterDeletion = runCli(projectDir = projectDir, "run")
        assertTrue(mainClass.exists(), "Deleted output file '$mainClass' should have been restored by recompilation")
        assertTrue(worldClass.exists(), "Deleted output file '$worldClass' should have been restored by recompilation")
        resultAfterDeletion.assertStdoutContains("Hello, World!")
    }

    private fun majorClassVersion(classFile: Path): Int {
        val classBytes = classFile.readBytes() // it's small enough to be OK
        // sanity check that we're reading a class file
        check(0xCA.toByte() == classBytes[0])
        check(0xFE.toByte() == classBytes[1])
        check(0xBA.toByte() == classBytes[2])
        check(0xBE.toByte() == classBytes[3])

        return ((classBytes[6].toInt() and 0xFF) shl 8) or
                (classBytes[7].toInt() and 0xFF)
    }

    private fun computeFileStates(dir: Path): List<String> = dir.listDirectoryEntries()
        .map { "${it.name}-${it.getLastModifiedTime().toInstant()}" }
        .sorted()

    private fun Path.replaceInText(oldValue: String, newValue: String) {
        writeText(readText().replace(oldValue, newValue))
    }

    @RunWithAndWithoutJic
    fun `build jar with main class`(useJavaIncrementalCompilation: Boolean) = runSlowTest {
        val result = runCliWithOrWithoutJps(
            projectDir = testProject("java-kotlin-mixed"),
            "build",
            compileJavaIncrementally = useJavaIncrementalCompilation,
            )

        val jarPath = result.getTaskOutputPath(":java-kotlin-mixed:jarJvm").resolve("java-kotlin-mixed-jvm.jar")
        assertTrue(jarPath.isRegularFile(), "${jarPath.pathString} should exist and be a file")

        JarFile(jarPath.toFile()).use { jar ->
            val mainClass = jar.manifest.mainAttributes[Attributes.Name.MAIN_CLASS] as? String
            assertNotNull(mainClass, "The ${Attributes.Name.MAIN_CLASS} attribute should be present")
            assertEquals("bpkg.MainKt", mainClass)

            val entryNames = jar.entries().asSequence().map { it.name }.toList()
            val expectedEntriesInOrder = listOf(
                "META-INF/MANIFEST.MF",
                "META-INF/",
                "META-INF/java-kotlin-mixed.kotlin_module",
                "apkg/",
                "apkg/AClass.class",
                "bpkg/",
                "bpkg/BClass.class",
                "bpkg/MainKt.class",
            )
            assertEquals(expectedEntriesInOrder, entryNames)
        }
    }

    @Test
    fun `failed kotlinc compilation message`() = runSlowTest {
        val r = runCli(
            projectDir = testProject("multi-module-failed-kotlinc-compilation"),
            "build",
            expectedExitCode = 1,
            assertEmptyStdErr = false,
        )
        val path = Path("shared/src/World.kt")
        val expectedStderr = """
                ╭─ ERROR: Unresolved reference 'XXXX'.
                │ → $path:2:26 (shared)
                │
              2 │     fun get() : String = XXXX
                │                          ⌃⌃⌃⌃
                ╰─
            
            ERROR: Task ':shared:compileJvm' failed: Kotlin compilation failed with 1 errors (see above)
        """.trimIndent()
        assertEquals(expectedStderr.trim(), r.stderr.trim())
    }

    @Test
    fun `simple multiplatform cli should compile windows on any platform`() = runSlowTest {
        val projectContext = testProject("simple-multiplatform-cli")
        val result = runCli(projectDir = projectContext, "build", "--platform=mingwX64")

        assertTrue("build must generate a 'windows-cli.exe' file somewhere") {
            result.buildDir.walk().any { it.name == "windows-cli.exe" }
        }
    }

    @Test
    fun `failed dependency resolution message`() = runSlowTest {
        val r = runCli(
            projectDir = testProject("multi-module-failed-resolve"),
            "build",
            expectedExitCode = 1,
            assertEmptyStdErr = false,
        )

        // The order and set of "ERROR: Task ..." lines is non-deterministic depending on task execution
        // order and which tasks fail first, so we exclude them here and assert on the diagnostic block only.
        val actualStderr = r.stderr.lines()
            .filter { it.isNotBlank() }
            .filterNot { it.startsWith("ERROR: Task ") }
            .joinToString("\n")

        val expected = """
        |    ╭─ ERROR: Unable to resolve dependency org.junit.jupiter:junit-jupiter-api:9999
        |    │   Unable to download checksums of file junit-jupiter-api-9999.pom
        |    │   Unable to download checksums of file junit-jupiter-api-9999.module
        |    │ Repositories used for resolution:
        |    │   - https://cache-redirector.jetbrains.com/kotlin/repo1.maven.org/maven2
        |    │   - https://maven.google.com
        |    │
        |    │ → shared${File.separator}module.yaml:6:5
        |    │
        |  6 │   - org.junit.jupiter:junit-jupiter-api:9999
        |    │     ⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃
        |    ╰─
        """.trimMargin()

        assertEquals(expected, actualStderr)
    }

    @Test
    fun `run build issues warning about unsupported build variant`() = runSlowTest {
        val projectRoot = testProject("jvm-resources")

        val result1 = runCli(
            projectDir = projectRoot,
            "build", "-v", "debug",
        )

        result1.assertStdoutContains(
            "Explicit -v/--variant argument is ignored because none of the selected platforms (jvm) support build variants."
        )

        val result2 = runCli(
            projectDir = projectRoot,
            "build",
        )

        result2.assertStdoutDoesNotContain(
            "Explicit -v/--variant argument is ignored because none of the selected platforms (jvm) support build variants."
        )
    }

    @Test
    fun `native linker options are respected`() = runSlowTest {
        val projectRoot = testProject("native-linker-options")
        val result = runCli(projectDir = projectRoot, "build")

        result.readTelemetrySpans().assertEachKotlinNativeCompilationSpan {
            hasCompilerArgument("-linker-option=-Wl,--as-needed")
            hasCompilerArgument("-linker-option=-Wl,-Bstatic")
            hasCompilerArgument("-linker-option=-lz")
        }
    }

    @Test
    fun `kotlin compiler dev version`() = runSlowTest {
        val projectContext = testProject("kotlin-dev-version")
        runCli(projectDir = projectContext, "build") // just test that it builds
    }

    @Test
    fun `kotlin errors are reported structurally`() = runSlowTest {
        val projectContext = testProject("kotlin-diagnostics-errors")
        val result = runCli(
            projectDir = projectContext,
            "build",
            expectedExitCode = 1,
            assertEmptyStdErr = false,
        )
        val filePath = Path("src/main.kt").pathString

        result.assertStderrContains("""
           |    ╭─ ERROR: Cannot infer type for type parameter 'B'. Specify it explicitly.
           |    │ → $filePath:8:9 (kotlin-diagnostics-errors)
           |    │
           |  8 │     "a" to unknownValue
           |    │         ⌃⌃
           |    ╰─
        """.trimMargin())

        result.assertStderrContains("""
           |    ╭─ ERROR: Unresolved reference 'unknownValue'.
           |    │ → $filePath:8:12 (kotlin-diagnostics-errors)
           |    │
           |  8 │     "a" to unknownValue
           |    │            ⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃
           |    ╰─
        """.trimMargin())

        result.assertStderrContains("""
           |    ╭─ ERROR: Argument type mismatch: actual type is 'String', but 'Int' was expected.
           |    │ → $filePath:10:9 (kotlin-diagnostics-errors)
           |    │
           |    │         ⌄⌄⌄
           | 10 │     foo(""${'"'}
           | 11 │         multiline
           | 12 │     ""${'"'}.trimIndent())
           |    │ ⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃⌃
           |    ╰─
        """.trimMargin())
    }

    @Test
    fun `kotlin warnings are reported structurally`() = runSlowTest {
        val projectContext = testProject("kotlin-diagnostics-warnings")
        val result = runCli(projectDir = projectContext, "build")
        val filePath = Path("src/main.kt").pathString
        result.assertStdoutContains("""
           |    ╭─ WARNING: Unused return value of 'foo'.
           |    │ → $filePath:9:5 (kotlin-diagnostics-warnings)
           |    │
           |  9 │     foo()
           |    │     ⌃⌃⌃
           |    ╰─
        """.trimMargin())

        result.assertStdoutContains("""
           |    ╭─ WARNING: Expression is unused.
           |    │ → $filePath:11:5 (kotlin-diagnostics-warnings)
           |    │
           |    │     ⌄⌄⌄
           | 11 │     ""${'"'}
           | 12 │         multiline
           | 13 │     ""${'"'}
           |    │ ⌃⌃⌃⌃⌃⌃⌃
           |    ╰─
        """.trimMargin())
    }

    @Test
    fun `kotlin native warnings are reported structurally`() = runSlowTest {
        // we'll have a Build Tools API variant when it's ready and we use it for some higher version of Kotlin
        val projectContext = testProject("native-diagnostics-warnings-from-cli")
        val result = runCli(projectDir = projectContext, "build")
        val filePath = Path("src/main.kt").pathString

        // Messages without a source location are reported as global problems
        result.assertStdoutContains("WARNING: flag is not supported by this version of the compiler: -Xfoo-bar")

        // The same file is compiled once per native platform, but the warning must only be reported once
        result.assertStdoutContains("""
           |    ╭─ WARNING: 'fun oldFun(): Unit' is deprecated. Use newFun() instead.
           |    │ → $filePath:11:5 (native-diagnostics-warnings-from-cli)
           |    │
           | 11 │     oldFun()
           |    │     ⌃⌃⌃⌃⌃⌃
           |    ╰─
        """.trimMargin(), expectedOccurrences = 1)

        // The range of this warning spans lines 16 to 18, but the CLI compiler only prints the first line of the
        // snippet, so we can only highlight that first line (unlike compilations through the Build Tools API).
        result.assertStdoutContains("""
           |    ╭─ WARNING: expression is unused.
           |    │ → $filePath:16:5 (native-diagnostics-warnings-from-cli)
           |    │
           | 16 │     ""${'"'}
           |    │     ⌃⌃⌃
           |    ╰─
        """.trimMargin())
    }

    @Test
    fun `kotlin warnings are replayed from incremental cache`() = runSlowTest {
        val projectContext = testProject("kotlin-diagnostics-warnings")
        val filePath = Path("src/main.kt").pathString
        val firstWarning = """
           |    ╭─ WARNING: Unused return value of 'foo'.
           |    │ → $filePath:9:5 (kotlin-diagnostics-warnings)
           |    │
           |  9 │     foo()
           |    │     ⌃⌃⌃
           |    ╰─
        """.trimMargin()

        val firstRun = runCli(projectDir = projectContext, "build")
        firstRun.assertStdoutContains(firstWarning)

        val secondRun = runCli(projectDir = projectContext, "build")
        secondRun.readTelemetrySpans().kotlinJvmCompilationSpans.assertNone()
        secondRun.assertStdoutContains(firstWarning)
    }

    @Test
    fun `wasm js app should compile wasm js`() = runSlowTest {
        val projectContext = testProject("wasm-js-app")
        val result = runCli(projectDir = projectContext, "build", "--platform=wasmJs")

        assertTrue {
            val wasmFile = result.getTaskOutputPath(":wasm-js-app:buildWasmJsAppWasmJsDebug") / "wasm-js-app.wasm"
            wasmFile.exists()
        }
    }

    // KTC-6203
    @Test
    fun `js app build links js executable`() = runSlowTest {
        val result = runCli(projectDir = testProject("js-app"), "build")

        val entryFile = result.jsAppDebugOutputDir / "js-app.mjs"
        assertTrue(entryFile.exists(), "'build' must link the js/app executable, but $entryFile was not found")
    }

    // KTC-6203
    @Test
    fun `js app rebuild after a source change keeps the entry file name`() = runSlowTest {
        val projectDir = testProject("js-app")
        runCli(projectDir = projectDir, "build")

        val mainFile = projectDir / "src/main.kt"
        mainFile.writeText(mainFile.readText().replace("Hello, world!", "Hello, edited!"))
        val result = runCli(projectDir = projectDir, "build")

        val outputDir = result.jsAppDebugOutputDir
        assertTrue(
            (outputDir / "js-app.mjs").exists(),
            "js-app.mjs must still be there after a rebuild, but only found ${outputDir.listDirectoryEntries().map { it.name }}",
        )
        assertTrue(
            outputDir.walk().any { it.name == "main.mjs" && "Hello, edited!" in it.readText() },
            "The rebuilt executable must contain the updated code",
        )
    }

    @Test
    fun `js app without sources fails with a readable error`() = runSlowTest {
        val projectDir = newEmptyProjectDir(setupWrappers = true)
        (projectDir / "module.yaml").writeText("product: js/app")

        val result = runCli(projectDir = projectDir, "build", expectedExitCode = 1, assertEmptyStdErr = false)

        result.assertStderrContains(
            "Unable to link JS application: there are no sources in fragments [common, js, web] of module 'new'."
        )
    }

    private val AmperCliResult.jsAppDebugOutputDir: Path
        get() = buildDir / "artifacts/CompiledWebArtifact/js-appjsdebug/kotlin-output"

    // JIC doesn't have the same lowest JDK, so this is not redundant with the other "lowest JDK for JVM" test
    @Test
    fun `build Java incrementally works with lowest supported JDK`() = runSlowTest {
        runCli(projectDir = testProject("java-ic-lowest-jdk"), "build")
    }

    @Test
    fun `jvm hello world with lowest supported JDK`() = runSlowTest {
        val projectDir = testProject("jvm-custom-jdk-lowest")
        val moduleFile = projectDir.resolve("module.yaml")
        moduleFile.writeText(moduleFile.readText().replace("{{MIN_JDK_VERSION}}", MinVersions.jdk.toString()))
        runCli(projectDir = projectDir, "build")
    }

    @RunWithAndWithoutJic
    fun `jvm hello world with highest supported JDK`(compileJavaIncrementally: Boolean) = runSlowTest {
        runCliWithOrWithoutJps(
            projectDir = testProject("jvm-custom-jdk-highest"),
            "build",
            compileJavaIncrementally = compileJavaIncrementally,
        )
    }

    @Test
    fun `multiplatform lib with highest known JDK`() = runSlowTest {
        runCli(projectDir = testProject("multiplatform-highest-jdk"), "build", configureAndroidHome = true)
    }

    @Test
    fun `multiplatform lib with lowest supported JDK`() = runSlowTest {
        val projectDir = testProject("multiplatform-lowest-jdk-and-kotlin")
        val moduleFile = projectDir.resolve("module.yaml")
        moduleFile.writeText(
            moduleFile.readText()
                .replace("{{MIN_KOTLIN_VERSION}}", MinVersions.kotlin.notation)
                .replace("{{MIN_JDK_VERSION}}", MinVersions.jdk.toString())
        )
        val result = runCli(
            projectDir = projectDir,
            "build",
            configureAndroidHome = true,
            assertEmptyStdErr = false,
        )
        // We're using a low Kotlin version while the native compiler uses the default JDK as a JRE to run.
        // This combination generates these expected warnings about Unsafe usages (which were fixed in later compiler
        // versions). We can ignore them for now until our minimum version reaches 2.4.10.
        val expectedWarnings = [
            "WARNING: A terminally deprecated method in sun.misc.Unsafe has been called",
            "WARNING: sun.misc.Unsafe::objectFieldOffset has been called by org.jetbrains.kotlin.com.intellij.util.containers.Unsafe",
            "WARNING: Please consider reporting this to the maintainers of class org.jetbrains.kotlin.com.intellij.util.containers.Unsafe",
            "WARNING: sun.misc.Unsafe::objectFieldOffset will be removed in a future release",
        ]
        val filteredStderr = result.stderr.lines().filter { line -> expectedWarnings.none { it in line } }
        assertEqualsWithDiff([], filteredStderr, "stderr should only contain expected warnings")
    }

    // AMPER-5259
    @Test
    fun `AARs in test dependencies are properly processed`() = runSlowTest {
        runCli(projectDir = testProject("android-test-dependency"), "build", configureAndroidHome = true)
    }

    private suspend fun runCliWithOrWithoutJps(
        projectDir: Path,
        vararg args: String,
        compileJavaIncrementally: Boolean,
    ): AmperCliResult {
        val result = runCli(
            projectDir = projectDir,
            *args,
            amperJvmArgs = listOf("-Dorg.jetbrains.amper.jic=${compileJavaIncrementally}"),
        )
        result.assertJavaIncrementalCompilationState(compileJavaIncrementally)
        return result
    }
}
