/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.jgit

import org.eclipse.jgit.api.Git
import java.nio.file.Path

/**
 * Opens this directory as a [Git] repository.
 *
 * This [Path] can be a `.git` directory, a repository root (containing a `.git` dir), or a git worktree root
 * (containing a `.git` file).
 *
 * Use [ignoreGlobalConfig] to ignore the Git config from the current machine, making the behavior independent of it.
 * It is useful to avoid issues with config parameters that JGit does not support.
 * For example, the `patience` diff algorithm isn't supported.
 */
fun <T> Path.useGit(ignoreGlobalConfig: Boolean = false, block: (Git) -> T): T = if (ignoreGlobalConfig) {
    runWithoutGlobalGitConfig {
        useGit(block)
    }
} else {
    useGit(block)
}

private fun <T> Path.useGit(block: (Git) -> T): T = Git.open(this.toFile()).use(block)
