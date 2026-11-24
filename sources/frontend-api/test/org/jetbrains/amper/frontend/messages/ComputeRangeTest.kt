/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.messages

import org.jetbrains.amper.problems.reporting.FileWithOffsetsAndLineColumnBuildProblemSource
import org.jetbrains.amper.problems.reporting.FileWithRangesBuildProblemSource
import org.jetbrains.amper.problems.reporting.LineAndColumn
import org.jetbrains.amper.problems.reporting.LineAndColumnRange
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

class ComputeRangeTest {
    private class FileWithOffsetsBuildProblemSource(
        override val file: Path,
        override val offsetRange: IntRange,
    ): FileWithRangesBuildProblemSource

    @Test
    fun `offsets are the same for different line endings`() {
        val lfContent = "settings:\n  kotlin:\n    version: 2.2.0\n"
        val crlfContent = lfContent.replace("\n", "\r\n")
        val lfFile = Files.createTempFile("compute-range", ".yaml").also { it.writeText(lfContent) }
        val crlfFile = Files.createTempFile("compute-range", ".yaml").also { it.writeText(crlfContent) }

        fun computeRange(file: Path, content: String): LineAndColumnRange {
            val versionStart = content.indexOf("version")
            val versionEnd = content.indexOf("2.2.0") + "2.2.0".length - 1

            return FileWithOffsetsBuildProblemSource(file, versionStart..versionEnd).computeRange()
        }

        val lfRange = computeRange(lfFile, lfContent)
        val crlfRange = computeRange(crlfFile, crlfContent)
        assertEquals(
            LineAndColumnRange(LineAndColumn(3, 5), LineAndColumn(3, 18)),
            lfRange,
        )
        assertEquals(
            LineAndColumnRange(LineAndColumn(3, 5), LineAndColumn(3, 18)),
            crlfRange,
        )
    }

    @Test
    fun `missing file falls back to raw offsets`() {
        val missingFile = Files.createTempDirectory("compute-range-missing").resolve("missing.yaml")

        val range = FileWithOffsetsBuildProblemSource(missingFile, 3..7).computeRange()

        assertEquals(
            LineAndColumnRange(LineAndColumn(-1, 3), LineAndColumn(-1, 7)),
            range,
        )
    }

    @Test
    fun `empty file falls back to raw offsets`() {
        val emptyFile = Files.createTempFile("compute-range-empty", ".yaml")

        val range = FileWithOffsetsBuildProblemSource(emptyFile, 0..0).computeRange()

        assertEquals(
            LineAndColumnRange(LineAndColumn(-1, 0), LineAndColumn(-1, 0)),
            range,
        )
    }

    @Test
    fun `precomputed line-column range is returned as is, without reading the file`() {
        val missingFile = Files.createTempDirectory("compute-range-precomputed").resolve("missing.yaml")
        val lineColumnRange = LineAndColumnRange(LineAndColumn(4, 2), LineAndColumn(4, 9))
        val source = FileWithOffsetsAndLineColumnBuildProblemSource(missingFile, 30..37, lineColumnRange)

        assertEquals(lineColumnRange, source.computeRange())
    }
}
