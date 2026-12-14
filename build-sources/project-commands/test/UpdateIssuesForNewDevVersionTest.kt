/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

import kotlinx.coroutines.runBlocking
import org.jetbrains.amper.youtrack.CustomFieldBundleId
import org.jetbrains.amper.youtrack.EntityWithId
import org.jetbrains.amper.youtrack.IssueComment
import org.jetbrains.amper.youtrack.IssueId
import org.jetbrains.amper.youtrack.IssueUpdateRequest
import org.jetbrains.amper.youtrack.LimitedVisibility
import org.jetbrains.amper.youtrack.MultiVersionIssueCustomField
import org.jetbrains.amper.youtrack.NamedEntity
import org.jetbrains.amper.youtrack.NestedGroup
import org.jetbrains.amper.youtrack.ProjectCustomField
import org.jetbrains.amper.youtrack.StateIssueCustomField
import org.jetbrains.amper.youtrack.YouTrackClient
import org.jetbrains.amper.youtrack.YouTrackIssue
import org.jetbrains.amper.youtrack.YouTrackProjectId
import utils.CommitSummary
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Tests [updateIssuesForNewDevVersion] against a fake YouTrack client, for a given set of commits per issue.
 */
class UpdateIssuesForNewDevVersionTest {
    private val fakeYouTrack = FakeYouTrack(initialBundleValues = [DEV_VERSION])

    @Test
    fun `fixed issue without fix dev versions gets the new dev version`() = runBlocking {
        fakeYouTrack.addIssue("KTC-1", state = "Fixed")

        runUpdate(mapOf(IssueId("KTC-1") to [commit("KTC-1 fix a bug")]))

        val update = assertSingleIssueUpdate("KTC-1")
        assertEquals(1, update.customFields.size, "a fixed issue should not get its state updated")
        val field = assertIs<MultiVersionIssueCustomField>(update.customFields.single())
        assertEquals("Fix dev versions", field.name)
        assertEquals([DEV_VERSION], field.value.map { it.name })
    }

    @Test
    fun `fixed in branch issue without fix dev versions is also marked as fixed`() = runBlocking {
        fakeYouTrack.addIssue("KTC-1", state = "Fixed in branch")

        runUpdate(mapOf(IssueId("KTC-1") to [commit("KTC-1 fix a bug")]))

        val update = assertSingleIssueUpdate("KTC-1")
        val versionField = assertIs<MultiVersionIssueCustomField>(update.customFields.single { it.name == "Fix dev versions" })
        assertEquals([DEV_VERSION], versionField.value.map { it.name })
        val stateField = assertIs<StateIssueCustomField>(update.customFields.single { it.name == "State" })
        assertEquals("Fixed", stateField.value.name)
    }

    @Test
    fun `fixed issue that already has fix dev versions is left untouched`() = runBlocking {
        fakeYouTrack.addIssue("KTC-1", state = "Fixed", fixDevVersions = ["0.16.0-dev-1"])

        runUpdate(mapOf(IssueId("KTC-1") to [commit("KTC-1 fix a bug")]))

        assertEquals([], fakeYouTrack.issueUpdates)
        assertEquals([], fakeYouTrack.comments)
    }

    @Test
    fun `fixed in branch issue with a different fix dev version gets an invalid state comment`() = runBlocking {
        fakeYouTrack.addIssue("KTC-1", state = "Fixed in branch", fixDevVersions = ["0.16.0-dev-1"])

        runUpdate(mapOf(IssueId("KTC-1") to [commit("KTC-1 fix a bug")]))

        assertEquals(expectedInvalidStateComment("KTC-1 fix a bug"), assertSingleCommentUpdate("KTC-1").text)
        assertEquals([], fakeYouTrack.issueUpdates)
    }

    @Test
    fun `fixed in branch issue that already has the new dev version is marked as fixed without touching it`() = runBlocking {
        fakeYouTrack.addIssue("KTC-1", state = "Fixed in branch", fixDevVersions = [DEV_VERSION])

        runUpdate(mapOf(IssueId("KTC-1") to [commit("KTC-1 fix a bug")]))

        val update = assertSingleIssueUpdate("KTC-1")
        assertEquals(1, update.customFields.size, "the fix dev versions should be left untouched, only the state should change")
        val field = assertIs<StateIssueCustomField>(update.customFields.single())
        assertEquals("State", field.name)
        assertEquals("Fixed", field.value.name)
    }

    @Test
    fun `unfixed issue gets a comment about the published commits`() = runBlocking {
        fakeYouTrack.addIssue("KTC-1", state = "In Progress")

        runUpdate(mapOf(IssueId("KTC-1") to [commit("KTC-1 fix a bug"), commit("KTC-1 fix it better")]))

        val comment = assertSingleCommentUpdate("KTC-1")
        assertEquals(
            """
            Some commits mentioning this issue were published in version **$DEV_VERSION**:

             - [$SHORT_SHA](https://github.com/JetBrains/kotlin-toolchain/commit/$FULL_SHA) — KTC-1 fix a bug <span style="color:dimgray;">_(by Test Author)_</span>
             - [$SHORT_SHA](https://github.com/JetBrains/kotlin-toolchain/commit/$FULL_SHA) — KTC-1 fix it better <span style="color:dimgray;">_(by Test Author)_</span>

            If the issue is fixed as a result, please mark it as `Fixed` and update `Fix dev versions` to **$DEV_VERSION**.
            """.trimIndent() + "\n",
            comment.text,
        )
        val visibility = assertIs<LimitedVisibility>(comment.visibility)
        val group = assertIs<NestedGroup>(visibility.permittedGroups.single())
        assertEquals("10-3", group.id, "Visibility group should be 10-3 (jetbrains-team)")
        assertEquals([], fakeYouTrack.issueUpdates, "an unfixed issue should not get its fields updated")
    }

    @Test
    fun `unfixed issue with existing fix dev versions gets an invalid state comment`() = runBlocking {
        fakeYouTrack.addIssue("KTC-1", state = "In Progress", fixDevVersions = ["0.16.0-dev-1"])
        fakeYouTrack.addIssue("KTC-2", state = null, fixDevVersions = ["0.16.0-dev-1"])

        runUpdate(mapOf(
            IssueId("KTC-1") to [commit("KTC-1 fix a bug")],
            IssueId("KTC-2") to [commit("KTC-2 fix another bug")],
        ))

        assertEquals(
            expectedInvalidStateComment("KTC-1 fix a bug"),
            assertSingleCommentUpdate("KTC-1").text,
        )
        assertEquals(
            expectedInvalidStateComment("KTC-2 fix another bug"),
            assertSingleCommentUpdate("KTC-2").text,
        )
        assertEquals([], fakeYouTrack.issueUpdates)
    }

    @Test
    fun `unknown issue is skipped`() = runBlocking {
        runUpdate(mapOf(IssueId("KTC-404") to [commit("KTC-404 fix a bug")]))

        assertEquals([], fakeYouTrack.issueUpdates)
        assertEquals([], fakeYouTrack.comments)
        assertEquals([], fakeYouTrack.addedBundleValues)
    }

    @Test
    fun `an issue that fails to update does not prevent the other issues from being updated`() = runBlocking {
        fakeYouTrack.addIssue("KTC-1", state = "Fixed")
        fakeYouTrack.addIssue("KTC-2", state = "Fixed")
        fakeYouTrack.failUpdatesFor(IssueId("KTC-1"))

        runUpdate(mapOf(
            IssueId("KTC-1") to [commit("KTC-1 fix a bug")],
            IssueId("KTC-2") to [commit("KTC-2 fix another bug")],
        ))

        assertEquals([], fakeYouTrack.issueUpdates.filter { it.issueId == IssueId("KTC-1") })
        val otherIssueUpdate = assertSingleIssueUpdate("KTC-2")
        assertEquals(1, otherIssueUpdate.customFields.size)
    }

    @Test
    fun `the new dev version is created in the field bundle when it is missing`() = runBlocking {
        val fake = FakeYouTrack(initialBundleValues = ["0.16.0-dev-1"])
        fake.addIssue("KTC-1", state = "Fixed")

        runUpdate(mapOf(IssueId("KTC-1") to [commit("KTC-1 fix a bug")]), fake)

        assertEquals([DEV_VERSION], fake.addedBundleValues)
    }

    private suspend fun runUpdate(
        commitsByIssue: Map<IssueId, List<CommitSummary>>,
        fake: FakeYouTrack = fakeYouTrack,
        devVersion: String = DEV_VERSION,
    ) {
        fake.updateIssuesForNewDevVersion(devVersion, commitsByIssue)
    }

    private fun commit(message: String): CommitSummary = CommitSummary(
        fullSha = FULL_SHA,
        shortSha = SHORT_SHA,
        fullMessage = message,
        shortMessage = message.substringBefore("\n\n"),
        authorName = "Test Author",
    )

    private fun expectedInvalidStateComment(commitMessage: String): String = """
        Some commits mentioning this issue were published in version **$DEV_VERSION**:

         - [$SHORT_SHA](https://github.com/JetBrains/kotlin-toolchain/commit/$FULL_SHA) — $commitMessage <span style="color:dimgray;">_(by Test Author)_</span>

        This issue has `Fix dev versions` already set to 0.16.0-dev-1, but is not marked as `Fixed`, which is an invalid state.

        Please resolve it in one of the following ways:
         - if the issue is not actually fixed (not even with the new commits), remove `Fix dev versions`
         - if the issue is now fixed (or was already), mark the issue as `Fixed`, and select the appropriate `Fix dev versions` value (use **$DEV_VERSION** if it was fixed with the new commits)
        """.trimIndent() + "\n"

    private fun assertSingleIssueUpdate(issueId: String): IssueUpdateRequest {
        val updates = fakeYouTrack.issueUpdates.filter { it.issueId == IssueId(issueId) }
        assertEquals(1, updates.size, "Expected exactly one update of $issueId, but got: ${fakeYouTrack.issueUpdates}")
        return updates.single().request
    }

    private fun assertSingleCommentUpdate(issueId: String): IssueComment {
        val comments = fakeYouTrack.comments.filter { it.issueId == IssueId(issueId) }
        assertEquals(1, comments.size, "Expected exactly one comment on $issueId, but got: ${fakeYouTrack.comments}")
        return comments.single().comment
    }

    private companion object {
        const val DEV_VERSION = "0.17.0-dev-100"
        const val FULL_SHA = "abcd1234abcd1234abcd1234abcd1234abcd1234"
        val SHORT_SHA = FULL_SHA.take(7)
    }
}

private data class RecordedIssueUpdate(val issueId: IssueId, val request: IssueUpdateRequest)
private data class RecordedComment(val issueId: IssueId, val comment: IssueComment)

/**
 * A fake YouTrack client that records the issue updates, comments, and bundle values it receives, and serves a small
 * set of canned issues.
 */
private class FakeYouTrack(initialBundleValues: Set<String>) : YouTrackClient {
    private class FakeIssue(val state: String?, val fixDevVersions: List<String>)

    /** The issue updates received so far. */
    val issueUpdates = mutableListOf<RecordedIssueUpdate>()

    /** The comments received so far. */
    val comments = mutableListOf<RecordedComment>()

    /** The version bundle values added so far. */
    val addedBundleValues = mutableListOf<String>()

    private val issues = mutableMapOf<String, FakeIssue>()
    private val bundleValues = initialBundleValues.toMutableSet()

    /** The issue IDs for which update requests fail with an [IOException]. */
    private val failingIssueIds = mutableSetOf<IssueId>()

    fun addIssue(issueId: String, state: String?, fixDevVersions: List<String> = []) {
        issues[issueId] = FakeIssue(state, fixDevVersions)
    }

    fun failUpdatesFor(issueId: IssueId) {
        failingIssueIds.add(issueId)
    }

    override suspend fun getIssue(issueId: IssueId): YouTrackIssue? {
        val issue = issues[issueId.id] ?: return null
        return YouTrackIssue(
            id = issueId,
            projectId = YouTrackProjectId("22-1"),
            customFields = buildMap {
                if (issue.state != null) put("State", [issue.state])
                if (issue.fixDevVersions.isNotEmpty()) put("Fix dev versions", issue.fixDevVersions)
            },
        )
    }

    override suspend fun getProjectCustomFields(projectId: YouTrackProjectId): List<ProjectCustomField> =
        [ProjectCustomField(field = NamedEntity("Fix dev versions"), bundle = EntityWithId("bundle-1"))]

    override suspend fun getVersionBundleValues(bundleId: CustomFieldBundleId): List<String> = bundleValues.toList()

    override suspend fun addVersionBundleValue(bundleId: CustomFieldBundleId, value: String) {
        bundleValues.add(value)
        addedBundleValues.add(value)
    }

    override suspend fun updateIssue(issueId: IssueId, updateRequest: IssueUpdateRequest) {
        if (issueId in failingIssueIds) {
            throw IOException("fake failure while updating $issueId")
        }
        issueUpdates.add(RecordedIssueUpdate(issueId, updateRequest))
    }

    override suspend fun addComment(issueId: IssueId, comment: IssueComment) {
        comments.add(RecordedComment(issueId, comment))
    }

    override fun close() {}
}
