/*
 * Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.schema.processing

import com.intellij.openapi.editor.Document
import com.intellij.psi.PsiElement
import org.jetbrains.amper.plugins.schema.model.SourceLocation
import org.jetbrains.amper.plugins.schema.model.diagnostics.KotlinSchemaBuildProblem
import org.jetbrains.amper.problems.reporting.Position
import org.jetbrains.amper.problems.reporting.SourceRange

internal interface DiagnosticsReporter {
    fun report(diagnostic: KotlinSchemaBuildProblem)
}

context(reporter: DiagnosticsReporter)
internal fun report(
    where: PsiElement,
    factory: (source: SourceLocation) -> KotlinSchemaBuildProblem,
) = reporter.report(factory(where.getSourceLocation()))

context(reporter: DiagnosticsReporter)
internal fun report(diagnostic: KotlinSchemaBuildProblem) = reporter.report(diagnostic)

internal fun PsiElement.getSourceLocation(): SourceLocation {
    val offsets = textRange.let { it.startOffset..it.endOffset }
    return SourceLocation(
        file = this.containingFile.virtualFile.toNioPath(),
        range = getRangeInFile(offsets),
    )
}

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
