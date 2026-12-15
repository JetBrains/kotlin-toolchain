/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.cli.quoting

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QuotingUtilitiesTest {

    @Test
    fun `isQuotedString detects paired quotes and apostrophes`() {
        assertTrue("\"quoted\"".isQuotedString())
        assertTrue("'quoted'".isQuotedString())
        assertFalse("\"unpaired'".isQuotedString())
        assertFalse("plain".isQuotedString())
        assertFalse("\"".isQuotedString())
    }

    @Test
    fun `unquoteString removes paired quotation marks only`() {
        assertEquals("quoted", "\"quoted\"".unquoteString())
        assertEquals("quoted", "'quoted'".unquoteString())
        assertEquals("plain", "plain".unquoteString())
        assertEquals("\"x", "\"x".unquoteString())
        assertEquals("a'b", "a'b".unquoteString())
        // a quote that also occurs inside doesn't prevent the outer pair from being stripped
        assertEquals("a\"b", "\"a\"b\"".unquoteString('"'))
        assertEquals("a\"b", "\"a\"b\"".unquoteString())
    }

    @Test
    fun `quoteArg quotes the special characters of the argument file format`() {
        assertEquals("plain", JavaArgumentFiles.quoteArg("plain"))
        // each special char is quoted in place, not the whole argument
        assertEquals("a\" \"b", JavaArgumentFiles.quoteArg("a b"))
        assertEquals("\"#\"comment", JavaArgumentFiles.quoteArg("#comment"))
        assertEquals("\"'\"", JavaArgumentFiles.quoteArg("'"))
        assertEquals("\"\\\"\"", JavaArgumentFiles.quoteArg("\""))
        assertEquals("a\"\\n\"b", JavaArgumentFiles.quoteArg("a\nb"))
        assertEquals("a\"\\t\"b", JavaArgumentFiles.quoteArg("a\tb"))
    }

    @Test
    fun `writeArgumentsFile writes one quoted argument per line`(@TempDir tempDir: Path) {
        val file = tempDir.resolve("args.txt")
        JavaArgumentFiles.writeArgumentsFile(file, ["-Dk=v", "-Da=\"quoted value\"", "-Db=plain"])
        val systemLineSeparator = System.lineSeparator()
        assertEquals(
            ["-Dk=v", "-Da=\"\\\"\"quoted\" \"value\"\\\"\"", "-Db=plain"]
                .joinToString(systemLineSeparator) + systemLineSeparator,
            file.readText(),
        )
    }
}
