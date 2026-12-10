/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.diagnostics

import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.SchemaBundle
import org.jetbrains.amper.frontend.api.Trace
import org.jetbrains.amper.frontend.api.isSetInTemplate
import org.jetbrains.amper.frontend.asBuildProblemSource
import org.jetbrains.amper.frontend.ktorSettings
import org.jetbrains.amper.frontend.types.generated.*
import org.jetbrains.amper.problems.reporting.BuildProblem
import org.jetbrains.amper.problems.reporting.BuildProblemSource
import org.jetbrains.amper.problems.reporting.BuildProblemType
import org.jetbrains.amper.problems.reporting.DiagnosticId
import org.jetbrains.amper.problems.reporting.Level
import org.jetbrains.amper.problems.reporting.ProblemReporter
import org.jetbrains.amper.problems.reporting.singleOrMultiBuildProblemSource

object KtorOpenApiWithDisabledKtorFactory : AomSingleModuleDiagnosticFactory {

    override fun analyze(module: AmperModule, problemReporter: ProblemReporter) {
        val ktorSettings = module.ktorSettings
        val openApiEnabledProp = ktorSettings.openApi.enabledDelegate

        // We don't report this if OpenAPI generation is enabled in a template, because it is quite common to
        // configure this generally in a common template, and apply it to all modules
        if (ktorSettings.openApi.enabled && !ktorSettings.enabled && !openApiEnabledProp.isSetInTemplate) {
            problemReporter.reportMessage(
                KtorOpenApiWithDisabledKtor(
                    openApiEnabledTrace = openApiEnabledProp.trace,
                    ktorDisabledTrace = ktorSettings.enabledDelegate.trace,
                )
            )
        }
    }
}

class KtorOpenApiWithDisabledKtor(
    val openApiEnabledTrace: Trace,
    val ktorDisabledTrace: Trace,
) : BuildProblem {

    override val diagnosticId: DiagnosticId = FrontendDiagnosticId.KtorOpenApiWithDisabledKtor
    override val message = SchemaBundle.message("ktor.openapi.with.disabled.ktor")
    override val level: Level = Level.Warning
    override val type: BuildProblemType = BuildProblemType.InconsistentConfiguration
    override val source: BuildProblemSource = singleOrMultiBuildProblemSource(
        openApiEnabledTrace.asBuildProblemSource(),
        ktorDisabledTrace.asBuildProblemSource(),
        groupingMessage = SchemaBundle.message("ktor.openapi.with.disabled.ktor.grouping"),
    )
}
