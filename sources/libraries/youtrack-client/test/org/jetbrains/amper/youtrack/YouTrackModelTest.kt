/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */
package org.jetbrains.amper.youtrack

import kotlin.test.Test
import kotlin.test.assertEquals

class YouTrackModelTest {
    @Test
    fun `parses issue with state and fix dev versions`() {
        val json = """
            {
              "idReadable": "PROJ-42",
              "project": {"id": "22-123", "${'$'}type": "Project"},
              "customFields": [
                {"name": "Priority", "value": {"name": "Major", "${'$'}type": "EnumBundleElement"}, "${'$'}type": "SingleEnumIssueCustomField"},
                {"name": "State", "value": {"name": "Fixed in branch", "${'$'}type": "StateBundleElement"}, "${'$'}type": "StateIssueCustomField"},
                {"name": "Fix dev versions", "value": [{"name": "0.16.0-dev-1", "${'$'}type": "VersionBundleElement"}], "${'$'}type": "MultiVersionIssueCustomField"},
                {"name": "Assignee", "value": null, "${'$'}type": "SingleUserIssueCustomField"},
                {"name": "Estimation", "value": 42, "${'$'}type": "PeriodIssueCustomField"}
              ],
              "${'$'}type": "Issue"
            }
        """.trimIndent()

        assertEquals(
            YouTrackIssue(
                id = IssueId("PROJ-42"),
                projectId = YouTrackProjectId("22-123"),
                customFields = mapOf(
                    "Priority" to ["Major"],
                    "State" to ["Fixed in branch"],
                    "Fix dev versions" to ["0.16.0-dev-1"],
                    "Assignee" to [],
                    "Estimation" to [],
                ),
            ),
            youTrackJson.decodeFromString<IssueDto>(json).toYouTrackIssue(),
        )
    }

    @Test
    fun `parses issue without fix dev versions`() {
        val json = """
            {
              "idReadable": "PROJ-42",
              "project": {"id": "22-123"},
              "customFields": [
                {"name": "State", "value": {"name": "Open"}},
                {"name": "Fix dev versions", "value": []}
              ]
            }
        """.trimIndent()

        assertEquals(
            YouTrackIssue(
                id = IssueId("PROJ-42"),
                projectId = YouTrackProjectId("22-123"),
                customFields = mapOf("State" to ["Open"], "Fix dev versions" to []),
            ),
            youTrackJson.decodeFromString<IssueDto>(json).toYouTrackIssue(),
        )
    }

    @Test
    fun `use proper type discriminator`() {
        assertEquals(
            """{"customFields":[{"${'$'}type":"MultiVersionIssueCustomField","name":"Fix dev versions","value":[{"name":"0.16.0-dev-2"}]},{"${'$'}type":"StateIssueCustomField","name":"State","value":{"name":"Fixed"}}]}""",
            youTrackJson.encodeToString(
                IssueUpdateRequest(
                    customFields = buildList {
                        add(
                            MultiVersionIssueCustomField(
                                name = "Fix dev versions",
                                value = [NamedEntity(name = "0.16.0-dev-2")]
                            )
                        )
                        add(StateIssueCustomField(name = "State", value = NamedEntity("Fixed")))
                    }
                )
            ),
        )
    }
}
