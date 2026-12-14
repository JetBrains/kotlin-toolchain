/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

@file:Suppress("ReplacePrintlnWithLogging")

import kotlinx.coroutines.runBlocking
import kotlinx.io.IOException
import org.jetbrains.amper.jgit.CommitRange
import org.jetbrains.amper.jgit.useGit
import org.jetbrains.amper.plugins.ExecutionAvoidance
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.TaskAction
import org.jetbrains.amper.youtrack.IssueComment
import org.jetbrains.amper.youtrack.IssueId
import org.jetbrains.amper.youtrack.IssueUpdateRequest
import org.jetbrains.amper.youtrack.MultiVersionIssueCustomField
import org.jetbrains.amper.youtrack.NamedEntity
import org.jetbrains.amper.youtrack.StateIssueCustomField
import org.jetbrains.amper.youtrack.Visibility
import org.jetbrains.amper.youtrack.YouTrackClient
import org.jetbrains.amper.youtrack.YouTrackIssue
import org.jetbrains.amper.youtrack.YouTrackProjectId
import org.jetbrains.amper.youtrack.ensureVersionExists
import utils.CommitSummary
import utils.commitsByReferencedIssueId
import java.nio.file.Path
import kotlin.use

private const val StateFieldName = "State"
private const val FixDevVersionsFieldName = "Fix dev versions"

private const val StateFixed = "Fixed"
private const val StateFixedInBranch = "Fixed in branch"

/**
 * The value of the `State` custom field of this issue, if any.
 */
private val YouTrackIssue.state: String?
    get() = customFields[StateFieldName]?.singleOrNull()

/**
 * The values of the `Fix dev versions` custom field of this issue.
 */
private val YouTrackIssue.fixDevVersions: List<String>
    get() = customFields[FixDevVersionsFieldName] ?: []


/**
 * Updates the `Fix dev versions` field of the YouTrack issues referenced by the published commits, or leave a
 * comment in situations where it would be incorrect to update the fields.
 *
 * Inputs are read from environment variables (provided by the CI):
 * * `KTC_LAST_DEV_VERSION_COMMIT`: the commit of the previously published dev version — the exclusive start of the
 *   commit range. Optional: when absent or blank, the range has no lower bound and extends to the root of the history
 * * `KTC_NEW_DEV_VERSION_COMMIT`: the commit of the newly published dev version — the inclusive end of the commit range
 * * `KTC_NEW_DEV_VERSION`: the dev version in which these commits were published
 * * `KTC_YOUTRACK_TOKEN`: the YouTrack permanent token to use for API calls
 */
@TaskAction(ExecutionAvoidance.Disabled) // this task has side effects on YouTrack
fun updateYouTrackForNewDevVersion(
    // Disable dependency inference here as depending on the project root will make this depend on **EVERYTHING**,
    //  as the build-directory is inside the project-root.
    @Input(inferTaskDependency = false) amperRootDir: Path,
) {
    val commitRange = CommitRange(
        startExclusive = System.getenv("KTC_LAST_DEV_VERSION_COMMIT")?.takeIf { it.isNotBlank() },
        endInclusive = requiredEnv("KTC_NEW_DEV_VERSION_COMMIT"),
    )
    val devVersion = requiredEnv("KTC_NEW_DEV_VERSION")
    val token = requiredEnv("KTC_YOUTRACK_TOKEN")

    println("Looking for issue references in commits ${commitRange.startExclusive}..${commitRange.endInclusive}")
    val commitsByIssue = commitsByIssueId(amperRootDir, commitRange)
    if (commitsByIssue.isEmpty()) {
        println("No YouTrack issues are referenced in the published commits")
        return
    }
    val issueIds = commitsByIssue.keys
    if (issueIds.size > 50 && System.getenv("KTC_BYPASS_YOUTRACK_ISSUE_COUNT_SAFETY_AND_FIX_THEM_ALL") != "true") {
        error("The commit range ${commitRange.startExclusive}..${commitRange.endInclusive} contains " +
                "references to ${issueIds.size} different issues. This is suspicious and may indicate a problem with " +
                "the commit range. See the list of issues:\n$issueIds\n\n" +
                "If the range is correct and you do want to update that many, run it locally with:\n" +
                """
                    KTC_YOUTRACK_TOKEN=<INSERT_YOUR_YOUTRACK_TOKEN_HERE> \
                    KTC_NEW_DEV_VERSION=$devVersion \
                    KTC_NEW_DEV_VERSION_COMMIT=${commitRange.endInclusive} \
                    KTC_LAST_DEV_VERSION_COMMIT=${commitRange.startExclusive} \
                    KTC_BYPASS_YOUTRACK_ISSUE_COUNT_SAFETY_AND_FIX_THEM_ALL=true \
                    kotlin do updateYouTrackForNewDevVersion
                """.trimIndent())
    }

    println("Updating ${issueIds.size} YouTrack issues (State and Fix dev versions)...")
    runBlocking {
        YouTrackClient(serverUrl = "https://youtrack.jetbrains.com/", token = token).use { youTrack ->
            // We only do this when we actually have issues to update (so, after the above check), because we don't want to
            // pollute the possible values in this field more than necessary.
            youTrack.updateIssuesForNewDevVersion(devVersion, commitsByIssue)
        }
    }
}

internal suspend fun YouTrackClient.updateIssuesForNewDevVersion(
    devVersion: String,
    commitsByIssue: Map<IssueId, List<CommitSummary>>,
) {
    if (ensureVersionExists(YouTrackProjectId("KTC"), FixDevVersionsFieldName, devVersion)) {
        println("Created version '$devVersion' in the '$FixDevVersionsFieldName' field")
    }
    updateIssues(commitsByIssue, devVersion)
}

private fun requiredEnv(name: String): String = checkNotNull(System.getenv(name)?.takeIf { it.isNotBlank() }) {
    "The $name environment variable is required"
}

/**
 * Groups the commits in the given [commitRange] by the IDs of the KTC YouTrack issues they reference.
 *
 * Fails if one of the revisions cannot be resolved to a commit.
 */
private fun commitsByIssueId(repoDir: Path, commitRange: CommitRange): Map<IssueId, List<CommitSummary>> =
    repoDir.useGit(ignoreGlobalConfig = true) { git ->
        git.commitsByReferencedIssueId(commitRange)
    }

private suspend fun YouTrackClient.updateIssues(commitsByIssue: Map<IssueId, List<CommitSummary>>, devVersion: String) {
    commitsByIssue.forEach { [issueId, commits] ->
        val issue = getIssue(issueId)
        if (issue == null) {
            val commitList = commits.joinToString("\n\n") {
                "Commit ${it.shortSha} by ${it.authorName} ------------------------\n${it.fullMessage}"
            }
            System.err.println("WARNING: skipping update of issue $issueId because it was not found in YouTrack. " +
                    "It was referenced by the following commits:\n\n$commitList")
        } else {
            try {
                updateIssue(issue, commits, devVersion)
            } catch (e: IOException) {
                System.err.println("ERROR: failed to update issue $issueId")
                e.printStackTrace()
            }
        }
    }
}

/**
 * Updates a single issue referenced by the given [commits] for the given [devVersion], depending on its state:
 * * a fixed issue without `Fix dev versions` gets the new dev version (and is additionally marked as `Fixed` if it
 *   was `Fixed in branch`)
 * * a fixed issue that already has `Fix dev versions` was fixed in a previous dev version and is left untouched
 * * an issue that is not fixed gets a comment (see [generateNotFixedComment] and [generateInvalidStateComment])
 */
private suspend fun YouTrackClient.updateIssue(
    issue: YouTrackIssue,
    commits: List<CommitSummary>,
    devVersion: String,
) {
    if (issue.fixDevVersions.isEmpty()) {
        when (issue.state) {
            StateFixed -> {
                println("${issue.id}: setting fix dev version to $devVersion")
                updateIssueFields(issue.id, devVersion, markFixed = false)
            }
            StateFixedInBranch -> {
                println("${issue.id}: setting fix dev version to $devVersion and marking as Fixed")
                updateIssueFields(issue.id, devVersion, markFixed = true)
            }
            else -> {
                // We don't set anything because we don't know if the commits actually fix the issue or are just related
                println("${issue.id}: not fixed (state '${issue.state}'), adding a comment")
                addComment(issue.id, generateNotFixedComment(commits, devVersion))
            }
        }
    } else {
        when (issue.state) {
            StateFixed -> {
                // It's ok to push new commits mentioning the issue after it's been fixed.
                // If the issue wasn't actually fixed, it should have been re-opened first.
                // Here, we assume it's just related commits that don't fit it again, so we keep the existing dev version.
                println("${issue.id}: already fixed in ${issue.fixDevVersions.joinToString()}, nothing to do")
            }
            StateFixedInBranch if devVersion in issue.fixDevVersions -> {
                // Some dev pre-emptively set the dev version while the publication was still running
                println("${issue.id}: already set to dev version ${issue.fixDevVersions.joinToString()}, marking as fixed")
                updateIssueFields(issue.id, devVersion = null, markFixed = true)
            }
            else -> {
                println("${issue.id}: has fix dev versions ${issue.fixDevVersions.joinToString()} but is not marked as Fixed, adding a comment")
                addComment(issue.id, generateInvalidStateComment(commits, devVersion, issue.fixDevVersions))
            }
        }
    }
}

/**
 * Sets the `Fix dev versions` field of the given issue to [devVersion] (if non-null),
 * and the `State` field to `Fixed` if [markFixed] is true.
 *
 * The [devVersion] must already exist in the field's bundle (see [ensureVersionExists]).
 */
private suspend fun YouTrackClient.updateIssueFields(issueId: IssueId, devVersion: String?, markFixed: Boolean) {
    updateIssue(issueId, IssueUpdateRequest(
        customFields = buildList {
            if (devVersion != null) {
                add(MultiVersionIssueCustomField(name = FixDevVersionsFieldName, value = [NamedEntity(devVersion)]))
            }
            if (markFixed) {
                add(StateIssueCustomField(name = StateFieldName, value = NamedEntity(StateFixed)))
            }
        }
    ))
}

private fun generateNotFixedComment(
    commits: List<CommitSummary>,
    devVersion: String,
): IssueComment = IssueComment(
    text = buildString {
        appendPublishedCommits(commits, devVersion)
        appendLine()
        appendLine("If the issue is fixed as a result, please mark it as `Fixed` and update `Fix dev versions` to **$devVersion**.")
    },
    visibility = Visibility.JetBrainsOnly,
)

/**
 * Generates a comment for an issue that has [existingDevVersions] in `Fix dev versions` but is not marked as `Fixed`,
 * which is an invalid state: the dev version should be removed, or the issue should be marked as `Fixed` (with the
 * existing dev version if it was really fixed back then, or with [devVersion] if it's only fixed thanks to the new
 * commits).
 */
private fun generateInvalidStateComment(
    commits: List<CommitSummary>,
    devVersion: String,
    existingDevVersions: List<String>,
): IssueComment = IssueComment(
    text = buildString {
        appendPublishedCommits(commits, devVersion)
        appendLine()
        appendLine("This issue has `Fix dev versions` already set to ${existingDevVersions.joinToString()}, but is not marked as `Fixed`, which is an invalid state.")
        appendLine()
        appendLine("Please resolve it in one of the following ways:")
        appendLine(" - if the issue is not actually fixed (not even with the new commits), remove `Fix dev versions`")
        appendLine(" - if the issue is now fixed (or was already), mark the issue as `Fixed`, and select the appropriate `Fix dev versions` value (use **$devVersion** if it was fixed with the new commits)")
    },
    visibility = Visibility.JetBrainsOnly,
)

private fun StringBuilder.appendPublishedCommits(commits: List<CommitSummary>, devVersion: String) {
    appendLine("Some commits mentioning this issue were published in version **$devVersion**:")
    appendLine()
    commits.forEach {
        appendLine(" - [${it.shortSha}](https://github.com/JetBrains/kotlin-toolchain/commit/${it.fullSha}) — ${it.shortMessage} <span style=\"color:dimgray;\">_(by ${it.authorName})_</span>")
    }
}
