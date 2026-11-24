/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.api

import com.intellij.openapi.editor.Document
import com.intellij.openapi.vfs.toNioPathOrNull
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileSystemItem
import org.jetbrains.amper.problems.reporting.LineAndColumn
import org.jetbrains.amper.problems.reporting.LineAndColumnRange
import java.nio.file.Path

/**
 * Creates a [FileTrace] that points to this [PsiElement]:
 * - file system-like elements produce a trace with the file path only,
 * - other elements produce a trace with the file path, the range of character offsets inside the file,
 *   and the corresponding line-column range.
 *
 * @param rangeInElement an offset range that pinpoints the location more precisely than the whole element,
 *   or `null` to use the range of the whole element.
 */
fun PsiElement.asTrace(rangeInElement: IntRange? = null): FileTrace = if (this is PsiFileSystemItem) {
    require(rangeInElement == null) { "Range in element is unexpected for the file system item $this" }
    FileTraceImpl(getOriginalFilePath())
} else {
    val startOffset = textRange.startOffset
    val offsetRange = if (rangeInElement == null) {
        IntRange(startOffset, textRange.endOffset)
    } else {
        IntRange(startOffset + rangeInElement.first, startOffset + rangeInElement.last)
    }
    FileWithRangesTraceImpl(
        file = getOriginalFilePath(),
        offsetRange = offsetRange,
        lineColumnRange = getLineColumnRangeInDocument(offsetRange),
    )
}

fun PsiElement.getOriginalFilePath(): Path = getOriginalFilePathOrNull() ?: error(NO_VIRTUAL_FILE_ERROR)

private fun PsiElement.getOriginalFilePathOrNull(): Path? = when (this) {
    is PsiFile -> originalFile.virtualFile?.toNioPathOrNull()
    is PsiDirectory -> virtualFile.toNioPathOrNull()
    else -> containingFile.getOriginalFilePathOrNull()
}

private const val NO_VIRTUAL_FILE_ERROR = "PSI element doesn't have real backing file"

private fun PsiElement.getLineColumnRangeInDocument(offsetRange: IntRange): LineAndColumnRange {
    val document = containingFile?.viewProvider?.document
    return LineAndColumnRange(
        offsetToLineAndColumn(document, offsetRange.first),
        offsetToLineAndColumn(document, offsetRange.last),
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