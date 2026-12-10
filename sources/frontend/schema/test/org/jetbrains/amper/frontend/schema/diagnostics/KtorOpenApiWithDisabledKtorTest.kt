/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.schema.diagnostics

import org.jetbrains.amper.frontend.helpers.FrontendTestCaseBase
import org.jetbrains.amper.frontend.helpers.diagnosticsTest
import org.junit.jupiter.api.Tag
import kotlin.io.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals

@Tag("gold-file")
class KtorOpenApiWithDisabledKtorTest : FrontendTestCaseBase(Path("testResources/diagnostics")) {

    @Test
    fun `OpenAPI generation enabled but Ktor is not`() {
        diagnosticsTest("ktor-openapi-without-ktor")
    }

    @Test
    fun `OpenAPI generation enabled but Ktor is explicitly disabled`() {
        diagnosticsTest("ktor-openapi-without-ktor-explicit")
    }

    @Test
    fun `OpenAPI generation enabled in a template is not reported`() {
        diagnosticsTest("ktor-openapi-in-template") { problems ->
            assertEquals(
                expected = [],
                actual = problems.map { it.diagnosticId },
                message = "Unexpected reported problems: ${problems.joinToString { "${it.diagnosticId}: ${it.message}" }}",
            )
        }
    }
}
