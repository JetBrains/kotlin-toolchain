/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.dr.resolver.diagnostics.reporters

import org.jetbrains.amper.core.UsedInIdePlugin
import org.jetbrains.amper.dependency.resolution.DependencyNode
import org.jetbrains.amper.dependency.resolution.Key
import org.jetbrains.amper.dependency.resolution.MavenDependencyNode
import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.UnsupportedCapabilities
import org.jetbrains.amper.dependency.resolution.diagnostics.Message
import org.jetbrains.amper.dependency.resolution.diagnostics.detailedMessage
import org.jetbrains.amper.dependency.resolution.group
import org.jetbrains.amper.dependency.resolution.kmpLibraryParents
import org.jetbrains.amper.dependency.resolution.module
import org.jetbrains.amper.dependency.resolution.version
import org.jetbrains.amper.frontend.api.BuiltinCatalogTrace
import org.jetbrains.amper.frontend.api.DefaultTrace
import org.jetbrains.amper.frontend.api.DerivedValueTrace
import org.jetbrains.amper.frontend.api.FileTrace
import org.jetbrains.amper.frontend.api.Traceable
import org.jetbrains.amper.frontend.api.TraceableVersion
import org.jetbrains.amper.frontend.asFileBuildProblemSourceOrNull
import org.jetbrains.amper.frontend.diagnostics.FrontendDiagnosticId
import org.jetbrains.amper.frontend.dr.resolver.DirectFragmentDependencyNode
import org.jetbrains.amper.frontend.dr.resolver.FrontendDrBundle
import org.jetbrains.amper.frontend.dr.resolver.diagnostics.DrDiagnosticsReporter
import org.jetbrains.amper.frontend.dr.resolver.diagnostics.DrReporterContext
import org.jetbrains.amper.frontend.dr.resolver.diagnostics.mapLevelToSeverity
import org.jetbrains.amper.frontend.dr.resolver.diagnostics.mapSeverityToLevel
import org.jetbrains.amper.frontend.dr.resolver.fragmentDependencies
import org.jetbrains.amper.frontend.messages.computeRange
import org.jetbrains.amper.problems.reporting.BuildProblem
import org.jetbrains.amper.problems.reporting.BuildProblemImpl
import org.jetbrains.amper.problems.reporting.BuildProblemType
import org.jetbrains.amper.problems.reporting.DiagnosticId
import org.jetbrains.amper.problems.reporting.FileBuildProblemSource
import org.jetbrains.amper.problems.reporting.FileWithRangesBuildProblemSource
import org.jetbrains.amper.problems.reporting.GlobalBuildProblemSource
import org.jetbrains.amper.problems.reporting.Level
import org.jetbrains.amper.problems.reporting.NonIdealDiagnostic
import org.jetbrains.amper.problems.reporting.ProblemReporter
import org.jetbrains.annotations.Nls
import java.nio.file.Path
import kotlin.io.path.name

object BasicDrDiagnosticsReporter : DrDiagnosticsReporter {
    override val level = Level.Error

    override fun reportBuildProblemsForNode(
        node: DependencyNode,
        problemReporter: ProblemReporter,
        level: Level,
        context: DrReporterContext,
    ) {
        val severity = level.mapLevelToSeverity()
        val importantMessages = node.messages.filter { it.severity >= severity && it.toString().isNotBlank() }

        if (importantMessages.isEmpty()) return

        if (node.fragmentDependencies.isEmpty()) {
            reportMessagesAsGlobal(importantMessages, problemReporter)
        } else {
            reportMessagesOnParentPsiNodes(node, importantMessages, problemReporter, context)
        }
    }

    @OptIn(NonIdealDiagnostic::class)
    private fun reportMessagesAsGlobal(importantMessages: List<Message>, problemReporter: ProblemReporter) {
        for (message in importantMessages) {
            val msgLevel = message.mapSeverityToLevel()
            val buildProblem = BuildProblemImpl(
                diagnosticId = FrontendDiagnosticId.DependencyResolutionProblem,
                source = GlobalBuildProblemSource,
                message = message.detailedMessage,
                level = msgLevel,
                type = BuildProblemType.Generic,
            )
            problemReporter.reportMessage(buildProblem)
        }
    }

    private fun reportMessagesOnParentPsiNodes(
        node: DependencyNode,
        importantMessages: List<Message>,
        problemReporter: ProblemReporter,
        context: DrReporterContext,
    ) {
        for (directDependency in node.fragmentDependencies) {
            // for every direct module dependency referencing this dependency node
            val dependencySource = directDependency.notation.coordinates.trace.asFileBuildProblemSourceOrNull()

            if (dependencySource != null) {
                val alreadyReported = context.cache.computeIfAbsent(alreadyReportedCacheKey) { mutableSetOf() }
                if (!alreadyReported.add(AlreadyReportedKey(node, dependencySource))) continue

                val isTransitive = node.isTransitiveFor(directDependency)
                for (message in importantMessages) {
                    val msgLevel = message.mapSeverityToLevel()
                    if (isTransitive) {
                        if (!message.reportTransitive) continue
                        // If the message is already reported on the direct dependency node,
                        // skip reporting it on the transitive node.
                        if (directDependency.dependencyNode.messages.any { it.id == message.id }) continue
                    }

                    val buildProblem = DependencyBuildProblem(
                        problematicDependency = node,
                        directFragmentDependency = directDependency,
                        errorMessage = message,
                        level = msgLevel,
                        source = dependencySource,
                        versionDefinition = findVersionDefinition(node, directDependency, dependencySource.file),
                    )
                    problemReporter.reportMessage(buildProblem)
                }
            }
        }
    }

    /**
     * Returns the definition of the version of the [node] if it is defined not in the same place
     * where the [directDependency] itself (e.g., the version comes from the settings).
     *
     * @param node Dependency node that represents the problematic dependency in the graph
     * @param directDependency Dependency node that references the [node] from the module file
     * @param dependencyFile the file where [directDependency] is declared
     */
    private fun findVersionDefinition(
        node: DependencyNode,
        directDependency: DirectFragmentDependencyNode,
        dependencyFile: Path,
    ): VersionDefinition? {
        if (node !is MavenDependencyNode) return null
        
        val resolvedVersion = directDependency.notation.coordinates.version?.findTraceableVersion()
            // Try to find resolvedVersion through version fields first.   
            ?: directDependency.notation.coordinates.findTraceableVersion() 
            ?: return null

        val versionTrace = resolvedVersion.trace

        if (versionTrace !is FileTrace) return null
        if (versionTrace == directDependency.notation.trace) return null

        if (resolvedVersion.value != node.dependency.version) return null

        val versionSource = versionTrace.asFileBuildProblemSourceOrNull() as? FileWithRangesBuildProblemSource
            ?: return null
        val relativePath = dependencyFile.relativePathToOrNull(versionSource.file)?.takeIf {
            dependencyFile != versionSource.file
        } ?: versionSource.file.name
        return VersionDefinition(versionSource, relativePath)
    }

    /**
     * A path from the parent directory of this file to the [toFile],
     * or null if the files are located on different roots (e.g., different drives on Windows).
     */
    private fun Path.relativePathToOrNull(toFile: Path): String? {
        val fromDirectory = parent ?: return null
        return try {
            fromDirectory.relativize(toFile).toString()
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun Traceable.findTraceableVersion(): TraceableVersion? {
        if (this is TraceableVersion) {
            return this
        }
        return when (val t = trace) {
            is DerivedValueTrace -> t.sourceValue.findTraceableVersion()
            is BuiltinCatalogTrace -> t.version
            is DefaultTrace -> null
            is FileTrace -> null
        }
    }

    private val alreadyReportedCacheKey =
        Key<MutableSet<AlreadyReportedKey>>("DependencyNode::alreadyReported")
}

private data class AlreadyReportedKey(
    val node: DependencyNode,
    val source: FileBuildProblemSource,
)

class DependencyBuildProblem(
    @field:UsedInIdePlugin
    val problematicDependency: DependencyNode,
    val directFragmentDependency: DirectFragmentDependencyNode,
    val errorMessage: Message,
    override val level: Level,
    override val source: FileBuildProblemSource,
    @field:UsedInIdePlugin
    val versionDefinition: VersionDefinition?,
) : BuildProblem {
    override val type: BuildProblemType = BuildProblemType.Generic

    override val diagnosticId: DiagnosticId = FrontendDiagnosticId.DependencyResolutionProblem

    override val message: @Nls String
        get() = buildString {
            if (!isTransitive) {
                append(errorMessage.detailedMessage)
            } else {
                append(
                    FrontendDrBundle.message(
                        messageKey = "dependency.problem.transitive",
                        directFragmentDependency.dependencyNode,
                        problematicDependency,
                        errorMessage.detailedMessage,
                    )
                )
            }
            val versionDefinitionMessage = getVersionDefinitionMessage()
            if (versionDefinitionMessage != null) {
                appendLine()
                appendLine()
                append(versionDefinitionMessage)
            }
            val exclusionHint = getExclusionHint()
            if (exclusionHint != null) {
                appendLine()
                appendLine()
                append(exclusionHint)
            }
        }

    val isTransitive: Boolean
        get() = problematicDependency.isTransitiveFor(directFragmentDependency)

    /**
     * A transitive dependency that can't be used at all might be not needed by the module,
     * then excluding it is a way to get rid of the problem.
     */
    private fun getExclusionHint(): @Nls String? {
        if (errorMessage.id != UnsupportedCapabilities.id || !isTransitive) return null
        val node = problematicDependency as? MavenDependencyNode ?: return null
        return FrontendDrBundle.message("dependency.problem.exclusion.hint", "${node.group}:${node.module}")
    }

    private fun getVersionDefinitionMessage(): @Nls String? {
        versionDefinition ?: return null
        val node = problematicDependency as? MavenDependencyNode ?: return null
        val range = versionDefinition.versionSource.computeRange()

        return FrontendDrBundle.message(
            "dependency.problem.version.definition",
            node.dependency.version,
            "${versionDefinition.relativePath}:${range.start.line}:${range.start.column}",
        )
    }
}

/**
 * Information about where the version of the dependency is defined.
 *
 * @param versionSource the location of the version definition
 * @param relativePath Relative path from the directory of the file containing the dependency to the file containing the version definition
 * @see BasicDrDiagnosticsReporter.findVersionDefinition
 */
data class VersionDefinition(val versionSource: FileWithRangesBuildProblemSource, val relativePath: String)

/**
 * A platform-specific module of a KMP library is the same library,
 * so it is transitive for the [fragmentDependency] only if the library is, see [kmpLibraryParents].
 */
internal fun DependencyNode.isTransitiveFor(fragmentDependency: DirectFragmentDependencyNode): Boolean =
    this != fragmentDependency
            && fragmentDependency !in parents
            && kmpLibraryParents.all { it.isTransitiveFor(fragmentDependency) }
