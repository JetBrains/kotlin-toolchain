/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package utils

import org.eclipse.jgit.api.Git
import org.jetbrains.amper.jgit.CommitRange
import org.jetbrains.amper.jgit.useGit
import org.jetbrains.amper.youtrack.IssueId
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CommitsByIssueIdTest {
    private val repoDir: Path = createTempDirectory("commits-by-issue-id-test")

    @AfterTest
    fun cleanup() {
        // JGit writes git object files as read-only, which can't be deleted on Windows without clearing the attribute
        repoDir.toFile().walkBottomUp().forEach {
            it.setWritable(true)
            it.delete()
        }
    }

    @Test
    fun `groups the commits of the range by referenced issue ID`() {
        createCommits("KTC-1 first fix", "no issue here", "KTC-2 second fix", "KTC-1 third fix")

        val result = commitsByIssueId(allCommits())

        assertEquals(["KTC-1", "KTC-2"], result.keys.map { it.id })
        assertEquals(["KTC-1 third fix", "KTC-1 first fix"], result.getValue(IssueId("KTC-1")).map { it.shortMessage })
        assertEquals(["KTC-2 second fix"], result.getValue(IssueId("KTC-2")).map { it.shortMessage })
    }

    @Test
    fun `commit summaries carry the commit details`() {
        val sha = createCommits("KTC-1 fix a bug\n\nThe body also references KTC-2").single()

        val result = commitsByIssueId(allCommits())

        val summary = result.getValue(IssueId("KTC-1")).single()
        assertEquals(sha, summary.fullSha)
        assertEquals("KTC-1 fix a bug", summary.shortMessage)
        assertEquals("Test Author", summary.authorName)
        assertTrue(sha.startsWith(summary.shortSha), "the short SHA should abbreviate the full SHA")
        assertTrue(IssueId("KTC-2") in result, "issue IDs should also be found in the commit body")
    }

    @Test
    fun `a commit referencing several issues appears in each group`() {
        createCommits("fix both KTC-1 and KTC-2")

        val result = commitsByIssueId(allCommits())

        assertEquals(["KTC-1", "KTC-2"], result.keys.map { it.id })
        assertEquals(
            result.getValue(IssueId("KTC-1")),
            result.getValue(IssueId("KTC-2")),
            "both groups should contain the same commit",
        )
    }

    @Test
    fun `the same issue referenced several times in a commit yields a single entry`() {
        createCommits("KTC-1 fix and KTC-1 refactor")

        val result = commitsByIssueId(allCommits())

        assertEquals(1, result.getValue(IssueId("KTC-1")).size)
    }

    @Test
    fun `commits without any referenced issue are dropped`() {
        createCommits("fix a bug", "KTC-1abc is not an issue ID", "XKTC-1 neither", "ktc-1 is case sensitive")

        assertTrue(commitsByIssueId(allCommits()).isEmpty())
    }

    @Test
    fun `only the commits of the range are considered`() {
        val shas = createCommits("KTC-1 first", "KTC-2 second", "KTC-3 third")

        val result = commitsByIssueId(CommitRange(startExclusive = shas.first(), endInclusive = shas.last()))

        assertEquals(["KTC-2", "KTC-3"], result.keys.map { it.id }.toSet())
    }

    private fun commitsByIssueId(range: CommitRange) =
        repoDir.useGit(ignoreGlobalConfig = true) { it.commitsByReferencedIssueId(range) }

    private fun allCommits(): CommitRange = CommitRange(startExclusive = null, endInclusive = "HEAD")

    private fun createCommits(vararg messages: String): List<String> =
        Git.init().setDirectory(repoDir.toFile()).call().use { git ->
            messages.mapIndexed { index, message ->
                val fileName = "file$index.txt"
                repoDir.resolve(fileName).writeText(fileName)
                git.add().addFilepattern(fileName).call()
                git.commit().setMessage(message).setSign(false).setAuthor("Test Author", "author@example.com").call().name
            }
        }
}
