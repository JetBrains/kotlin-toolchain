/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend

import org.jetbrains.amper.core.UsedInIdePlugin
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Provides the content of project files by their [Path]s.
 *
 * The frontend uses this interface as the source of the file content when reading the project model.
 * Hosts that keep the content of the files in memory — for example, IntelliJ, where an open document may contain
 * changes that are not yet saved to disk — can provide their own implementation to return the up-to-date content
 * instead of the on-disk one.
 */
@UsedInIdePlugin
fun interface FileContentProvider {

    /**
     * Returns the content of the file at the given [path], or `null` if the file doesn't exist or can't be read.
     */
    fun getContent(path: Path): String?

    companion object {

        /**
         * A [FileContentProvider] that reads the content from the local file system.
         */
        val FromDisk: FileContentProvider = FileContentProvider { path -> path.readContentOrNull() }
    }
}

/**
 * The content of this file read from the local file system, or `null` if it is not a regular file, or can't be read,
 * e.g., because of missing permissions.
 */
// This is the implementation that the frontend delegates reading from the disk to: reading here is the point.
@Suppress("USE_FILE_CONTENT_PROVIDER")
private fun Path.readContentOrNull(): String? {
    if (!isRegularFile()) return null
    return try {
        readText()
    } catch (_: IOException) {
        // The file may have disappeared since the existence check, or the process may have no permission to read it.
        null
    }
}
