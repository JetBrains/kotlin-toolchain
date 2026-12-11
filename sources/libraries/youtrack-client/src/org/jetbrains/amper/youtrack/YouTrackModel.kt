/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.youtrack

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * The `Json` used by [YouTrackClient] to serialize requests and deserialize responses.
 */
internal val youTrackJson = Json {
    ignoreUnknownKeys = true
    // YouTrack uses '$type' as the discriminator of its polymorphic values (e.g. the kinds of custom fields)
    classDiscriminator = "\$type"
}

@Serializable
internal class IssueDto(
    val idReadable: String,
    val project: EntityWithId,
    val customFields: List<CustomFieldDto>,
) {
    companion object {
        /** The `fields` query parameter value to get the data required by [IssueDto]. */
        const val FIELDS = "idReadable,project(id),customFields(${CustomFieldDto.FIELDS})"
    }
}

@Serializable
internal class CustomFieldDto(
    val name: String,
    // the shape of the value depends on the type of the custom field
    val value: JsonElement = JsonNull,
) {
    companion object {
        /** The `fields` query parameter value to get the data required by this type. */
        const val FIELDS = "name,value(name)"
    }
}

@Serializable
class ProjectCustomField(
    val field: NamedEntity,
    val bundle: EntityWithId? = null,
)

@Serializable
class NamedEntity(val name: String)

@Serializable
class EntityWithId(val id: String)

/**
 * Converts the issue representation returned by the YouTrack API into a [YouTrackIssue].
 */
internal fun IssueDto.toYouTrackIssue(): YouTrackIssue = YouTrackIssue(
    id = IssueId(idReadable),
    projectId = YouTrackProjectId(project.id),
    customFields = customFields.associate { it.name to it.value.valueNames() },
)

/**
 * The names of the entities in the value of a custom field, which can be a single value or a list of values.
 */
private fun JsonElement.valueNames(): List<String> = when (this) {
    is JsonArray -> mapNotNull { it.nameOrNull() }
    is JsonObject -> listOfNotNull(nameOrNull())
    else -> []
}

private fun JsonElement.nameOrNull(): String? = (this as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull

/** The body of an issue update request. */
@Serializable
class IssueUpdateRequest(val customFields: List<IssueCustomField>)

/**
 * An update of an issue custom field, mapped to its YouTrack representation by the class discriminator.
 */
@Serializable
sealed interface IssueCustomField {
    /** The name of the custom field to update. */
    val name: String
}

@Serializable
@SerialName("MultiVersionIssueCustomField")
class MultiVersionIssueCustomField(
    override val name: String,
    /** The versions to set, replacing the previous value of the field. */
    val value: List<NamedEntity>,
) : IssueCustomField

@Serializable
@SerialName("StateIssueCustomField")
class StateIssueCustomField(
    override val name: String,
    /** The state to set. */
    val value: NamedEntity,
) : IssueCustomField

@Serializable
class IssueComment(val text: String, val visibility: Visibility? = null)

@Serializable
sealed interface Visibility {

    companion object {
        /**
         * Only visible to the `jetbrains-team` group.
         */
        val JetBrainsOnly = LimitedVisibility(permittedGroups = [NestedGroup(id = "10-3", name = "jetbrains-team")])
    }
}

@Serializable
@SerialName("LimitedVisibility")
class LimitedVisibility(
    /**
     * Members of these groups are allowed to access the entity.
     */
    val permittedGroups: List<UserGroup> = [],
    /**
     * These users are allowed to access the entity.
     */
    val permittedUsers: List<NamedEntity> = [],
) : Visibility

@Serializable
@SerialName("UnlimitedVisibility")
data object UnlimitedVisibility : Visibility

@Serializable
sealed interface UserGroup {

    companion object {
        val JETBRAINS = NestedGroup(name = "jetbrains-team")
    }
}

@Serializable
@SerialName("NestedGroup")
class NestedGroup(
    val id: String? = null,
    val name: String? = null,
) : UserGroup
