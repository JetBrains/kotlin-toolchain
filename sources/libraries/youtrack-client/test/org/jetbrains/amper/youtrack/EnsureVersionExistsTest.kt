/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.youtrack

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class EnsureVersionExistsTest {

    @Test
    fun `creates the version when it is missing from the bundle`() = runBlocking {
        val requests = mutableListOf<HttpRequestData>()
        val api = testYouTrackClient {
            config.addHandler {
                requests.add(it)
                respond(
                    content = """[{"field": {"name": "My version"}, "bundle": {"id": "bundle-1"}}]""",
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders,
                )
            }
            config.addHandler {
                requests.add(it)
                respond(content = """[{"name": "1.0"}]""", status = HttpStatusCode.OK, headers = jsonHeaders)
            }
            config.addHandler {
                requests.add(it)
                respond(content = """{"name": "2.0"}""", status = HttpStatusCode.OK)
            }
        }

        api.use {
            val created = it.ensureVersionExists(
                projectId = YouTrackProjectId("22-123"),
                versionFieldName = "My version",
                versionValue = "2.0"
            )

            assertEquals(true, created)
        }

        assertEquals(3, requests.size)
        val createRequest = requests.last()
        assertEquals(HttpMethod.Post, createRequest.method)
        assertEquals(
            "$BASE_URL/api/admin/customFieldSettings/bundles/version/bundle-1/values",
            createRequest.url.toString().substringBefore('?'),
        )
        assertEquals("""{"name":"2.0"}""", createRequest.bodyAsText())
    }

    @Test
    fun `does nothing when the version already exists`() = runBlocking {
        val requests = mutableListOf<HttpRequestData>()
        val api = testYouTrackClient {
            config.addHandler {
                requests.add(it)
                respond(
                    content = """[{"field": {"name": "My version"}, "bundle": {"id": "bundle-1"}}]""",
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders,
                )
            }
            config.addHandler {
                requests.add(it)
                respond(
                    content = """[{"name": "1.0"}, {"name": "2.0"}]""",
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders,
                )
            }
        }

        api.use {
            val created = it.ensureVersionExists(
                projectId = YouTrackProjectId("22-123"),
                versionFieldName = "My version",
                versionValue = "2.0"
            )

            assertEquals(false, created)
        }

        assertEquals(2, requests.size, "no request should be made to create the version")
    }

    @Test
    fun `fails when the project has no such version field`() = runBlocking {
        val api = testYouTrackClient {
            config.addHandler {
                respond(
                    content = """[{"field": {"name": "State"}, "bundle": {"id": "bundle-1"}}]""",
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders,
                )
            }
        }

        api.use {
            val exception = assertFailsWith<YouTrackApiException> {
                it.ensureVersionExists(
                    projectId = YouTrackProjectId("22-123"),
                    versionFieldName = "My version",
                    versionValue = "2.0"
                )
            }

            assertEquals("Custom field 'My version' was not found in project 22-123", exception.message)
        }
    }

    private fun testYouTrackClient(configureEngine: MockEngine.() -> Unit): YouTrackClient =
        YouTrackClient(
            serverUrl = BASE_URL,
            token = TOKEN,
            client = HttpClient(MockEngine.Queue().apply(configureEngine))
        )

    private fun HttpRequestData.bodyAsText(): String = assertIs<TextContent>(body).text

    private companion object {
        const val TOKEN = "perm:test-token"
        const val BASE_URL = "https://youtrack.example"
        val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
    }
}
