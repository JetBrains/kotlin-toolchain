/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.messages

import org.jetbrains.amper.problems.reporting.FileWithLineColumnProblemSource
import org.jetbrains.amper.problems.reporting.FileWithRangesBuildProblemSource
import org.jetbrains.amper.problems.reporting.LineAndColumn
import org.jetbrains.amper.problems.reporting.LineAndColumnRange
import kotlin.io.path.readText

/**
 * Range of problematic code expressed in terms of lines and columns.
 * Can be used by clients to render the links to the exact location in the file or display an erroneous part of the
 * code.
 */
fun FileWithRangesBuildProblemSource.computeRange(): LineAndColumnRange {
    if (this is FileWithLineColumnProblemSource)
        return lineColumnRange

    val text = runCatching { file.readText() }.getOrNull()

    return getLineAndColumnRangeInText(text, offsetRange)
}

/**
 * Converts a range of character offsets in the [text] into a [LineAndColumnRange].
 *
 * The [range] offsets are interpreted in the raw text of the file as it is stored on disk.
 *
 * If the [text] is `null` (e.g., the file can't be read) or empty, the returned range contains the raw offsets.
 */
private fun getLineAndColumnRangeInText(text: String?, range: IntRange): LineAndColumnRange {
    if (text.isNullOrEmpty()) {
        return LineAndColumnRange(
            LineAndColumn(-1, range.first),
            LineAndColumn(-1, range.last),
        )
    }

    return LineAndColumnRange(
        offsetToLineAndColumn(text, range.first),
        offsetToLineAndColumn(text, range.last),
    )
}

private fun offsetToLineAndColumn(
    text: String,
    offset: Int
): LineAndColumn {
    val prefix = text.take(offset)
    val line = prefix.count { it == '\n' }
    val lineStartOffset = prefix.lastIndexOf('\n') + 1
    val column = offset - lineStartOffset

    return LineAndColumn(
        line + 1,
        column + 1,
    )
}
