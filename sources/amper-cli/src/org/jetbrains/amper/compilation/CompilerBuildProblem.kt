/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.compilation

import kotlinx.serialization.Serializable
import org.jetbrains.amper.problems.reporting.BuildProblem
import org.jetbrains.amper.problems.reporting.BuildProblemSource
import org.jetbrains.amper.problems.reporting.BuildProblemType
import org.jetbrains.amper.problems.reporting.DiagnosticId
import org.jetbrains.amper.problems.reporting.FileBuildProblemSource
import org.jetbrains.amper.problems.reporting.FileWithRangeBuildProblemSource
import org.jetbrains.amper.problems.reporting.GlobalBuildProblemSource
import org.jetbrains.amper.problems.reporting.Level
import org.jetbrains.amper.problems.reporting.NonIdealDiagnostic
import org.jetbrains.amper.problems.reporting.Position
import org.jetbrains.amper.problems.reporting.SourceRange
import org.jetbrains.amper.serialization.paths.SerializablePath
import org.jetbrains.annotations.Nls

object CompilerBuildProblemId : DiagnosticId

@Serializable
sealed interface CompilerBuildProblem : BuildProblem {
    val moduleName: String

    override val diagnosticId: DiagnosticId
        get() = CompilerBuildProblemId
    override val type: BuildProblemType
        get() = BuildProblemType.Generic
}

@NonIdealDiagnostic
@Serializable
data class GlobalCompilerBuildProblem(
    override val moduleName: String,
    override val message: @Nls String,
    override val level: Level,
) : CompilerBuildProblem {
    override val source: BuildProblemSource = GlobalBuildProblemSource
}

@Serializable
data class FileOnlyCompilerBuildProblem(
    override val moduleName: String,
    override val message: @Nls String,
    override val level: Level,
    override val source: CompilerBuildProblemFileOnlySource,
): CompilerBuildProblem

@Serializable
data class FileCompilerBuildProblem(
    override val moduleName: String,
    override val message: @Nls String,
    override val level: Level,
    override val source: CompilerBuildProblemSource,
): CompilerBuildProblem

@Serializable
data class CompilerBuildProblemFileOnlySource(
    override val file: SerializablePath,
) : FileBuildProblemSource

/**
 * A location in source code associated with a compiler message
 * (mirrors [org.jetbrains.kotlin.buildtools.api.CompilerMessageRenderer.SourceLocation]).
 *
 * @property file the file path
 * @property line the 1-based start line number
 * @property column the 1-based start column number
 * @property lineEnd the 1-based end line number, or `-1` if not applicable
 * @property columnEnd the 1-based end column number, or `-1` if not applicable
 */
@Serializable
data class CompilerBuildProblemSource(
    override val file: SerializablePath,
    val line: Int,
    val column: Int,
    val lineEnd: Int,
    val columnEnd: Int,
) : FileWithRangeBuildProblemSource {
    /**
     * The [line], [column], [lineEnd], and [columnEnd] are 1-based, as reported by the compiler,
     * and `-1` if not applicable. Here they are converted to the unified 0-based [SourceRange].
     */
    override val range: SourceRange
        get() {
            val start = Position(line - 1, column - 1)
            // An unknown end is treated as the same as the start
            val end = if (lineEnd < 0 || columnEnd < 0) start else Position(lineEnd - 1, columnEnd - 1)
            return SourceRange(start, end)
        }
}
