/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.schema.diagnostics

import org.jetbrains.amper.frontend.helpers.FrontendTestCaseBase
import org.jetbrains.amper.frontend.helpers.diagnosticsTest
import org.junit.jupiter.api.Tag
import kotlin.io.path.Path
import kotlin.test.Test

@Tag("gold-file")
class KtorOpenApiSupportDiagnosticTest : FrontendTestCaseBase(Path("testResources/diagnostics")) {

    @Test
    fun `Ktor OpenAPI requires Ktor 3_4_0+`() {
        diagnosticsTest("ktor-openapi-requires-ktor-3.4.0")
    }

    @Test
    fun `Ktor OpenAPI requires Kotlin 2_4_0+`() {
        diagnosticsTest("ktor-openapi-requires-kotlin-2.4.0")
    }

    @Test
    fun `Ktor OpenAPI is supported on non-JVM platforms`() {
        diagnosticsTest("ktor-openapi-non-jvm")
    }
}
