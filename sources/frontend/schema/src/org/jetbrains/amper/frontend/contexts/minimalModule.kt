/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.contexts

import org.jetbrains.amper.frontend.FileContentProvider
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.api.TraceableValue
import org.jetbrains.amper.frontend.api.isExplicitlySet
import org.jetbrains.amper.frontend.asBuildProblemSource
import org.jetbrains.amper.frontend.diagnostics.FrontendDiagnosticId
import org.jetbrains.amper.frontend.keyValueAsBuildProblemSource
import org.jetbrains.amper.frontend.leaves
import org.jetbrains.amper.frontend.project.AmperFrontendProjectRoot
import org.jetbrains.amper.frontend.reportBundleError
import org.jetbrains.amper.frontend.schema.ModuleProduct
import org.jetbrains.amper.frontend.schema.ProductType
import org.jetbrains.amper.frontend.tree.TreeDiagnosticId
import org.jetbrains.amper.frontend.tree.TreeRefiner
import org.jetbrains.amper.frontend.tree.completeTree
import org.jetbrains.amper.frontend.tree.instance
import org.jetbrains.amper.frontend.tree.reading.UnknownPropertiesParsingMode
import org.jetbrains.amper.frontend.tree.reading.YamlDocumentsCache
import org.jetbrains.amper.frontend.tree.reading.readTree
import org.jetbrains.amper.frontend.types.generated.*
import org.jetbrains.amper.problems.reporting.BuildProblemType
import org.jetbrains.amper.problems.reporting.CollectingProblemReporter
import org.jetbrains.amper.problems.reporting.ProblemReporter
import org.jetbrains.amper.problems.reporting.replayProblemsTo
import java.nio.file.Path

val MinimalModule.unwrapAliases get() = aliases?.mapValues { it.value.leaves }.orEmpty()

val defaultContextsInheritance by lazy {
    PlatformsInheritance() + MainTestInheritance + DefaultInheritance
}

context(problemReporter: ProblemReporter, _: FileContentProvider, _: AmperFrontendProjectRoot, _: YamlDocumentsCache)
internal fun tryReadMinimalModule(
    moduleFilePath: Path,
): MinimalModuleHolder? {
    val collectingReporter = CollectingProblemReporter()
    val minimalModule = context(collectingReporter) {
        val moduleTree = readTree(
            moduleFilePath,
            declaration = DeclarationOfMinimalModule,
            unknownPropertiesMode = UnknownPropertiesParsingMode.SkipSilently,
        )

        // When the file can't be parsed as YAML at all, the tree is empty, and the diagnostics derived
        // from it (like a missing `product:`) would only mislead: the real problem is already reported
        // by the tree reading above, so the module is treated as unreadable without any more diagnostics.
        if (collectingReporter.problems.none { it.diagnosticId == TreeDiagnosticId.MalformedYaml }) {
            TreeRefiner().refineTree(moduleTree, EmptyContexts).completeTree()?.instance<MinimalModule>()
        } else {
            null
        }
    }
    if (minimalModule == null) {
        // Replay errors to the original reporter if we couldn't even create the minimal module.
        // Otherwise, messages will be reported when reading the full module, so we should swallow them here.
        collectingReporter.replayProblemsTo(problemReporter)
        return null
    }

    val specifiedUnsupportedPlatforms = minimalModule.product.specifiedUnsupportedPlatforms
    specifiedUnsupportedPlatforms.forEach { unsupportedPlatform ->
        problemReporter.reportUnsupportedPlatform(unsupportedPlatform, minimalModule.product.type)
    }
    if (specifiedUnsupportedPlatforms.isNotEmpty()) {
        return null
    }

    @Suppress("DEPRECATION")
    if (minimalModule.product.type in setOf(ProductType.KMP_LIB, ProductType.LIB)
        && !minimalModule.product.platformsDelegate.isExplicitlySet
    ) {
        problemReporter.reportMissingExplicitPlatforms(minimalModule.product)
        return null
    }

    if (minimalModule.product.platforms.isEmpty()) {
        problemReporter.reportBundleError(
            source = minimalModule.product.platformsDelegate.asBuildProblemSource(),
            diagnosticId = FrontendDiagnosticId.ProductPlatformsShouldNotBeEmpty,
            messageKey = "product.platforms.should.not.be.empty",
        )
        return null
    }

    return MinimalModuleHolder(
        // We can cast here because we know that minimal module
        // properties should be used outside any context.
        module = minimalModule,
    )
}

private val ModuleProduct.specifiedUnsupportedPlatforms: List<TraceableValue<Platform>>
    get() = platforms.filter { it.value !in type.supportedPlatforms }

private fun ProblemReporter.reportUnsupportedPlatform(
    unsupportedPlatform: TraceableValue<Platform>,
    productType: ProductType,
) {
    reportBundleError(
        source = unsupportedPlatform.trace.asBuildProblemSource(),
        diagnosticId = FrontendDiagnosticId.ProductTypeDoesNotSupportPlatform,
        messageKey = "product.unsupported.platform",
        productType.schemaValue,
        unsupportedPlatform.value.pretty,
        productType.supportedPlatforms.map { "`${it.pretty}`" },
        problemType = BuildProblemType.InconsistentConfiguration,
    )
}

private fun ProblemReporter.reportMissingExplicitPlatforms(product: ModuleProduct) {
    reportBundleError(
        source = product.typeDelegate.keyValueAsBuildProblemSource(),
        diagnosticId = FrontendDiagnosticId.ProductTypeHasNoDefaultPlatforms,
        messageKey = "product.type.does.not.have.default.platforms",
        product.type.schemaValue,
    )
}

internal class MinimalModuleHolder(val module: MinimalModule) {
    val platformsInheritance by lazy {
        val aliases = module.aliases.orEmpty().mapValues { it.value.leaves }
        PlatformsInheritance(aliases)
    }
}