/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.api

import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.toNioPathOrNull
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileSystemItem
import org.jetbrains.amper.problems.reporting.Position
import org.jetbrains.amper.problems.reporting.SourceRange
import java.nio.file.Path

/**
 * Creates a [FileTrace] that points to this [PsiElement]:
 * - file system-like elements produce a trace with the file path only,
 * - other elements produce a trace with the file path and the [SourceRange] of the location inside the file.
 *
 * @param rangeInElement an offset range inside the element that pinpoints the location more precisely
 *   than the whole element, or `null` to use the range of the whole element.
 *   Its [IntRange.first] is inclusive, its [IntRange.last] is the exclusive end offset.
 */
fun PsiElement.asTrace(rangeInElement: IntRange? = null): FileTrace = if (this is PsiFileSystemItem) {
    require(rangeInElement == null) { "Range in element is unexpected for the file system item $this" }
    getOriginalFilePath().asTrace()
} else {
    val startOffset = textRange.startOffset
    val offsetRange = if (rangeInElement == null) {
        IntRange(startOffset, textRange.endOffset)
    } else {
        IntRange(startOffset + rangeInElement.first, startOffset + rangeInElement.last)
    }
    FileWithRangeTraceImpl(
        file = getOriginalFilePath(),
        range = getRangeInFile(offsetRange),
    )
}

fun PsiElement.getOriginalFilePath(): Path = getOriginalFilePathOrNull() ?: error(NO_VIRTUAL_FILE_ERROR)

/**
 * Marks this [PsiFile] that has no backing virtual file — e.g., one created in memory from text — as representing
 * the file at [path], so that [getOriginalFilePath] and the traces of this file's elements point to [path].
 */
fun PsiFile.saveAssociatedFilePath(path: Path) {
    putUserData(REPRESENTED_FILE_PATH, path)
}

private val REPRESENTED_FILE_PATH = Key.create<Path>("KTC_REPRESENTED_FILE_PATH")

private fun PsiElement.getOriginalFilePathOrNull(): Path? = when (this) {
    is PsiFile -> originalFile.virtualFile?.toNioPathOrNull() ?: originalFile.getUserData(REPRESENTED_FILE_PATH)
    is PsiDirectory -> virtualFile.toNioPathOrNull()
    else -> containingFile.getOriginalFilePathOrNull()
}

private const val NO_VIRTUAL_FILE_ERROR = "PSI element doesn't have real backing file"

/**
 * Computes the [SourceRange] for the [offsets] in the containing [PsiFile]
 * (the first is inclusive, the last is exclusive), via the underlying document.
 */
private fun PsiElement.getRangeInFile(offsets: IntRange): SourceRange {
    val document = containingFile.viewProvider.document
        ?: error("The file is expected to have a document: ${containingFile.name}")
    return SourceRange(
        document.positionAt(offsets.first),
        document.positionAt(offsets.last),
    )
}

/**
 * The [Position] at the given [offset] in this document.
 */
private fun Document.positionAt(offset: Int): Position {
    val line = getLineNumber(offset)
    return Position(line, offset - getLineStartOffset(line))
}
