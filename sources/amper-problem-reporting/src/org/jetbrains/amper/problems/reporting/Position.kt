/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.problems.reporting

import kotlinx.serialization.Serializable

/**
 * A position in a text file, like `Position` in LSP.
 *
 * All the numbers are 0-based and are expressed in code units of the file contents.
 */
@Serializable
data class Position(
    /**
     * 0-based line number.
     */
    val line: Int,
    /**
     * 0-based column in the line, in code units.
     */
    val column: Int,
) : Comparable<Position> {
    override fun compareTo(other: Position): Int = compareValuesBy(this, other, Position::line, Position::column)
}

/**
 * A range inside a text file: [start] is inclusive, [end] is exclusive, like `Range` in LSP.
 * All the intermediate lines between [start] and [end] are included entirely.
 */
@Serializable
data class SourceRange(
    val start: Position,
    val end: Position,
)
