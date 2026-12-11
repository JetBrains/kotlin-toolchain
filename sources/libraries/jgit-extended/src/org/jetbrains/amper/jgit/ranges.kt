/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.jgit

import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevWalk
import kotlin.use

/**
 * Denotes a range of commits.
 */
data class CommitRange(
    /**
     * The start of the commit range, from the point of view of starting from the root (`A` when thinking of `A..B`).
     * This commit and its parents are excluded from the set that results from this range.
     * This commit marks the end of a graph traversal (when going up the parent chain).
     *
     * Null represents a range without lower bound. The corresponding traversal goes all the way to the root.
     */
    val startExclusive: String?,
    /**
     * The end of the commit range, from the point of view of starting from the root (`B` when thinking of `A..B`).
     * It's therefore the tip of the branch we want to explore, which is where a graph traversal _starts_ (when going
     * up the parent chain).
     */
    val endInclusive: String,
)

/**
 * Resolves the given [commitRange] and runs the given [block] with the sequence of commits being traversed.
 *
 * Fails if one of the revisions cannot be resolved to a commit.
 */
fun <T> Repository.useCommitRangeSequence(commitRange: CommitRange, block: (Sequence<RevCommit>) -> T): T =
    RevWalk(this).use { walk ->
        val excludedCommitRoot = commitRange.startExclusive
        if (excludedCommitRoot != null) {
            walk.markUninteresting(walk.parseCommit(resolveCommit(excludedCommitRoot)))
        }
        // The "end" of the range A..B is where the graph traversal starts, hence the weird markStart(end)
        walk.markStart(walk.parseCommit(resolveCommit(commitRange.endInclusive)))
        block(walk.asSequence())
    }

private fun Repository.resolveCommit(ref: String): ObjectId = resolve("$ref^{commit}")
    ?: error("Commit '$ref' was not found in the git repository at $directory")
