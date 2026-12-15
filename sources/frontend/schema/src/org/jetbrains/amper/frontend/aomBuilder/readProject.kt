/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.aomBuilder

import org.jetbrains.amper.frontend.FileContentProvider
import org.jetbrains.amper.frontend.contexts.EmptyContexts
import org.jetbrains.amper.frontend.project.AmperFrontendProjectRoot
import org.jetbrains.amper.frontend.schema.Project
import org.jetbrains.amper.frontend.tree.TreeRefiner
import org.jetbrains.amper.frontend.tree.completeTree
import org.jetbrains.amper.frontend.tree.instance
import org.jetbrains.amper.frontend.tree.reading.YamlDocumentsCache
import org.jetbrains.amper.frontend.tree.reading.readTree
import org.jetbrains.amper.frontend.types.generated.*
import org.jetbrains.amper.problems.reporting.ProblemReporter
import java.nio.file.Path

context(_: ProblemReporter, contentProvider: FileContentProvider, _: AmperFrontendProjectRoot)
internal fun readProject(
    projectFile: Path,
): Project {
    val projectTree = readTree(projectFile, DeclarationOfProject, yamlCache = YamlDocumentsCache())
    return TreeRefiner().refineTree(projectTree, EmptyContexts)
        .completeTree()?.instance<Project>()
        ?: error("No required values must be in the project schema!")
}
