/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.problems.reporting

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PositionTest {
    @Test
    fun `positions on different lines are ordered by line`() {
        assertTrue(Position(line = 1, column = 0) < Position(line = 2, column = 0))
        assertTrue(Position(line = 2, column = 5) > Position(line = 1, column = 100))
    }

    @Test
    fun `positions on the same line are ordered by column`() {
        assertTrue(Position(line = 1, column = 3) < Position(line = 1, column = 7))
        assertTrue(Position(line = 1, column = 7) > Position(line = 1, column = 3))
    }

    @Test
    fun `equal positions compare as equal with compareTo`() {
        assertEquals(0, Position(line = 1, column = 3).compareTo(Position(line = 1, column = 3)))
    }
}
