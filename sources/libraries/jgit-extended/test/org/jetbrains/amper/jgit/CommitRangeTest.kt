/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.jgit

import org.eclipse.jgit.api.Git
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CommitRangeTest {
    private val repoDir: Path = createTempDirectory("commit-range-test")

    @AfterTest
    fun cleanup() {
        // JGit writes git object files as read-only, which can't be deleted on Windows without clearing the attribute
        repoDir.toFile().walkBottomUp().forEach {
            it.setWritable(true)
            it.delete()
        }
    }

    /**
     * Creates a chain of commits, one per file, and returns their hashes from the oldest to the newest.
     * Each commit's message is `Message <index>` (1-based).
     */
    private fun createCommits(count: Int): List<String> =
        Git.init().setDirectory(repoDir.toFile()).call().use { git ->
            (1..count).map { index ->
                git.commitFile("file$index.txt", "Message $index")
            }
        }

    private fun Git.commitFile(name: String, message: String): String {
        repoDir.resolve(name).writeText(name)
        add().addFilepattern(name).call()
        return commit().setMessage(message).setSign(false).setAuthor("Test", "test@example.com").call().name
    }

    /**
     * Collects the messages of the commits yielded for the given [range], keyed by commit hash.
     */
    private fun messagesIn(range: CommitRange): Map<String, String> =
        repoDir.useGit(ignoreGlobalConfig = true) { git ->
            git.repository.useCommitRangeSequence(range) { commits ->
                commits.associate { it.id.name to it.fullMessage }
            }
        }

    @Test
    fun `yields only the commits between the exclusive start and the inclusive end`() {
        val commits = createCommits(count = 5)

        val messages = messagesIn(CommitRange(startExclusive = commits[1], endInclusive = commits[3]))

        assertEquals(
            mapOf(
                commits[2] to "Message 3",
                commits[3] to "Message 4",
            ),
            messages,
        )
    }

    @Test
    fun `yields a single revision and all its parents when there is no exclusive start`() {
        val commits = createCommits(count = 5)

        val messages = messagesIn(CommitRange(startExclusive = null, endInclusive = commits[1]))

        assertEquals(
            mapOf(
                commits[0] to "Message 1",
                commits[1] to "Message 2",
            ),
            messages,
        )
    }

    @Test
    fun `resolves range revisions like git does, including HEAD`() {
        val commits = createCommits(count = 5)

        val messages = messagesIn(CommitRange(startExclusive = commits[1], endInclusive = "HEAD"))

        assertEquals(
            mapOf(
                commits[2] to "Message 3",
                commits[3] to "Message 4",
                commits[4] to "Message 5",
            ),
            messages,
        )
    }

    @Test
    fun `fails when a revision of the range cannot be resolved`() {
        createCommits(count = 1)

        assertFailsWith<IllegalStateException> {
            messagesIn(CommitRange(startExclusive = null, endInclusive = "unknown-revision"))
        }
    }
}
