/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.aomBuilder

import org.jetbrains.amper.frontend.AmperModuleFileSource
import org.jetbrains.amper.frontend.VersionCatalog
import org.jetbrains.amper.frontend.api.TraceablePath
import org.jetbrains.amper.frontend.api.asTrace
import org.jetbrains.amper.frontend.contexts.PathCtx
import org.jetbrains.amper.frontend.diagnostics.UnresolvedTemplate
import org.jetbrains.amper.frontend.schema.Module
import org.jetbrains.amper.frontend.tree.MappingNode
import org.jetbrains.amper.frontend.tree.RefinedMappingNode
import org.jetbrains.amper.frontend.tree.TreeRefiner
import org.jetbrains.amper.problems.reporting.ProblemReporter
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.name

/**
 * A [PathCtx] for this file. The context trace points to the file as a whole.
 */
internal fun Path.asPathCtx(): PathCtx = PathCtx(this, asTrace())

internal class ModuleBuildCtx(
    val moduleFile: Path,
    val mergedTree: MappingNode,
    val refiner: TreeRefiner,
    val catalog: VersionCatalog,
    val pluginsTree: RefinedMappingNode,

    /**
     * Module which has settings that do not contain any platform, test, etc. contexts.
     */
    val moduleCtxModule: Module,
    val module: DefaultModule,
)

/**
 * Builds the [DefaultModule] for the given module schema [Module].
 */
context(problemReporter: ProblemReporter)
internal fun Module.buildDefaultModule(
    moduleFile: Path,
    catalog: VersionCatalog,
): DefaultModule = DefaultModule(
    userReadableName = moduleFile.parent.name,
    aliases = aliases.orEmpty().entries.associate { alias ->
        alias.key.value to alias.value.map { platform -> platform.value }.toSet()
    },
    source = AmperModuleFileSource(moduleFile),
    usedCatalog = catalog,
    usedTemplates = apply?.mapNotNull { readTemplateFromPath(moduleFile, it) }.orEmpty(),
    parts = @Suppress("DEPRECATION") convertModuleParts(),
    mavenResolveRepositories = readResolveRepositories(),
    mavenPublishRepositories = readPublishRepositories(),
    commonModuleNode = this,
)

/**
 * TODO: A better solution would be to allow marking Paths in the tree as "should exist" and provide a general
 *   diagnostic allowing to check that during the tree analysis. This diagnostic, however, should have its message
 *   customizable.
 */
context(problemReporter: ProblemReporter)
private fun readTemplateFromPath(
    moduleFile: Path,
    templatePath: TraceablePath,
): Path? {
    if (!templatePath.value.isRegularFile()) {
        problemReporter.reportMessage(
            UnresolvedTemplate(
                templatePath = templatePath,
                moduleDirectory = moduleFile.parent,
            )
        )
        return null
    }
    return templatePath.value
}
