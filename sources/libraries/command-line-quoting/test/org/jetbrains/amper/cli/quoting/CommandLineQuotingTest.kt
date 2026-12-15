/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.cli.quoting

import kotlin.io.path.Path
import kotlin.io.path.readLines
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Checks the port against the reference output of the original IntelliJ implementation
 * (`com.intellij.execution.CommandLineUtil`, platform util-261.26222.65), see `vectors.txt`.
 */
class CommandLineQuotingTest {

    private val vectors: List<String> =
        Path("testResources/vectors.txt").readLines().filter { it.isNotEmpty() }

    @Test
    fun `port produces the same output as the original implementation`() {
        vectors.forEach { line ->
            val parts = line.split(LINE_SEPARATOR)
            val platform = Platform.valueOf(parts[0])
            val command = parts[1]
            val arguments = parts[2].split(ARG_SEPARATOR)
            val expectedQuoted = parts[3].split(ARG_SEPARATOR)
            val actualQuoted = CommandLineQuoting.toCommandLine(command, arguments, platform)
            assertEquals(
                expectedQuoted,
                actualQuoted,
                "Different quoting for '$line'",
            )
        }
    }

    private companion object {
        /**
         * The separators in the vector lines: control chars that never occur in the corpus.
         */
        const val ARG_SEPARATOR = "\u0001"
        const val LINE_SEPARATOR = "\u0002"
    }
}
