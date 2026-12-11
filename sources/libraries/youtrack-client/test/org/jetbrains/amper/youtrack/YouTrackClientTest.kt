/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.youtrack

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.plugins.ServerResponseException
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
import kotlin.test.assertTrue

class YouTrackClientTest {

    @Test
    fun `getIssue requests the issue with the token and returns the parsed issue`() = runBlocking {
        lateinit var request: HttpRequestData
        val client = testClient {
            request = it
            respond(
                content = """
                    {
                      "idReadable": "PROJ-42",
                      "project": {"id": "22-123"},
                      "customFields": [
                        {"name": "State", "value": {"name": "Fixed in branch"}},
                        {"name": "Fix dev versions", "value": [{"name": "0.16.0-dev-1"}]}
                      ]
                    }
                """,
                status = HttpStatusCode.OK,
                headers = jsonHeaders,
            )
        }

        client.use {
            val issue = it.getIssue(IssueId("PROJ-42"))

            assertEquals(HttpMethod.Get, request.method)
            assertEquals("$BASE_URL/api/issues/PROJ-42", request.url.toString().substringBefore('?'))
            assertEquals([IssueDto.FIELDS], request.url.parameters.getAll("fields"))
            assertEquals("Bearer $TOKEN", request.headers[HttpHeaders.Authorization])
            assertEquals("application/json", request.headers[HttpHeaders.Accept])
            assertEquals(
                YouTrackIssue(
                    id = IssueId("PROJ-42"),
                    projectId = YouTrackProjectId("22-123"),
                    customFields = mapOf(
                        "State" to ["Fixed in branch"],
                        "Fix dev versions" to ["0.16.0-dev-1"],
                    ),
                ),
                issue,
            )
        }
    }

    @Test
    fun `getIssue returns null when the issue is not found`() = runBlocking {
        val client = testClient {
            respondError(HttpStatusCode.NotFound, content = "not found")
        }

        client.use {
            assertEquals(null, it.getIssue(IssueId("PROJ-42")))
        }
    }

    @Test
    fun `getIssue throws an exception with the response details on server errors`() = runBlocking {
        val client = testClient {
            respondError(HttpStatusCode.InternalServerError, content = "something went wrong")
        }

        client.use {
            val exception = assertFailsWith<YouTrackApiException> { it.getIssue(IssueId("PROJ-42")) }

            val message = checkNotNull(exception.message)
            assertTrue("500" in message, "the error message should contain the status code: '$message'")
            assertTrue(
                "something went wrong" in message,
                "the error message should contain the response body: '$message'"
            )
        }
    }

    @Test
    fun `updateIssue posts the issue update body`() = runBlocking {
        lateinit var request: HttpRequestData
        val client = testClient {
            request = it
            respond(content = """{"idReadable": "PROJ-42"}""", status = HttpStatusCode.OK)
        }

        client.use {
            it.updateIssue(
                IssueId("PROJ-42"),
                IssueUpdateRequest(
                    customFields = [
                        MultiVersionIssueCustomField(name = "Fix dev versions", value = [NamedEntity("0.16.0-dev-2")]),
                        StateIssueCustomField(name = "State", value = NamedEntity("Fixed")),
                    ]
                )
            )

            assertEquals(HttpMethod.Post, request.method)
            assertEquals("$BASE_URL/api/issues/PROJ-42", request.url.toString().substringBefore('?'))
            assertEquals(["idReadable"], request.url.parameters.getAll("fields"))
            assertEquals(
                """{"customFields":[{"${'$'}type":"MultiVersionIssueCustomField","name":"Fix dev versions","value":[{"name":"0.16.0-dev-2"}]},{"${'$'}type":"StateIssueCustomField","name":"State","value":{"name":"Fixed"}}]}""",
                request.bodyAsText(),
            )
        }
    }

    @Test
    fun `addComment posts the comment body`() = runBlocking {
        lateinit var request: HttpRequestData
        val client = testClient {
            request = it
            respond(content = """{"id": "42-0"}""", status = HttpStatusCode.OK)
        }

        client.use {
            it.addComment(IssueId("PROJ-42"), IssueComment("some comment"))

            assertEquals(HttpMethod.Post, request.method)
            assertEquals("$BASE_URL/api/issues/PROJ-42/comments", request.url.toString().substringBefore('?'))
            assertEquals(["id"], request.url.parameters.getAll("fields"))
            assertEquals("""{"text":"some comment"}""", request.bodyAsText())
        }
    }

    @Test
    fun `getProjectCustomFields requests the project custom fields and returns them`() = runBlocking {
        lateinit var request: HttpRequestData
        val client = testClient {
            request = it
            respond(
                content = """
                    [
                      {"field": {"name": "Versions"}, "bundle": {"id": "bundle-1"}},
                      {"field": {"name": "State"}}
                    ]
                """,
                status = HttpStatusCode.OK,
                headers = jsonHeaders,
            )
        }

        client.use {
            val fields = it.getProjectCustomFields(projectId = YouTrackProjectId("22-123"))

            assertEquals(["Versions", "State"], fields.map { it.field.name })
            assertEquals(["bundle-1", null], fields.map { it.bundle?.id })
            assertEquals(HttpMethod.Get, request.method)
            assertEquals(
                "$BASE_URL/api/admin/projects/22-123/customFields",
                request.url.toString().substringBefore('?')
            )
            assertEquals(["field(name),bundle(id)"], request.url.parameters.getAll("fields"))
            assertEquals(["-1"], request.url.parameters.getAll("\$top"))
        }
    }

    @Test
    fun `getProjectCustomFields throws an exception with the response details on server errors`() = runBlocking {
        val client = testClient {
            respondError(HttpStatusCode.InternalServerError, content = "something went wrong")
        }

        client.use {
            val exception = assertFailsWith<ServerResponseException> {
                it.getProjectCustomFields(projectId = YouTrackProjectId("22-123"))
            }

            val message = exception.message
            assertTrue("500" in message, "the error message should contain the status code: '$message'")
            assertTrue("something went wrong" in message, "the error message should contain the response body: '$message'")
        }
    }

    @Test
    fun `getVersionBundleValues returns the names of the bundle values`() = runBlocking {
        lateinit var request: HttpRequestData
        val client = testClient {
            request = it
            respond(
                content = """[{"name": "1.0"}, {"name": "2.0"}]""",
                status = HttpStatusCode.OK,
                headers = jsonHeaders
            )
        }

        client.use {
            val values = it.getVersionBundleValues(CustomFieldBundleId("bundle-1"))

            assertEquals(["1.0", "2.0"], values)
            assertEquals(
                "$BASE_URL/api/admin/customFieldSettings/bundles/version/bundle-1/values",
                request.url.toString().substringBefore('?')
            )
            assertEquals(["name"], request.url.parameters.getAll("fields"))
            assertEquals(["-1"], request.url.parameters.getAll("\$top"))
        }
    }

    @Test
    fun `addVersionBundleValue posts the value body`() = runBlocking {
        lateinit var request: HttpRequestData
        val client = testClient {
            request = it
            respond(content = """{"name": "1.0"}""", status = HttpStatusCode.OK)
        }

        client.use {
            it.addVersionBundleValue(CustomFieldBundleId("bundle-1"), "1.0")

            assertEquals(HttpMethod.Post, request.method)
            assertEquals(
                "$BASE_URL/api/admin/customFieldSettings/bundles/version/bundle-1/values",
                request.url.toString().substringBefore('?')
            )
            assertEquals("""{"name":"1.0"}""", request.bodyAsText())
        }
    }

    private fun testClient(requestHandler: MockRequestHandler): YouTrackClient = YouTrackClient(
        serverUrl = BASE_URL,
        token = TOKEN,
        client = HttpClient(MockEngine(requestHandler))
    )

    private fun HttpRequestData.bodyAsText(): String = assertIs<TextContent>(body).text

    private companion object {
        const val TOKEN = "perm:test-token"
        const val BASE_URL = "https://youtrack.example"
        val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
    }
}
