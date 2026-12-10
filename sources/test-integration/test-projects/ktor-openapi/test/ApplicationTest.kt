/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.test.ktor.openapi

import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.server.testing.*
import kotlin.test.Test
import kotlin.test.assertContains

class ApplicationTest {

    @Test
    fun generatedOpenApiSpecContainsKDocInfo() = testApplication {
        application { module() }

        val spec = client.get("/docs.json").bodyAsText()
        println("Generated OpenAPI spec: $spec")

        assertContains(spec, "/hello")
        assertContains(spec, "Says hello to the caller.")
    }
}
