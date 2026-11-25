/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.helpers

import com.intellij.psi.PsiFile
import org.jetbrains.amper.problems.reporting.BuildProblem
import org.jetbrains.amper.problems.reporting.FileBuildProblemSource
import org.jetbrains.amper.problems.reporting.FileWithRangeBuildProblemSource
import org.jetbrains.amper.problems.reporting.MultipleLocationsBuildProblemSource
import org.jetbrains.amper.problems.reporting.Position
import org.jetbrains.amper.stdlib.collections.forEachEndAware
import java.nio.file.Path

private const val DIAGNOSTIC_START_LB = "<!"
private const val DIAGNOSTIC_START_RB = "!>"
private const val DIAGNOSTIC_END = "<!>"

// escaped constants to include them literally in the regex
private val R_DIAG_START_LB = Regex.escape(DIAGNOSTIC_START_LB)
private val R_DIAG_START_RB = Regex.escape(DIAGNOSTIC_START_RB)
private val R_DIAG_END = Regex.escape(DIAGNOSTIC_END)

private val DIAGNOSTIC_REGEX = """$R_DIAG_END|$R_DIAG_START_LB(.*?)$R_DIAG_START_RB"""
    .toRegex(RegexOption.DOT_MATCHES_ALL)

// The transformation is serialized, because it modifies PSI documents, which is not safe to do concurrently:
// module files with annotations may be read from several threads at the same time, and the IntelliJ command
// processor is not prepared for concurrent document writes.
// TODO: Can be removed when we use a different parser that doesn't operate on PSI files.
private val removeDiagnosticAnnotationsLock = Any()

fun PsiFile.removeDiagnosticAnnotations(): PsiFile = synchronized(removeDiagnosticAnnotationsLock) {
    val newFile = copy() as PsiFile
    val newText = newFile.text.removeDiagnosticAnnotations()
    val document = newFile.viewProvider.document
    document.setText(newText)
    newFile
}

private fun String.removeDiagnosticAnnotations(): String {
    return replace(DIAGNOSTIC_REGEX, "")
}

fun annotateTextWithDiagnostics(
    origin: Path,
    intoText: String,
    diagnostics: List<BuildProblem>,
    sanitizeDiagnostic: (String) -> String
): String {
    val locationToDiagnosticMap = buildList {
        diagnostics.forEach { diagnostic ->
            when (val source = diagnostic.source) {
                is MultipleLocationsBuildProblemSource -> source.sources.forEach { add(it to diagnostic) }
                else -> add(source to diagnostic)
            }
        }
    }

    val [diagnosticsWithRangesUntyped, diagnosticsWithoutRanges] = locationToDiagnosticMap.partition { [source] ->
        source is FileWithRangeBuildProblemSource
    }
    @Suppress("UNCHECKED_CAST") // we just checked this
    val diagnosticsWithRanges = diagnosticsWithRangesUntyped as List<Pair<FileWithRangeBuildProblemSource, BuildProblem>>

    val diagnosticsInOriginFile = diagnosticsWithoutRanges
        .filter { [source] -> source is FileBuildProblemSource && source.file == origin }
        .map { it.second }
    return buildString {
        appendFileDiagnostics(diagnosticsInOriginFile, sanitizeDiagnostic)
        appendFileTextDecoratedWithDiagnostics(origin, intoText, diagnosticsWithRanges, sanitizeDiagnostic)
    }
}

private fun StringBuilder.appendFileDiagnostics(
    diagnostics: List<BuildProblem>,
    sanitizeDiagnostic: (String) -> String,
) {
    val sortedDiagnostics = diagnostics.sortedWith(
        compareByDescending<BuildProblem> { it.level }
            .then(compareBy { it.message })
    )

    sortedDiagnostics.forEachEndAware { isLast, diagnostic ->
        append(DIAGNOSTIC_START_LB)
        append(diagnostic.renderWithSanitization(sanitizeDiagnostic))
        append(DIAGNOSTIC_START_RB)
        append(DIAGNOSTIC_END)
        if (!isLast) {
            appendLine()
        }
    }
}

private fun BuildProblem.renderWithSanitization(sanitizeDiagnostic: (String) -> String): String =
    sanitizeDiagnostic("[$level] $message".replace("\n", " "))

private data class DiagnosticPoint(val position: Position, val isStart: Boolean, val problem: BuildProblem)

private fun StringBuilder.appendFileTextDecoratedWithDiagnostics(
    origin: Path,
    clearedText: String,
    diagnostics: List<Pair<FileWithRangeBuildProblemSource, BuildProblem>>,
    sanitizeDiagnostic: (String) -> String,
) {
    val diagnosticPoints: List<DiagnosticPoint> = diagnostics
        .filter { [source] -> source.file == origin }
        .sortedWith(
            compareBy<Pair<FileWithRangeBuildProblemSource, BuildProblem>> { it.first.range.start }
                .thenBy { it.first.range.end }
                .thenBy { it.second.message }
        )
        .flatMap { [source, diagnostic] ->
            listOf(
                DiagnosticPoint(source.range.start, true, diagnostic),
                DiagnosticPoint(source.range.end, false, diagnostic),
            )
        }
        // A stable sort, so that the order above is kept for the points at the same position
        .sortedBy { it.position }

    val lines = clearedText.lines().map { StringBuilder(it) }
    // The points are inserted one-by-one starting from the end of the text,
    // so the insertions don't shift the positions of the points that are not inserted yet (e.g. in the same line)
    for (point in diagnosticPoints.asReversed()) {
        val marker = if (point.isStart) {
            DIAGNOSTIC_START_LB + point.problem.renderWithSanitization(sanitizeDiagnostic) + DIAGNOSTIC_START_RB
        } else {
            DIAGNOSTIC_END
        }
        lines[point.position.line].insert(point.position.column, marker)
    }
    lines.joinTo(this, "\n")
}
