/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.diagnostics

import org.apache.maven.artifact.versioning.ComparableVersion
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.SchemaBundle
import org.jetbrains.amper.frontend.api.Trace
import org.jetbrains.amper.frontend.api.TraceableValue
import org.jetbrains.amper.frontend.api.asTraceableValue
import org.jetbrains.amper.frontend.asBuildProblemSource
import org.jetbrains.amper.frontend.ktorSettings
import org.jetbrains.amper.frontend.schema.KotlinVersion
import org.jetbrains.amper.frontend.types.generated.*
import org.jetbrains.amper.problems.reporting.BuildProblem
import org.jetbrains.amper.problems.reporting.BuildProblemSource
import org.jetbrains.amper.problems.reporting.BuildProblemType
import org.jetbrains.amper.problems.reporting.DiagnosticId
import org.jetbrains.amper.problems.reporting.Level
import org.jetbrains.amper.problems.reporting.ProblemReporter
import org.jetbrains.amper.problems.reporting.singleOrMultiBuildProblemSource

// Even though the Ktor OpenAPI generation support was introduced in 3.3.0, the io.ktor:ktor-server-routing-openapi
// runtime artifact first appeared in Ktor 3.4.0, so we are a bit more aggressive here.
private val minKtorVersionForOpenApi = ComparableVersion("3.4.0")

object KtorOpenApiSupportDiagnosticFactory : AomSingleModuleDiagnosticFactory {

    override fun analyze(module: AmperModule, problemReporter: ProblemReporter) {
        val ktorSettings = module.ktorSettings
        if (!ktorSettings.openApi.enabled) {
            return
        }

        // The Kotlin version is platform-agnostic, so any production fragment gives the module's version
        val kotlinSettings = module.fragments.first { !it.isTest }.settings.kotlin
        if (!kotlinSettings.version.supportsKtorOpenApiCompilerPlugin()) {
            problemReporter.reportMessage(
                KotlinVersionDoesNotSupportKtorOpenApi(
                    openApiEnabledTrace = ktorSettings.openApi.enabledDelegate.trace,
                    actualKotlinVersion = kotlinSettings.versionDelegate.asTraceableValue(),
                )
            )
        }

        if (ComparableVersion(ktorSettings.version) < minKtorVersionForOpenApi) {
            problemReporter.reportMessage(
                KtorVersionDoesNotSupportOpenApi(
                    openApiEnabledTrace = ktorSettings.openApi.enabledDelegate.trace,
                    actualKtorVersion = ktorSettings.versionDelegate.asTraceableValue(),
                )
            )
        }
    }
}

class KotlinVersionDoesNotSupportKtorOpenApi(
    val openApiEnabledTrace: Trace,
    val actualKotlinVersion: TraceableValue<KotlinVersion>,
) : BuildProblem {

    override val diagnosticId: DiagnosticId = FrontendDiagnosticId.KotlinVersionDoesNotSupportKtorOpenApi
    override val message = SchemaBundle.message(
        "kotlin.version.does.not.support.ktor.openapi",
        actualKotlinVersion.value.notation,
    )
    override val level: Level = Level.Error
    override val type: BuildProblemType = BuildProblemType.InconsistentConfiguration
    override val source: BuildProblemSource = singleOrMultiBuildProblemSource(
        openApiEnabledTrace.asBuildProblemSource(),
        actualKotlinVersion.asBuildProblemSource(),
        groupingMessage = message,
    )
}

class KtorVersionDoesNotSupportOpenApi(
    val openApiEnabledTrace: Trace,
    val actualKtorVersion: TraceableValue<String>,
) : BuildProblem {

    override val diagnosticId: DiagnosticId = FrontendDiagnosticId.KtorVersionDoesNotSupportOpenApi
    override val message = SchemaBundle.message(
        "ktor.version.does.not.support.openapi",
        actualKtorVersion.value,
    )
    override val level: Level = Level.Error
    override val type: BuildProblemType = BuildProblemType.InconsistentConfiguration
    override val source: BuildProblemSource = singleOrMultiBuildProblemSource(
        openApiEnabledTrace.asBuildProblemSource(),
        actualKtorVersion.asBuildProblemSource(),
        groupingMessage = message,
    )
}
