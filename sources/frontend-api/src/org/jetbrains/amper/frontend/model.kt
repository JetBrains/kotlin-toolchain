/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend

import java.nio.file.Path

/**
 * The Kotlin project model.
 */
interface Model {
    /**
     * The path to the root directory of this project.
     *
     * This is the directory containing the `project.yaml` (or `module.yaml` file for single-module projects).
     */
    val projectRoot: Path

    /**
     * The modules declared in this project.
     */
    val modules: List<AmperModule>

    /**
     * The module files that are too broken to even create an [AmperModule] instance.
     *
     * If not empty, the corresponding errors have been reported via the
     * [ProblemReporter][org.jetbrains.amper.problems.reporting.ProblemReporter] passed when creating this [Model].
     */
    val unreadableModuleFiles: Set<Path>

    /**
     * All amper plugins *registered* in this project.
     * May contain invalid plugins.
     */
    val amperPlugins: List<AmperPlugin>

    /**
     * @return a module with the given [AmperModule.userReadableName] or `null` if no such module exists.
     */
    fun getModuleByNameOrNull(name: String): AmperModule?
}
