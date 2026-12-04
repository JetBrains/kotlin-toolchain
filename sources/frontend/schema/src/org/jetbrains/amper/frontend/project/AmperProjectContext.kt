/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.project

import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.amper.core.UsedInIdePlugin
import org.jetbrains.amper.frontend.FileContentProvider
import org.jetbrains.amper.frontend.VersionCatalog
import org.jetbrains.amper.frontend.schema.MavenPlugin
import org.jetbrains.amper.problems.reporting.ProblemReporter
import java.nio.file.Path

/**
 * Contains information about the project as a whole.
 */
interface AmperProjectContext {

    /**
     * Provides the content of the project files by their paths.
     */
    val contentProvider: FileContentProvider

    /**
     * Project root path holder.
     */
    val projectRoot: AmperFrontendProjectRoot

    /**
     * The build directory of the project, containing project-specific outputs and caches.
     * It is usually located at `<projectRoot>/build`.
     */
    val projectBuildDir: Path

    /**
     * The version catalog of the project, usually located at `<projectRoot>/libs.versions.toml` or
     * `<projectRoot>/gradle/libs.versions.toml`.
     *
     * Null if the project doesn't have a version catalog file.
     */
    val projectVersionsCatalog: VersionCatalog?

    /**
     * The paths to all Amper module files that belong to this project.
     */
    val amperModuleFiles: List<Path>

    /**
     * External maven plugins that are declared for this project.
     */
    val externalMavenPlugins: List<MavenPlugin>

    /**
     * Local plugin module files of this project that are *applied* to the project itself.
     * Subset of [amperModuleFiles].
     */
    val enabledLocalAmperPluginModuleFiles: List<Path>

    companion object {
        /**
         * Finds an Amper project, starting at the given [start] directory or file, or returns null if no Amper project
         * is found.
         *
         * Conceptually, we first find the closest ancestor directory of [start] that contains a project file or a
         * module file. Then:
         * * If a project file is found, that's our root.
         * * If a module file is found, that's part of our project. In that case we check if a project file higher up
         * contains this module. If that's the case, then the project file defines the root. If not, then our module
         * file defines the root.
         * * If neither a project nor a module file are found, we don't have an Amper project and null is returned. The
         * caller is responsible for handling this situation as desired.
         *
         * The given [buildDir] will be used as a root directory for all build outputs of this project.
         * If null, the build directory defaults to `<projectRoot>/build`.
         *
         * The given [contentProvider] provides the content of the project files. If null, the content is read
         * from disk.
         */
        context(_: ProblemReporter)
        fun find(
            start: Path,
            buildDir: Path?,
            contentProvider: FileContentProvider = FileContentProvider.FromDisk,
        ): AmperProjectContext? = StandaloneAmperProjectContext.find(start, buildDir, contentProvider)

        /**
         * Finds an Amper project, starting at the given [start] directory or file, or returns null if no Amper project
         * is found.
         *
         * Conceptually, we first find the closest ancestor directory of [start] that contains a project file or a
         * module file. Then:
         * * If a project file is found, that's our root.
         * * If a module file is found, that's part of our project. In that case we check if a project file higher up
         * contains this module. If that's the case, then the project file defines the root. If not, then our module
         * file defines the root.
         * * If neither a project nor a module file are found, we don't have an Amper project and null is returned. The
         * caller is responsible for handling this situation as desired.
         *
         * The given [buildDir] will be used as a root directory for all build outputs of this project.
         * If null, the build directory defaults to `<projectRoot>/build`.
         *
         * The given [contentProvider] provides the content of the project files. If null, the content is read
         * from disk.
         */
        @UsedInIdePlugin
        context(_: ProblemReporter)
        fun find(
            start: VirtualFile,
            buildDir: Path?,
            contentProvider: FileContentProvider = FileContentProvider.FromDisk,
        ): AmperProjectContext? = find(start.toNioPath(), buildDir, contentProvider)

        /**
         * Creates an [AmperProjectContext] for the specified [rootDir] based on the contained project or module file.
         * If there is no project file nor module file in the given directory, null is returned and the caller is
         * responsible for handling this situation (only the caller knows whether this is a valid situation).
         *
         * The given [buildDir] will be used as a root directory for all build outputs of this project.
         * If null, the build directory defaults to `<projectRoot>/build`.
         *
         * The given [contentProvider] provides the content of the project files. If null, the content is read
         * from disk.
         */
        context(_: ProblemReporter)
        fun create(
            rootDir: Path,
            buildDir: Path?,
            contentProvider: FileContentProvider = FileContentProvider.FromDisk,
        ): AmperProjectContext? = StandaloneAmperProjectContext.create(rootDir, buildDir, contentProvider)
    }
}
