/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.cli.test.web

import io.opentelemetry.api.common.AttributeKey
import org.jetbrains.amper.cli.test.CliTestBase
import org.jetbrains.amper.cli.test.utils.assertFileExists
import org.jetbrains.amper.cli.test.utils.assertStderrContains
import org.jetbrains.amper.cli.test.utils.getTaskOutputPath
import org.jetbrains.amper.cli.test.utils.readTelemetrySpans
import org.jetbrains.amper.cli.test.utils.runSlowTest
import org.jetbrains.amper.test.AmperCliResult
import org.jetbrains.amper.test.spans.spansNamed
import org.junit.jupiter.api.Tag
import java.io.File
import java.nio.file.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.fileSize
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.walk
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

@Tag("cli-test-group-web")
class WasmJsProjectsTest : CliTestBase() {

    @Test
    fun `wasm js app compose should build with index html`() = runSlowTest {

        val projectDir = testProject("wasm-js-app-with-compose")

        (projectDir / "resources" / "index.html")
            .createParentDirectories()
            .writeText(
                """
            |<!DOCTYPE html>
            |<html lang="en">
            |<head>
            |    <meta charset="UTF-8">
            |    <style>
            |       html, body {
            |           width: 100%;
            |           height: 100%;
            |           margin: 0;
            |           padding: 0;
            |           overflow: hidden;
            |       }
            |    </style>
            |    <title>wasm-js-app-with-compose</title>
            |    <script src="import-map-loader.js"></script>
            |    <script src="wasm-js-app-with-compose.mjs" type="module"></script>
            |</head>
            |<body>
            |
            |</body>
            |</html>
            """.trimMargin()
            )

        val result = runCli(
            projectDir = projectDir,
            "build",
        )

        result.checkComposeApplication()
    }

    @Test
    fun `wasm js app compose should build with templated index html`() = runSlowTest {
        val projectDir = testProject("wasm-js-app-with-compose")

        (projectDir / "resources" / "index.html")
            .createParentDirectories()
            .writeText(
                """
            |<!DOCTYPE html>
            |<html lang="en">
            |<head>
            |    <meta charset="UTF-8">
            |    <style>
            |       html, body {
            |           width: 100%;
            |           height: 100%;
            |           margin: 0;
            |           padding: 0;
            |           overflow: hidden;
            |       }
            |    </style>
            |    <title>{{kotlin.moduleName}}</title>
            |    {{kotlin.scripts}}
            |</head>
            |<body>
            |
            |</body>
            |</html>
            """.trimMargin()
            )

        val result = runCli(
            projectDir = projectDir,
            "build",
        )

        result.checkComposeApplication()
    }

    @Test
    fun `wasm js app compose should build with templated index html only mjs script`() = runSlowTest {
        val projectDir = testProject("wasm-js-app-with-compose")

        (projectDir / "resources" / "index.html")
            .createParentDirectories()
            .writeText(
                """
            |<!DOCTYPE html>
            |<html lang="en">
            |<head>
            |    <meta charset="UTF-8">
            |    <style>
            |       html, body {
            |           width: 100%;
            |           height: 100%;
            |           margin: 0;
            |           padding: 0;
            |           overflow: hidden;
            |       }
            |    </style>
            |    <title>{{kotlin.moduleName}}</title>
            |    <script src="import-map-loader.js"></script>
            |    <script src="{{kotlin.moduleFile}}" type="module"></script>
            |</head>
            |<body>
            |
            |</body>
            |</html>
            """.trimMargin()
            )

        val result = runCli(
            projectDir = projectDir,
            "build",
        )

        result.checkComposeApplication()
    }

    @Test
    fun `wasm js app compose should build without index html`() = runSlowTest {
        val result = runCli(
            projectDir = testProject("wasm-js-app-with-compose"),
            "build",
        )

        result.checkComposeApplication()
    }

    @Test
    fun `wasm js link libraries contain only klibs`() = runSlowTest {
        val result = runCli(
            projectDir = testProject("wasm-js-app-with-compose"),
            "build",
        )

        val linkSpan = result.readTelemetrySpans()
            .spansNamed("kotlin-wasm_js-link")
            .assertSingle()
        val compilerArgs = linkSpan.attributes[AttributeKey.stringArrayKey("compiler-args")]
            ?: fail("The 'compiler-args' attribute is missing in the ${linkSpan.name} span")
        val libraries = compilerArgs
            .zipWithNext()
            .lastOrNull { it.first == "-libraries" }
            ?.second
            ?.split(File.pathSeparator)
            ?: fail("The '-libraries' argument is missing from the link compiler args: $compilerArgs")

        assertTrue(libraries.isNotEmpty(), "Expected the link to receive libraries, but got none")
        val nonKlibs = libraries.filterNot { it.endsWith(".klib") }
        assertTrue(
            nonKlibs.isEmpty(),
            "The '-libraries' argument of a web link must only contain klibs, " +
                    "but it also has jars (e.g. of compiler plugins): $nonKlibs",
        )
    }

    @Test
    fun `wasm js app compose resources are packaged into the app output`() = runSlowTest {
        val result = runCli(
            projectDir = testProject("wasm-js-app-with-compose-resources"),
            "build",
        )

        val appOutput = result.getTaskOutputPath(":app:buildWasmJsAppWasmJsDebug")

        // Resources of the app module itself
        val ownResources = appOutput / "composeResources" / "com.example.app.gen"
        assertFileExists(ownResources / "files" / "app-text.txt")

        // Resources coming from the `shared` module dependency
        val sharedResources = appOutput / "composeResources" / "com.example.shared.gen"
        assertFileExists(sharedResources / "files" / "shared-text.txt")
        assertFileExists(sharedResources / "drawable" / "shared_icon.xml")
        assertFileExists(sharedResources / "values" / "strings.common.cvr")

        // KMP resources coming from external library dependencies (published as a separate variant)
        val externalResources = appOutput / "composeResources" /
                "com.mohamedrejeb.calf.calf_cupertino_icons.generated.resources"
        val externalFont = externalResources / "font" / "sf_symbols.ttf"
        assertFileExists(externalFont)
        // a library might publish an empty resources archive, its layout is still unpacked
        assertFileExists(appOutput / "composeResources" / "components.resources.library.generated.resources")

        // The app module ships a file at the very same path as the external library does (see its `resources` dir).
        // Resources of this module override the ones coming from its dependencies.
        // The actual content is deliberately kept out of the failure message: the file of the library is a real font.
        // It is trimmed because Git normalizes the line endings of the text file it is read from (see .gitattributes).
        val shadowingContent = "not a font, this file shadows the one published by the external library"
        assertTrue(
            message = "The resource of the app module must override the one published by the external library, " +
                    "but $externalFont is ${externalFont.fileSize()} bytes long",
        ) { externalFont.readText().trim() == shadowingContent }
    }

    @Test
    fun `wasm js app compose with skiko 0 151 0 and compose 1 12 0`() = runSlowTest {
        val projectDir = testProject("wasm-js-app-with-compose")

        (projectDir / "module.yaml").writeText(
            """
            product: wasm-js/app

            repositories:
              - https://cache-redirector.jetbrains.com/packages.jetbrains.team/maven/p/cmp/dev/

            dependencies:
              - ${'$'}compose.foundation
              - ${'$'}compose.material3
              - org.jetbrains.skiko:skiko-wasm-js:0.151.0

            settings:
              compose:
                enabled: true
                version: 1.12.0
            """.trimIndent()
        )

        val result = runCli(
            projectDir = projectDir,
            "build",
        )

        result.checkComposeApplication()
    }

    @Test
    fun `wasm js app compose with skiko 0 150 1 and compose 1 12 0`() = runSlowTest {
        val projectDir = testProject("wasm-js-app-with-compose")

        (projectDir / "module.yaml").writeText(
            """
            product: wasm-js/app

            dependencies:
              - ${'$'}compose.foundation
              - ${'$'}compose.material3
              - org.jetbrains.skiko:skiko-wasm-js:0.150.1

            settings:
              compose:
                enabled: true
                version: 1.12.0
            """.trimIndent()
        )

        val result = runCli(
            projectDir = projectDir,
            "build",
        )

        result.checkComposeApplication()
    }

    @Test
    fun `wasm js app gets the runtime files of skiko extension modules`() = runSlowTest {
        val projectDir = testProject("wasm-js-app")

        // skiko-platform brings skiko-ganesh transitively, and its own runtime archive has no runtime files
        (projectDir / "module.yaml").writeText(
            """
            product: wasm-js/app

            dependencies:
              - org.jetbrains.skiko:skiko-skottie-wasm-js:0.158.0
              - org.jetbrains.skiko:skiko-platform-wasm-js:0.158.0
            """.trimIndent()
        )

        val result = runCli(projectDir = projectDir, "build")

        assertSkikoRuntimeFiles(
            appOutput = result.getTaskOutputPath(":wasm-js-app:buildWasmJsAppWasmJsDebug"),
            expectedFiles = [
                "skiko.mjs",
                "skiko.wasm",
                "skiko-ganesh.mjs",
                "skiko-ganesh.wasm",
                "skiko-skottie.mjs",
                "skiko-skottie.wasm",
            ],
        )
    }

    @Test
    fun `wasm js app tests should fail on a page error`() = runSlowTest {
        val result = runCli(
            projectDir = testProject("wasm-js-app-with-page-error"),
            "test",
            expectedExitCode = 1,
            assertEmptyStdErr = false,
        )

        result.assertStderrContains("An error occurred on the page while running Kotlin/Wasm")
        result.assertStderrContains("Intentional page error from the test module")
    }

    @Test
    fun `wasm js app tests don't touch a package json in a parent directory`() = runSlowTest {
        checkPlaywrightIsInstalledInTaskDirectory(
            parentFiles = mapOf("package.json" to """{ "name": "parent", "private": true }"""),
        )
    }

    @Test
    fun `wasm js app tests don't touch a pnpm workspace in a parent directory`() = runSlowTest {
        checkPlaywrightIsInstalledInTaskDirectory(
            parentFiles = mapOf(
                "package.json" to """{ "name": "parent", "private": true }""",
                "pnpm-workspace.yaml" to "packages:\n  - \".\"\n",
            ),
        )
    }

    /**
     * Runs the tests of a Wasm app with the given [parentFiles] located in a common parent directory of the project and
     * of the build directory, and checks that Playwright is installed without affecting that parent directory.
     */
    private suspend fun checkPlaywrightIsInstalledInTaskDirectory(parentFiles: Map<String, String>) {
        parentFiles.forEach { [name, content] -> (tempRoot / name).writeText(content) }

        val result = runCli(
            projectDir = testProject("wasm-js-app"),
            "test",
            // the project has a test that fails on purpose
            expectedExitCode = 1,
            assertEmptyStdErr = false,
        )
        // ensures that the browser was installed, and that the tests were actually run in it
        result.assertStderrContains("Kotlin/Wasm WASM_JS tests failed for module 'wasm-js-app'")

        val playwrightProject = result.getTaskOutputPath(":wasm-js-app:testWasmJsDebug") / "playwright-project"
        assertFileExists(playwrightProject / "node_modules" / "playwright" / "cli.js")

        parentFiles.forEach { [name, content] ->
            assertEquals(content, (tempRoot / name).readText(), "$name of the parent directory must not be modified")
        }
        val pnpmFiles = ["package.json", "pnpm-workspace.yaml", "pnpm-lock.yaml", "node_modules"]
        assertEquals(
            expected = parentFiles.keys,
            actual = pnpmFiles.filter { (tempRoot / it).exists() }.toSet(),
            message = "pnpm must not create files in the parent directory",
        )
    }

    @Test
    fun `wasm js app without sources`() = runSlowTest {
        val projectDir = newEmptyProjectDir(setupWrappers = true)
        (projectDir / "module.yaml").writeText(
            """
            product: wasm-js/app
            """.trimIndent()
        )

        val buildResult = runCli(
            projectDir = projectDir,
            "build",
            expectedExitCode = 1,
            assertEmptyStdErr = false,
        )

        assertContains(
            buildResult.stderr,
            "Unable to link WASM application: there are no sources in fragments [common, wasmJs, web] of module 'new'.",
        )

        buildResult.readTelemetrySpans().spansNamed("kotlin-wasm_js-compilation").assertNone()
        buildResult.readTelemetrySpans().spansNamed("kotlin-wasm_js-link").assertNone()

        val buildWasmFiles = buildResult.buildDir
            .walk()
            .filter { it.extension in setOf("wasm", "klib") }
            .toList()

        assertTrue(
            buildWasmFiles.isEmpty(),
            "Expected no compiled or linked wasm/klib artifacts, but found: $buildWasmFiles"
        )

        val testResult = runCli(
            projectDir = projectDir,
            "test",
            // CLI fails if no tests are discovered
            expectedExitCode = 1,
            assertEmptyStdErr = false,
        )
        testResult.assertStderrContains("No tests were discovered in the project.")

        testResult.readTelemetrySpans().spansNamed("kotlin-wasm_js-compilation").assertNone()
        testResult.readTelemetrySpans().spansNamed("kotlin-wasm_js-link").assertNone()

        val testReports = testResult.buildDir / "reports"
        assertFalse(testReports.exists(), "Expected no test reports when tests are skipped, but found: $testReports")
    }

    /**
     * Asserts that [appOutput] contains exactly the [expectedFiles] of the Skiko runtime, without the files of the Skiko
     * archives that Wasm apps don't use (the D8 loader and the symbols re-exported for Kotlin/JS).
     */
    private fun assertSkikoRuntimeFiles(appOutput: Path, expectedFiles: Set<String>) {
        val actualFiles = appOutput.listDirectoryEntries()
            .map { it.name }
            .filter { "skiko" in it || "reexport" in it || it == "META-INF" }
            .toSortedSet()
        assertEquals(expectedFiles.toSortedSet(), actualFiles, "Unexpected set of Skiko runtime files in $appOutput")
    }

    private fun AmperCliResult.checkComposeApplication() {

        val buildWasmJs = getTaskOutputPath(":wasm-js-app-with-compose:buildWasmJsAppWasmJsDebug")

        val baseName = "wasm-js-app-with-compose"

        val wasmFile = buildWasmJs / "$baseName.wasm"
        val mainMjsFile = buildWasmJs / "$baseName.mjs"
        val importObjectMjsFile = buildWasmJs / "$baseName.import-object.mjs"
        val jsBuiltinsMjs = buildWasmJs / "$baseName.js-builtins.mjs"
        val indexHtml = buildWasmJs / "index.html"

        assertFileExists(wasmFile)
        assertFileExists(mainMjsFile)
        assertFileExists(importObjectMjsFile)
        assertFileExists(jsBuiltinsMjs)
        assertFileExists(indexHtml)

        assertContains(
            indexHtml.readText(),
            "    <title>wasm-js-app-with-compose</title>"
        )
        assertContains(
            indexHtml.readText(),
            "    <script src=\"import-map-loader.js\"></script>"
        )
        assertContains(
            indexHtml.readText(),
            "    <script src=\"wasm-js-app-with-compose.mjs\" type=\"module\"></script>"
        )

        assertSkikoRuntimeFiles(appOutput = buildWasmJs, expectedFiles = ["skiko.mjs", "skiko.wasm"])

        val vendors = buildWasmJs / "vendors"

        assertFileExists(vendors)
        assertFileExists(vendors / "@js-joda/core")

        assertFileExists(buildWasmJs / "vendors" / "@js-joda" / "core")
        assertEquals(
            (buildWasmJs / "import-map-loader.js").readText(),
            """
                const script = document.createElement('script');
                script.type = 'importmap';
                script.textContent = JSON.stringify({
                    "imports": {
                        "@js-joda/core": "./vendors/@js-joda/core/dist/js-joda.esm.js"
                    }
                });
                document.currentScript.after(script);
            """.trimIndent()
        )
    }
}