/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package utils

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.ObjectReader
import org.eclipse.jgit.revwalk.RevCommit
import org.jetbrains.amper.jgit.CommitRange
import org.jetbrains.amper.jgit.useCommitRangeSequence
import org.jetbrains.amper.youtrack.IssueId

private val ktcIssueIdRegex = Regex("""\bKTC-\d+\b""")

/**
 * Essential information about a commit.
 */
internal data class CommitSummary(
    /**
     * The SHA-1 of this commit.
     */
    val fullSha: String,
    /**
     * A prefix of the SHA-1 of this commit, long enough to identify it uniquely in the repo.
     */
    val shortSha: String,
    /**
     * The complete commit message.
     */
    val fullMessage: String,
    /**
     * The first "line" of the commit message, as defined by the `--pretty=oneline` format of the git CLI.
     *
     * The first line is everything up to the first pair of LFs.
     */
    val shortMessage: String,
    /**
     * The full name of the author of the commit.
     */
    val authorName: String,
)

/**
 * Finds issue IDs in the commit messages of the given [commitRange], and group the commits by referenced issue IDs.
 *
 * A given commit can appear in multiple groups if it references multiple issues.
 */
internal fun Git.commitsByReferencedIssueId(commitRange: CommitRange): Map<IssueId, List<CommitSummary>> =
    repository.newObjectReader().use { objectReader ->
        repository.useCommitRangeSequence(commitRange) { commits ->
            commits
                .flatMap { commit ->
                    val commitSummary = commit.toCommitSummary(objectReader)
                    findAllKtcIssueIds(commit.fullMessage).map { it to commitSummary }
                }
                .groupBy(keySelector = { it.first }, valueTransform = { it.second })
        }
    }

private fun RevCommit.toCommitSummary(objectReader: ObjectReader): CommitSummary = CommitSummary(
    fullSha = id.name,
    shortSha = objectReader.abbreviate(id).name(),
    fullMessage = fullMessage,
    shortMessage = shortMessage,
    authorName = authorIdent.name,
)

private fun findAllKtcIssueIds(text: String): Sequence<IssueId> =
    ktcIssueIdRegex.findAll(text).map { IssueId(it.value) }.distinct()
