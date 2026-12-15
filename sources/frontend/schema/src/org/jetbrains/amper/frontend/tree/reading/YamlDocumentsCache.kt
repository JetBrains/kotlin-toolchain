/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.tree.reading

import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * A cache of the YAML files read via the [Path]-based [readTree]: each file is read and parsed
 * only once, so that the trees for the following reads of the same file can be built on top of the cached documents.
 * For example, a module file is read both for the minimal module and for the full module tree.
 *
 * The cache doesn't react to file changes, so the cache lifetime matters: a host that keeps the model up to
 * date creates a new cache for every re-reading, but a host that handles the changes itself may keep the
 * cache for longer (as long as it invalidates it properly).
 *
 * Files that can't be parsed as YAML (`null` returned by the loader) are not cached.
 */
class YamlDocumentsCache {
    private val files = ConcurrentHashMap<Path, SnakeYamlDocuments>()
    private val fileLocks = ConcurrentHashMap<Path, Any>()

    /**
     * The number of the cached files, for tests.
     */
    internal val size: Int get() = files.size

    /**
     * Returns the cached [SnakeYamlDocuments] for the given [file], or loads it with [loader] if it is not cached yet.
     *
     * Concurrent callers for the same file wait for the first loader instead of parsing the file in parallel.
     * If a loader returns `null`, it is not cached.
     */
    internal fun getOrLoad(file: Path, loader: () -> SnakeYamlDocuments?): SnakeYamlDocuments? {
        files[file]?.let { return it }

        val lock = fileLocks.computeIfAbsent(file) { Any() }
        synchronized(lock) {
            files[file]?.let { return it }
            val loaded = loader()
            if (loaded != null) {
                files[file] = loaded
            }
            return loaded
        }
    }
}
