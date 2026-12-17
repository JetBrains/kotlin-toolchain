/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.diagnostics

import org.jetbrains.amper.frontend.SchemaBundle
import org.jetbrains.amper.frontend.api.Trace
import org.jetbrains.amper.frontend.asFileBuildProblemSourceOrNull
import org.jetbrains.amper.frontend.contexts.MinimalModule
import org.jetbrains.amper.frontend.diagnostics.helpers.visitMapProperties
import org.jetbrains.amper.frontend.schema.KspSettings
import org.jetbrains.amper.frontend.tree.StringNode
import org.jetbrains.amper.frontend.tree.TreeNode
import org.jetbrains.amper.problems.reporting.BuildProblem
import org.jetbrains.amper.problems.reporting.BuildProblemType
import org.jetbrains.amper.problems.reporting.DiagnosticId
import org.jetbrains.amper.problems.reporting.FileBuildProblemSource
import org.jetbrains.amper.problems.reporting.Level
import org.jetbrains.amper.problems.reporting.ProblemReporter

/**
 * Reports KSP processor option names and values that contain characters the KSP CLI cannot accept as arguments.
 */
object KspProcessorOptionsDiagnosticsFactory : TreeDiagnosticFactory {

    private data class ForbiddenCharacter(val character: Char, val messageKey: String)

    /**
     * The KSP CLI splits list arguments with the OS path separator, which is `:` on macOS and Linux,
     * and `;` on Windows (https://github.com/google/ksp/issues/3363), so these characters can't be used
     * in processor option names or values.
     */
    private val forbiddenCharacters = listOf(
        ForbiddenCharacter(':', "ksp.processor.option.contains.colon"),
        ForbiddenCharacter(';', "ksp.processor.option.contains.semicolon"),
    )

    override fun analyze(root: TreeNode, minimalModule: MinimalModule, problemReporter: ProblemReporter) {
        val reportedPlaces = mutableSetOf<Pair<Trace, Char>>()
        root.visitMapProperties(KspSettings::processorOptions) { options ->
            context(problemReporter) {
                for (option in options.children) {
                    checkOptionString(option.key, option.keyTrace, partName = "name", reportedPlaces)
                    val valueNode = option.value
                    if (valueNode is StringNode) {
                        checkOptionString(valueNode.value, valueNode.trace, partName = "value", reportedPlaces)
                    }
                }
            }
        }
    }

    context(problemReporter: ProblemReporter)
    private fun checkOptionString(
        optionString: String,
        trace: Trace,
        partName: String,
        reportedPlaces: MutableSet<Pair<Trace, Char>>,
    ) {
        for ((character, messageKey) in forbiddenCharacters) {
            if (character in optionString && reportedPlaces.add(trace to character)) {
                val source = trace.asFileBuildProblemSourceOrNull() ?: return
                problemReporter.reportMessage(InvalidKspProcessorOption(source, messageKey, partName, optionString))
            }
        }
    }
}

class InvalidKspProcessorOption(
    override val source: FileBuildProblemSource,
    messageKey: String,
    partName: String,
    private val optionNameOrValue: String,
) : BuildProblem {
    override val level: Level = Level.Error
    override val type: BuildProblemType = BuildProblemType.Generic
    override val diagnosticId: DiagnosticId = FrontendDiagnosticId.InvalidKspProcessorOption
    override val message = SchemaBundle.message(messageKey, partName, optionNameOrValue)
}
