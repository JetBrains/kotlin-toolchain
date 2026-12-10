/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.jgit

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.Config
import org.eclipse.jgit.storage.file.FileBasedConfig
import org.eclipse.jgit.util.FS
import org.eclipse.jgit.util.SystemReader
import kotlin.contracts.InvocationKind
import kotlin.contracts.contract

/**
 * Runs the provided [block] of code with an empty system and user git config, ignoring the host machine's Git config.
 *
 * Any git operation (most importantly [Git.open]) within the given block will disregard the global git config of the machine.
 *
 * It is useful to avoid issues with config parameters that JGit does not support.
 * For example, the `patience` diff algorithm isn't supported.
 */
fun <T> runWithoutGlobalGitConfig(block: () -> T): T {
    contract {
        callsInPlace(block, InvocationKind.EXACTLY_ONCE)
        returnsResultOf(block)
    }
    val oldSystemReader = SystemReader.getInstance()
    try {
        SystemReader.setInstance(EmptyConfigSystemReader(oldSystemReader))
        return block()
    } finally {
        SystemReader.setInstance(oldSystemReader)
    }
}

private class EmptyConfigSystemReader(private val delegate: SystemReader = getInstance()) : SystemReader() {
    override fun getHostname(): String? = delegate.hostname
    override fun getenv(variable: String?): String? = delegate.getenv(variable)
    override fun getProperty(key: String?): String? = delegate.getProperty(key)
    @Suppress("DEPRECATION") // Is just a delegate call
    @Deprecated("Deprecated in Java")
    override fun getCurrentTime(): Long = delegate.currentTime
    @Suppress("DEPRECATION") // Is just a delegate call
    @Deprecated("Deprecated in Java")
    override fun getTimezone(`when`: Long): Int = delegate.getTimezone(`when`)
    override fun openUserConfig(parent: Config?, fs: FS?): FileBasedConfig = NoopFileBasedConfig(parent, fs)
    override fun openSystemConfig(parent: Config?, fs: FS?): FileBasedConfig = NoopFileBasedConfig(parent, fs)
    override fun openJGitConfig(parent: Config?, fs: FS?): FileBasedConfig = delegate.openJGitConfig(parent, fs)
}

private class NoopFileBasedConfig(parent: Config?, fs: FS?) : FileBasedConfig(parent, null, fs) {
    override fun load() {}
    override fun isOutdated(): Boolean = false
}
