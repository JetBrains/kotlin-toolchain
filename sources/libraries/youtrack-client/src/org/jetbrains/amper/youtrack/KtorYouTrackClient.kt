/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.youtrack

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.request.accept
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json

/**
 * A [YouTrackClient] that talks to a YouTrack server over HTTP using [Ktor](https://ktor.io).
 */
internal class KtorYouTrackClient(
    serverUrl: String,
    token: String,
    client: HttpClient,
) : YouTrackClient {
    private val client: HttpClient = client.config {
        expectSuccess = true
        install(ContentNegotiation) {
            json(youTrackJson)
        }
        defaultRequest {
            header(HttpHeaders.Authorization, "Bearer $token")
            accept(ContentType.Application.Json)
            contentType(ContentType.Application.Json)
            url(if (serverUrl.endsWith('/')) serverUrl else "$serverUrl/")
        }
    }

    override suspend fun getIssue(issueId: IssueId): YouTrackIssue? {
        val response = client.get("api/issues/${issueId.id}") {
            expectSuccess = false
            parameter("fields", IssueDto.FIELDS)
        }
        if (response.status == HttpStatusCode.NotFound) {
            return null
        }
        if (!response.status.isSuccess()) {
            val request = response.call.request
            throw YouTrackApiException("YouTrack request ${request.method.value} ${request.url} failed with status " +
                    "${response.status.value}:\n${response.bodyAsText()}")
        }
        return response.body<IssueDto>().toYouTrackIssue()
    }

    override suspend fun getProjectCustomFields(projectId: YouTrackProjectId): List<ProjectCustomField> =
        client.get("api/admin/projects/${projectId.idOrShortName}/customFields") {
            parameter("fields", "field(name),bundle(id)")
            parameter("\$top", "-1")
        }.body<List<ProjectCustomField>>()

    override suspend fun getVersionBundleValues(bundleId: CustomFieldBundleId): List<String> =
        client.get("api/admin/customFieldSettings/bundles/version/${bundleId.value}/values") {
            parameter("fields", "name")
            parameter("\$top", "-1")
        }.body<List<NamedEntity>>().map { it.name }

    override suspend fun addVersionBundleValue(bundleId: CustomFieldBundleId, value: String) {
        client.post("api/admin/customFieldSettings/bundles/version/${bundleId.value}/values") {
            setBody(NamedEntity(value))
        }
    }

    override suspend fun updateIssue(issueId: IssueId, updateRequest: IssueUpdateRequest) {
        client.post("api/issues/${issueId.id}") {
            parameter("fields", "idReadable")
            setBody(updateRequest)
        }
    }

    override suspend fun addComment(issueId: IssueId, comment: IssueComment) {
        client.post("api/issues/${issueId.id}/comments") {
            parameter("fields", "id")
            setBody(comment)
        }
    }

    override fun close() {
        client.close()
    }
}
