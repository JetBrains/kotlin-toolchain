/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.cli.test.compilerplugins

import org.jetbrains.amper.cli.test.CliTestBase
import org.jetbrains.amper.cli.test.utils.assertStdoutContains
import org.jetbrains.amper.cli.test.utils.runSlowTest
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.test.assertTrue

@Tag("cli-test-group-compilerplugins")
class KtorOpenApiTest : CliTestBase() {

    @Test
    fun `ktor openApi generates spec from KDoc on routes`() = runSlowTest {
        // The test in this project asserts that the KDoc of the route ends up in the generated OpenAPI spec, which
        // requires the Ktor compiler plugin to be applied, and the routing-openapi runtime library to be present.
        val projectDir = testProject(name = "ktor-openapi")
        
        val logsDir = projectDir / "openapi-logs"
        logsDir.createDirectories() // workaround KTOR-10256, the directory is not auto-created and it just fails

        val result = runCli(projectDir, "test")

        result.assertStdoutContains("Says hello to the caller.")

        val debugLogFile = logsDir / "ktor-compiler-debug.log"
        assertTrue(debugLogFile.exists(), "The Ktor compiler plugin debug log should exist at $debugLogFile")
    }
}
