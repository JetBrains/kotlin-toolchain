/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.problems.reporting

/**
 * An index of the line starts in a text, to convert text offsets into [Position]s.
 *
 * `\n`, `\r\n`, and a lone `\r` are recognized as line breaks.
 *
 * All the offsets are in code units of the indexed text.
 */
class TextPositions(text: String) {

    private val textLength: Int = text.length

    /**
     * The offsets of the line starts, including the implicit first line start at `0`.
     */
    private val lineStarts: IntArray = buildLineStarts(text)

    /**
     * The [Position] at the given [offset] in the indexed text.
     *
     * Offsets beyond the end of the text are clamped to its end.
     */
    fun positionAt(offset: Int): Position {
        val clamped = offset.coerceIn(0, textLength)
        val search = lineStarts.binarySearch(clamped)
        // The index of the line that the offset belongs to:
        // - the exact match means the offset is at the line start;
        // - otherwise, the insertion point `-(result + 1)` is the first line start AFTER the offset,
        //   so the offset belongs to the previous line.
        val line = if (search >= 0) search else -search - 2
        return Position(
            line = line,
            column = clamped - lineStarts[line],
        )
    }

    fun getLineStartOffset(lineNumber: Int): Int? = lineStarts.getOrNull(lineNumber)

    private fun buildLineStarts(text: String): IntArray = buildList {
        add(0)
        var index = 0
        while (index < text.length) {
            when (text[index]) {
                '\n' -> add(++index)
                '\r' -> {
                    // `\r\n` is a single line break
                    if (text.getOrNull(index + 1) == '\n') index++
                    add(++index)
                }
                else -> index++
            }
        }
    }.toIntArray()
}
