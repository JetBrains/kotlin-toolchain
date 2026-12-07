/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend

import com.intellij.openapi.project.Project
import org.jetbrains.amper.core.UsedInIdePlugin
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Provides the content of project files by their [Path]s.
 *
 * The frontend uses this interface as the source of the file content when reading the project model: the parsing
 * backends construct the files to parse in place from this content, without going through the IntelliJ virtual file
 * system (KTC-6106). Hosts that keep the content of the files in memory — for example, IntelliJ, where an open
 * document may contain changes that are not yet saved to disk — can provide their own implementation to return the
 * up-to-date content instead of the on-disk one.
 */
@UsedInIdePlugin
fun interface FileContentProvider {

    /**
     * Returns the content of the file at the given [path], or `null` if the file doesn't exist or can't be read.
     */
    fun getContent(path: Path): String?

    /**
     * The IntelliJ [Project] used by the PSI-based parsing backend to create the files to parse, or `null` when the
     * host doesn't have its own project — a mock project is created in that case.
     *
     * Hosts that run inside IntelliJ must return their own project, one per open project: creating the mock project
     * replaces the current IntelliJ application, which would break the IDE. Note that a SAM lambda (like
     * [FromDisk]) always returns the default `null`, so such hosts implement this interface with an object
     * expression instead.
     *
     * This is a temporary API: it will be removed when the parsing backends no longer need the IntelliJ project
     * machinery (KTC-6106). Mark overriding declarations with the same annotation: Kotlin requires it when
     * overriding a deprecated member.
     */
    @Deprecated(
        "Temporary API: it will be removed when the frontend parsing no longer needs the IntelliJ project " +
                "machinery (KTC-6106)",
    )
    @UsedInIdePlugin
    val parsingProject: Project?
        get() = null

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
