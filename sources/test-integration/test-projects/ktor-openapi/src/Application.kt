/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.test.ktor.openapi

import io.ktor.openapi.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.routing.openapi.*
import io.ktor.utils.io.ExperimentalKtorApi

fun main() {
    embeddedServer(CIO, port = 8080, module = Application::module).start(wait = true)
}

fun Application.module() {
    install(ContentNegotiation) {
        json()
    }
    routing {
        /**
         * Says hello to the caller.
         */
        get("/hello") {
            call.respondText("Hello")
        }

        @OptIn(ExperimentalKtorApi::class)
        get("/docs.json") {
            call.respond(OpenApiDoc(info = OpenApiInfo("My API", "1.0")) + routingRoot.descendants())
        }.hide()
    }
}
