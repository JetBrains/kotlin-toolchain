/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.compilation

import org.jetbrains.amper.problems.reporting.Position
import org.jetbrains.amper.problems.reporting.SourceRange
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class CompilerBuildProblemSourceTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `range converts 1-based compiler locations to 0-based positions`() {
        val source = CompilerBuildProblemSource(
            file = tempDir.resolve("Main.kt"),
            line = 2,
            column = 13,
            lineEnd = 2,
            columnEnd = 27,
        )

        assertEquals(
            SourceRange(
                Position(line = 1, column = 12),
                Position(line = 1, column = 26),
            ),
            source.range,
        )
    }

    @Test
    fun `unknown end line or column is treated as the same as the start`() {
        val onlyColumnEndUnknown = CompilerBuildProblemSource(
            file = tempDir.resolve("Main.kt"),
            line = 2,
            column = 13,
            lineEnd = 2,
            columnEnd = -1,
        )
        assertEquals(
            SourceRange(
                Position(line = 1, column = 12),
                Position(line = 1, column = 12),
            ),
            onlyColumnEndUnknown.range,
        )

        val bothUnknown = CompilerBuildProblemSource(
            file = tempDir.resolve("Main.kt"),
            line = 2,
            column = 13,
            lineEnd = -1,
            columnEnd = -1,
        )
        assertEquals(
            SourceRange(
                Position(line = 1, column = 12),
                Position(line = 1, column = 12),
            ),
            bothUnknown.range,
        )
    }

    @Test
    fun `range doesn't require the file to exist`() {
        val source = CompilerBuildProblemSource(
            file = tempDir.resolve("missing.kt"),
            line = 5,
            column = 13,
            lineEnd = 5,
            columnEnd = 27,
        )

        assertEquals(
            SourceRange(
                Position(line = 4, column = 12),
                Position(line = 4, column = 26),
            ),
            source.range,
        )
    }
}
