/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend

import com.intellij.openapi.editor.Document
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileSystemItem
import org.jetbrains.amper.frontend.api.BuiltinCatalogTrace
import org.jetbrains.amper.frontend.api.DefaultTrace
import org.jetbrains.amper.frontend.api.DerivedValueTrace
import org.jetbrains.amper.frontend.api.FileTrace
import org.jetbrains.amper.frontend.api.FileWithRangesTrace
import org.jetbrains.amper.frontend.api.PsiTrace
import org.jetbrains.amper.frontend.api.SchemaValueDelegate
import org.jetbrains.amper.frontend.api.Trace
import org.jetbrains.amper.frontend.api.Traceable
import org.jetbrains.amper.frontend.messages.getOriginalFilePath
import org.jetbrains.amper.problems.reporting.BuildProblemImpl
import org.jetbrains.amper.problems.reporting.BuildProblemSource
import org.jetbrains.amper.problems.reporting.BuildProblemType
import org.jetbrains.amper.problems.reporting.DiagnosticId
import org.jetbrains.amper.problems.reporting.FileBuildProblemSource
import org.jetbrains.amper.problems.reporting.FileOnlyBuildProblemSource
import org.jetbrains.amper.problems.reporting.FileWithOffsetsBuildProblemSource
import org.jetbrains.amper.problems.reporting.GlobalBuildProblemSource
import org.jetbrains.amper.problems.reporting.Level
import org.jetbrains.amper.problems.reporting.LineAndColumn
import org.jetbrains.amper.problems.reporting.LineAndColumnRange
import org.jetbrains.amper.problems.reporting.MessageBundle
import org.jetbrains.amper.problems.reporting.NonIdealDiagnostic
import org.jetbrains.amper.problems.reporting.ProblemReporter

object SchemaBundle : MessageBundle("messages.SchemaBundle")

fun ProblemReporter.reportBundleError(
    source: BuildProblemSource,
    diagnosticId: DiagnosticId,
    messageKey: String,
    vararg arguments: Any?,
    bundle: MessageBundle = SchemaBundle,
    level: Level = Level.Error,
    problemType: BuildProblemType = BuildProblemType.Generic,
) {
    reportMessage(
        BuildProblemImpl(
            diagnosticId = diagnosticId,
            source = source,
            message = bundle.message(messageKey, *arguments),
            level = level,
            type = problemType,
        )
    )
}

@JvmName("reportBundleErrorWithContext")
context(reporter: ProblemReporter)
fun reportBundleError(
    source: BuildProblemSource,
    diagnosticId: DiagnosticId,
    messageKey: String,
    vararg arguments: Any?,
    bundle: MessageBundle = SchemaBundle,
    level: Level = Level.Error,
    problemType: BuildProblemType = BuildProblemType.Generic,
) {
    reporter.reportBundleError(
        source = source,
        diagnosticId = diagnosticId,
        messageKey = messageKey,
        arguments = arguments,
        bundle = bundle,
        level = level,
        problemType = problemType,
    )
}

fun Traceable.asBuildProblemSource(): BuildProblemSource = trace.asBuildProblemSource()

fun Traceable.asFileBuildProblemSource(): FileBuildProblemSource = trace.asFileBuildProblemSource()

fun Traceable.asFileBuildProblemSourceOrNull(): FileBuildProblemSource? = trace.asFileBuildProblemSourceOrNull()

fun SchemaValueDelegate<*>.keyValueAsBuildProblemSource(): BuildProblemSource = keyValueTrace.asBuildProblemSource()

@OptIn(NonIdealDiagnostic::class)
fun Trace.asBuildProblemSource(): BuildProblemSource = asFileBuildProblemSourceOrNull() ?: GlobalBuildProblemSource

fun Trace.asFileBuildProblemSource(): FileBuildProblemSource =
    asFileBuildProblemSourceOrNull() ?: error("Can't get the file location from trace $this")

@Suppress("DEPRECATION")
fun Trace.asFileBuildProblemSourceOrNull(): FileBuildProblemSource? = when (this) {
    is FileWithRangesTrace -> FileWithOffsetsBuildProblemSource(file, offsetRange)
    is FileTrace -> FileOnlyBuildProblemSource(file)
    is DefaultTrace -> null
    is BuiltinCatalogTrace -> version.trace.asFileBuildProblemSourceOrNull()
    is DerivedValueTrace -> definitionTrace.asFileBuildProblemSourceOrNull() ?: sourceValue.trace.asFileBuildProblemSourceOrNull()
}

/**
 * Transforms the [PsiElement] into a [FileBuildProblemSource]:
 * - file system-like elements produce a file-only source,
 * - other elements produce a source with the range of character offsets inside the file.
 *
 * @param rangeInElement an offset range that pinpoints the location more precisely than the whole element,
 *   see [PsiTrace.rangeInElement]
 */
fun PsiElement.asBuildProblemSource(rangeInElement: IntRange? = null): FileBuildProblemSource {
    if (this is PsiFileSystemItem) {
        require(rangeInElement == null) { "Range in element is unexpected for the file system item $this" }
        return FileOnlyBuildProblemSource(getOriginalFilePath())
    }
    val startOffset = textRange.startOffset
    val range = if (rangeInElement == null) {
        IntRange(startOffset, textRange.endOffset)
    } else {
        IntRange(startOffset + rangeInElement.first, startOffset + rangeInElement.last)
    }
    return FileWithOffsetsBuildProblemSource(getOriginalFilePath(), range)
}

fun getLineAndColumnRangeInDocument(document: Document?, range: IntRange): LineAndColumnRange {
    return LineAndColumnRange(
        offsetToLineAndColumn(document, range.first),
        offsetToLineAndColumn(document, range.last),
    )
}

private fun offsetToLineAndColumn(
    document: Document?,
    offset: Int
): LineAndColumn {
    if (document == null || document.textLength == 0) {
        return LineAndColumn(-1, offset)
    }

    val lineNumber = document.getLineNumber(offset)
    val lineStartOffset = document.getLineStartOffset(lineNumber)
    val column = offset - lineStartOffset

    return LineAndColumn(
        lineNumber + 1,
        column + 1,
    )
}
