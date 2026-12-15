/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 *
 * Ported from the IntelliJ platform (com.intellij.execution.CommandLineWrapperUtil, util-261.26222.65).
 */

package org.jetbrains.amper.cli.quoting

import java.nio.file.Path
import kotlin.io.path.bufferedWriter

/**
 * Java Command-Line Argument Files: https://docs.oracle.com/javase/9/tools/java.htm,
 * the "java Command-Line Argument Files" section.
 */
object JavaArgumentFiles {

    /**
     * Writes the list of Java arguments to the given [argFile], one argument per line, quoting the
     * arguments as the argument file format requires.
     */
    fun writeArgumentsFile(argFile: Path, args: List<String>) {
        argFile.bufferedWriter(Charsets.UTF_8).use { writer ->
            for (arg in args) {
                writer.write(quoteArg(arg))
                writer.write(System.lineSeparator())
            }
        }
    }

    /**
     * Quotes a single argument for a Java Command-Line Argument File.
     */
    fun quoteArg(arg: String): String {
        val specials = " #'\"\n\r\t\u000C"
        if (arg.none { it in specials }) {
            return arg
        }

        return buildString(arg.length * 2) {
            for (c in arg) {
                when (c) {
                    ' ', '#', '\'' -> append('"').append(c).append('"')
                    '"' -> append("\"\\\"\"")
                    '\n' -> append("\"\\n\"")
                    '\r' -> append("\"\\r\"")
                    '\t' -> append("\"\\t\"")
                    '\u000C' -> append("\"\\f\"")
                    else -> append(c)
                }
            }
        }
    }
}
