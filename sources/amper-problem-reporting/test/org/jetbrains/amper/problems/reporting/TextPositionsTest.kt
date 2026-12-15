/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.problems.reporting

import kotlin.test.Test
import kotlin.test.assertEquals

class TextPositionsTest {

    @Test
    fun `positions in a single-line text`() {
        val text = "key: value"
        val lines = TextPositions(text)
        assertEquals(Position(0, 0), lines.positionAt(0))
        assertEquals(Position(0, 4), lines.positionAt(4))
        assertEquals(Position(0, 10), lines.positionAt(text.length))
    }

    @Test
    fun `positions in a multi-line text`() {
        val text = "a: 1\nb: 2\nc: 3"
        val lines = TextPositions(text)
        assertEquals(Position(0, 0), lines.positionAt(0))
        assertEquals(Position(1, 0), lines.positionAt(5))
        assertEquals(Position(2, 4), lines.positionAt(text.length))
        // The offset in the middle of the last line
        assertEquals(Position(2, 2), lines.positionAt(12))
    }

    @Test
    fun `crlf and cr line breaks are single breaks`() {
        val text = "a: 1\r\nb: 2\rc: 3"
        val lines = TextPositions(text)
        // `\r\n` is one break: 'b' is at offset 6
        assertEquals(Position(1, 0), lines.positionAt(6))
        // A lone `\r` is one break: 'c' is at offset 11
        assertEquals(Position(2, 0), lines.positionAt(11))
        assertEquals(Position(2, 4), lines.positionAt(text.length))
    }

    @Test
    fun `offsets beyond the text end are clamped`() {
        val lines = TextPositions("ab")
        assertEquals(Position(0, 2), lines.positionAt(100))
    }

    @Test
    fun `columns are in code units for characters outside the BMP`() {
        // The emoji is 1 code point, but 2 code units: the following column accounts for both units.
        val text = "a: 😀 x"
        val lines = TextPositions(text)
        assertEquals(Position(0, 6), lines.positionAt(text.indexOf('x')))
        assertEquals(Position(0, text.length), lines.positionAt(text.length))
    }
}
