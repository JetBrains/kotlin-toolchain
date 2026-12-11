/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.youtrack

import io.ktor.client.HttpClient

/**
 * A way to identify a YouTrack issue.
 */
@JvmInline
value class IssueId(
    /** The user-readable issue ID, like KTC-1234. */
    val id: String,
) {
    override fun toString(): String = id
}

data class YouTrackIssue(
    /**
     * The user-readable issue ID, like KTC-1234.
     */
    val id: IssueId,
    /**
     * The internal database ID of the project of this issue (not the short name).
     */
    val projectId: YouTrackProjectId,
    /**
     * The names of the values of each custom field of this issue, keyed by the custom field name.
     */
    val customFields: Map<String, List<String>>,
)

/**
 * A way to identify a YouTrack project.
 */
@JvmInline
value class YouTrackProjectId(
    /**
     * The internal database ID (e.g. 22-451) or project short name (e.g. KTOR).
     */
    val idOrShortName: String,
)

/**
 * The internal database ID of a bundle of values of a custom field.
 */
@JvmInline
value class CustomFieldBundleId(
    /** The internal database ID. */
    val value: String,
)

class YouTrackApiException(message: String) : Exception(message)

/**
 * A minimal client for the [YouTrack REST API](https://www.jetbrains.com/help/youtrack/devportal/youtrack-rest-api.html).
 */
interface YouTrackClient : AutoCloseable {
    /**
     * Gets the issue with the given [issueId], or null if it doesn't exist (or is not visible with the current token).
     */
    suspend fun getIssue(issueId: IssueId): YouTrackIssue?

    /**
     * Gets the custom fields of the given project.
     */
    suspend fun getProjectCustomFields(projectId: YouTrackProjectId): List<ProjectCustomField>

    /**
     * Gets the names of the values of the given version bundle.
     */
    suspend fun getVersionBundleValues(bundleId: CustomFieldBundleId): List<String>

    /**
     * Adds the given [value] to the given version bundle.
     */
    suspend fun addVersionBundleValue(bundleId: CustomFieldBundleId, value: String)

    /**
     * Updates the custom fields of the given issue as described by the given [updateRequest].
     */
    suspend fun updateIssue(issueId: IssueId, updateRequest: IssueUpdateRequest)

    /**
     * Adds the given [comment] to the given issue.
     */
    suspend fun addComment(issueId: IssueId, comment: IssueComment)

    companion object {
        operator fun invoke(
            serverUrl: String,
            token: String,
            client: HttpClient = HttpClient(),
        ): YouTrackClient = KtorYouTrackClient(serverUrl, token, client)
    }
}

/**
 * Makes sure the given [versionValue] exists in the bundle of the field named [versionFieldName].
 *
 * @return true if the version was created, false if it already existed.
 */
suspend fun YouTrackClient.ensureVersionExists(
    projectId: YouTrackProjectId,
    versionFieldName: String,
    versionValue: String,
): Boolean {
    val field = getProjectCustomFields(projectId).find { it.field.name == versionFieldName }
        ?: throw YouTrackApiException("Custom field '$versionFieldName' was not found in project ${projectId.idOrShortName}")
    val bundleId = field.bundle?.id?.let(::CustomFieldBundleId)
        ?: throw YouTrackApiException("Custom field '$versionFieldName' in project ${projectId.idOrShortName} has no bundle")
    if (getVersionBundleValues(bundleId).none { it == versionValue }) {
        addVersionBundleValue(bundleId, versionValue)
        return true
    }
    return false
}
