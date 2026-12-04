/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.project

import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.visitFileTree

internal const val kotlinProjectFileName = "project.yaml"
internal const val kotlinModuleFileName = "module.yaml"

/**
 * The child file with the given [name] in this directory, or `null` if there is no such child.
 */
internal fun Path.findChildFile(name: String): Path? {
    if (!isDirectory()) return null
    return resolve(name).takeIf { it.isRegularFile() }
}

/**
 * Returns the list of descendants of this directory matching the given [predicate].
 *
 * [maxDepth] is the maximum number of directory levels to visit, starting from `0` at this directory.
 *
 * The parts of the tree that can't be read, e.g., because of missing permissions, or because of symlink loops
 * when links are followed, are skipped instead of failing the whole walk.
 */
internal fun Path.filterDescendants(
    maxDepth: Int = Int.MAX_VALUE,
    followLinks: Boolean = false,
    predicate: (Path) -> Boolean,
): List<Path> {
    if (!isDirectory()) return emptyList()
    val matchingDescendants = mutableListOf<Path>()
    visitFileTree(maxDepth = maxDepth, followLinks = followLinks) {
        onPreVisitDirectory { dir, _ ->
            if (predicate(dir)) matchingDescendants.add(dir)
            FileVisitResult.CONTINUE
        }

        onVisitFile { file, _ ->
            if (predicate(file)) matchingDescendants.add(file)
            FileVisitResult.CONTINUE
        }

        // Skip the entries that can't be visited, e.g., because of missing permissions, or because of symlink loops
        // when links are followed, instead of failing the whole walk. The default implementation rethrows the exception.
        onVisitFileFailed { _, _ -> FileVisitResult.CONTINUE }

        // The default implementation rethrows the exception that happened while iterating the directory,
        // e.g., when the permission to list its entries is revoked mid-walk. Skipping the rest of that directory
        // instead of failing the whole walk is the intended behavior here.
        onPostVisitDirectory { _, _ -> FileVisitResult.CONTINUE }
    }
    return matchingDescendants
}

/**
 * The canonical version of this path, or `null` if the path doesn't exist.
 */
internal fun Path.canonicalPathOrNull(): Path? = try {
    toRealPath()
} catch (_: IOException) {
    null
}
