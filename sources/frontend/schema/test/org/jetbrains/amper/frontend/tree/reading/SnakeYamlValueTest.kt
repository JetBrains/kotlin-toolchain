/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.tree.reading

import org.jetbrains.amper.frontend.api.FileWithRangeTraceImpl
import org.jetbrains.amper.problems.reporting.Position
import org.jetbrains.amper.problems.reporting.SourceRange
import org.jetbrains.amper.problems.reporting.TextPositions
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for the SnakeYaml-based implementation of the [YamlValue] hierarchy.
 */
class SnakeYamlValueTest {

    private val file: Path = Path("/test/module.yaml")

    private fun parse(text: String): SnakeYamlDocuments = parseSnakeYamlDocuments(text, file)

    private fun parseRoot(text: String): YamlValue = parse(text).root ?: error("No root value in:\n$text")

    /**
     * Asserts that the trace of the node is the given [expected] offset range in the [text] that
     * the node was parsed from ([IntRange.first] is inclusive, [IntRange.last] is the exclusive end).
     */
    private fun assertTraceRange(text: String, expected: IntRange, actual: SourceRange) {
        val lines = TextPositions(text)
        assertEquals(
            SourceRange(lines.positionAt(expected.first), lines.positionAt(expected.last)),
            actual,
        )
    }

    private fun YamlValue.traceRangeIn(text: String): IntRange =
        rangeToOffsets(text, assertIs<FileWithRangeTraceImpl>(trace).range)

    private fun rangeToOffsets(text: String, range: SourceRange): IntRange {
        // Only single-line ranges can be converted back to offsets unambiguously and cheaply,
        // which is the case for all the tests here.
        check(range.start.line == range.end.line) { "Multi-line range: $range" }
        return offsetOf(text, range.start)..offsetOf(text, range.end)
    }

    private fun offsetOf(text: String, position: Position): Int {
        var lineStart = 0
        repeat(position.line) {
            val nextBreak = text.indexOf('\n', lineStart)
            lineStart = if (nextBreak == -1) text.length else nextBreak + 1
        }
        return lineStart + position.column
    }

    @Test
    fun `scalar key and value traces are tight around the content`() {
        val text = "key: value  # comment\n"
        val root = parseRoot(text) as YamlValue.Mapping
        val kv = root.keyValues.single()
        val key = assertIs<YamlValue.Scalar>(kv.key)
        val value = assertIs<YamlValue.Scalar>(kv.value)
        assertEquals("key", key.textValue)
        assertEquals(0..3, key.traceRangeIn(text))
        assertEquals("value", value.textValue)
        // No leading spaces, no trailing spaces, no comment
        assertEquals(5..10, value.traceRangeIn(text))
        assertTrue(value.isLiteral)
    }

    @Test
    fun `key-value trace covers key and value`() {
        val text = "key: value\n"
        val root = parseRoot(text) as YamlValue.Mapping
        assertEquals(0..10, root.keyValues.single().let { rangeToOffsets(text, assertIs<FileWithRangeTraceImpl>(it.trace).range) })
    }

    @Test
    fun `quoted scalars are not literal`() {
        val root = parseRoot("a: 'sq'\nb: \"dq\"\nc: |\n  block\n") as YamlValue.Mapping
        val values = root.keyValues.map { assertIs<YamlValue.Scalar>(it.value) }
        assertEquals(listOf(false, false, false), values.map { it.isLiteral })
        assertEquals(listOf("sq", "dq", "block\n"), values.map { it.textValue })
    }

    @Test
    fun `empty value is missing right after the key`() {
        val text = "myTask:\nnext: 1\n"
        val root = parseRoot(text) as YamlValue.Mapping
        val missing = assertIs<YamlValue.Missing>(root.keyValues[0].value)
        assertNull(missing.tag)
        // The (empty) span of the value itself: right after the colon
        assertEquals(7..7, missing.traceRangeIn(text))
    }

    @Test
    fun `tag-only value is missing with the tag`() {
        val text = "myTask: !com.example.Type\n"
        val root = parseRoot(text) as YamlValue.Mapping
        val missing = assertIs<YamlValue.Missing>(root.keyValues.single().value)
        assertEquals("!com.example.Type", missing.tag?.text)
        // The whole event span covers the tag
        assertEquals(8..25, missing.traceRangeIn(text))
        val tagTrace = assertIs<FileWithRangeTraceImpl>(missing.tag!!.trace)
        assertEquals(8..25, rangeToOffsets(text, tagTrace.range))
    }

    @Test
    fun `standard tag text is as written`() {
        val text = "!!int foo: bar\n"
        val root = parseRoot(text) as YamlValue.Mapping
        val key = assertIs<YamlValue.Scalar>(root.keyValues.single().key)
        // SnakeYaml reports the resolved tag, but the text must be as written in the file
        assertEquals("!!int", key.tag?.text)
        val tagTrace = assertIs<FileWithRangeTraceImpl>(key.tag!!.trace)
        assertEquals(0..5, rangeToOffsets(text, tagTrace.range))
        // The key itself is just the scalar token, without the tag prefix
        assertEquals(6..9, key.traceRangeIn(text))
    }

    @Test
    fun `tagged and anchored scalar reports tag and anchor`() {
        val text = "key: !tag &a value\n"
        val root = parseRoot(text) as YamlValue.Mapping
        val value = assertIs<YamlValue.Scalar>(root.keyValues.single().value)
        assertEquals("value", value.textValue)
        assertEquals("!tag", value.tag?.text)
        val tagTrace = assertIs<FileWithRangeTraceImpl>(value.tag?.trace)
        assertEquals(5..9, rangeToOffsets(text, tagTrace.range))
        val anchorTrace = assertIs<FileWithRangeTraceImpl>(value.anchor?.trace)
        assertEquals(10..12, rangeToOffsets(text, anchorTrace.range))
        // The value trace excludes the tag and anchor prefixes
        assertEquals(13..18, value.traceRangeIn(text))
    }

    @Test
    fun `anchor on a sequence value is reported`() {
        val text = "dependencies: &anchor\n  - foo:bar:1\n"
        val root = parseRoot(text) as YamlValue.Mapping
        val sequence = assertIs<YamlValue.Sequence>(root.keyValues.single().value)
        val anchorTrace = assertIs<FileWithRangeTraceImpl>(sequence.anchor?.trace)
        assertEquals(14..21, rangeToOffsets(text, anchorTrace.range))
    }

    @Test
    fun `a duplicate anchor is rejected as malformed YAML`() {
        val text = "key: &a &b value\n"
        val exception = assertFailsWith<SnakeYamlParseException> { parse(text) }
        // The error is reported at the stray second anchor
        assertTraceRange(text, 8..8, exception.range)
        assertEquals("expected <block end>, but found '<anchor>'", exception.message)
    }

    @Test
    fun `alias value`() {
        val text = "a: &x 1\nb: *x\n"
        val root = parseRoot(text) as YamlValue.Mapping
        val alias = assertIs<YamlValue.Alias>(root.keyValues[1].value)
        assertEquals(11..13, alias.traceRangeIn(text))
    }

    @Test
    fun `missing key in the explicit form is reported at its own position`() {
        val text = "? \n: missing-key\n"
        val root = parseRoot(text) as YamlValue.Mapping
        val kv = root.keyValues.single()
        val key = assertIs<YamlValue.Missing>(kv.key)
        // The (empty) span of the key itself: right after the `?` indicator
        assertIs<FileWithRangeTraceImpl>(key.trace).let {
            assertEquals(Position(0, 1), it.range.start)
            assertEquals(Position(0, 1), it.range.end)
        }
        // The key-value trace covers from the key to the end of the value
        assertIs<FileWithRangeTraceImpl>(kv.trace).let {
            assertEquals(Position(0, 1), it.range.start)
            assertEquals(Position(1, 13), it.range.end)
        }
    }

    @Test
    fun `explicit key-value trace covers key and value`() {
        val text = "? k\n: v\n"
        val root = parseRoot(text) as YamlValue.Mapping
        assertIs<FileWithRangeTraceImpl>(root.keyValues.single().trace).let {
            assertEquals(Position(0, 2), it.range.start)
            assertEquals(Position(1, 3), it.range.end)
        }
    }

    @Test
    fun `block sequence range includes the dash indicators`() {
        val text = "list:\n  - one\n  - two\n"
        val root = parseRoot(text) as YamlValue.Mapping
        val sequence = assertIs<YamlValue.Sequence>(root.keyValues.single().value)
        // The key-value trace includes the whole nested sequence value
        assertEquals(0, (root.keyValues.single().trace as FileWithRangeTraceImpl).range.start.line)
        // From the first `-` to the end of the last item
        assertIs<FileWithRangeTraceImpl>(sequence.trace).let {
            assertEquals(Position(1, 2), it.range.start)
            assertEquals(Position(2, 7), it.range.end)
        }
        val items = sequence.items.map { assertIs<YamlValue.Scalar>(it) }
        assertEquals(listOf("one", "two"), items.map { it.textValue })
        assertEquals(
            listOf(
                SourceRange(Position(1, 4), Position(1, 7)),
                SourceRange(Position(2, 4), Position(2, 7)),
            ),
            items.map { assertIs<FileWithRangeTraceImpl>(it.trace).range },
        )
    }

    @Test
    fun `empty sequence item is reported right after the dash`() {
        val text = "list:\n  - \n  - two\n"
        val root = parseRoot(text) as YamlValue.Mapping
        val sequence = assertIs<YamlValue.Sequence>(root.keyValues.single().value)
        val missing = assertIs<YamlValue.Missing>(sequence.items[0])
        // The (empty) span of the item itself: right after the `-`
        assertIs<FileWithRangeTraceImpl>(missing.trace).let {
            assertEquals(Position(1, 3), it.range.start)
            assertEquals(Position(1, 3), it.range.end)
        }
    }

    @Test
    fun `flow collections cover the braces`() {
        val text = "a: {x: 1, y: 2}\n"
        val root = parseRoot(text) as YamlValue.Mapping
        val mapping = assertIs<YamlValue.Mapping>(root.keyValues.single().value)
        assertEquals(3..15, mapping.traceRangeIn(text))
        assertEquals(listOf("x", "y"), mapping.keyValues.map { assertIs<YamlValue.Scalar>(it.key).textValue })
    }

    @Test
    fun `multiple documents report subsequent ranges`() {
        val text = "a: 1\n---\nb: 2\n"
        val documents = parse(text)
        val root = assertIs<YamlValue.Mapping>(documents.root)
        assertEquals(listOf("a"), root.keyValues.map { assertIs<YamlValue.Scalar>(it.key).textValue })
        val secondRange = documents.subsequentDocumentRanges.single()
        // From the `---` indicator to the end of the content
        assertTraceRange(text, 5..13, secondRange)
    }

    @Test
    fun `block collection range ends at the last child, not through trailing comments`() {
        val text = "modules:\n  - a # comment\n"
        val root = parseRoot(text) as YamlValue.Mapping
        val sequence = assertIs<YamlValue.Sequence>(root.keyValues.single().value)
        assertIs<FileWithRangeTraceImpl>(sequence.trace).let {
            assertEquals(Position(1, 2), it.range.start)
            assertEquals(Position(1, 5), it.range.end)
        }
        // The last item's own range does not include the comment either
        val item = assertIs<YamlValue.Scalar>(sequence.items.single())
        assertEquals(13..14, item.traceRangeIn(text))
    }

    @Test
    fun `empty text has no documents`() {
        val documents = parse("")
        assertNull(documents.root)
        assertTrue(documents.subsequentDocumentRanges.isEmpty())
    }

    @Test
    fun `malformed yaml throws with the location`() {
        val text = "a: [1, 2\n"
        val exception = assertFailsWith<SnakeYamlParseException> { parse(text) }
        // The location of the error reported by the parser (the stream end)
        assertTraceRange(text, 9..9, exception.range)
        // Only the problem statement itself is carried: the full SnakeYaml exception message repeats
        // the location and contains a source snippet with a caret line, which the diagnostic that uses
        // the range above would show anyway.
        assertEquals("expected ',' or ']', but got <stream end>", exception.message)
    }

    @Test
    fun `a bare star is rejected as malformed YAML`() {
        // A bare `*` is an alias indicator in YAML, not a glob pattern: to be read as a scalar,
        // it has to be quoted (`"*"`).
        val text = "modules: [ * ]\n"
        val exception = assertFailsWith<SnakeYamlParseException> { parse(text) }
        // The error is reported right after the star, where an alias name was expected
        assertTraceRange(text, 12..12, exception.range)
    }

    @Test
    fun `a scalar starting with colon is rejected in a flow collection`() {
        // A plain scalar that starts with `:` is valid in block collections, but not in flow ones.
        val exception = assertFailsWith<SnakeYamlParseException> {
            parse("dependsOn: [ :module:task ]\n")
        }
        assertTraceRange("dependsOn: [ :module:task ]\n", 13..13, exception.range)
    }

    @Test
    fun `a disallowed control character is reported at its position`() {
        val text = "key: value\u0007\n"
        val exception = assertFailsWith<SnakeYamlParseException> { parse(text) }
        // Reader exceptions carry no marks: the location is taken from the stream position of the
        // disallowed character, at offset 10
        assertTraceRange(text, 10..10, exception.range)
    }

    @Test
    fun `traces are correct for text with characters outside the BMP`() {
        // An emoji is 1 code point, but 2 code units: SnakeYaml marks count code points,
        // while the positions are in code units (see SnakeYamlText).
        val text = "k: 😀 value\n"
        val root = parseRoot(text) as YamlValue.Mapping
        val value = assertIs<YamlValue.Scalar>(root.keyValues.single().value)
        assertEquals("😀 value", value.textValue)
        assertIs<FileWithRangeTraceImpl>(value.trace).let {
            // The scalar spans code units 3..11: 'k: ', the emoji (2 units), ' value'.
            // Without the code point conversion, the end would be 10.
            assertEquals(SourceRange(Position(0, 3), Position(0, 11)), it.range)
        }
        // The precise range inside the decoded value is also in code units:
        // 'value' is decoded offsets 3..7, which maps to code units 6..11
        val ref = value.asPreciseTrace(3..7)
        assertEquals(
            SourceRange(Position(0, 6), Position(0, 11)),
            assertIs<FileWithRangeTraceImpl>(ref).range,
        )
    }

    @Test
    fun `malformed yaml location is correct for text with characters outside the BMP`() {
        // The SnakeYaml mark's column counts code points, but the positions are in code units:
        // the emoji is one code point at code unit columns 3..4, so the second colon is at
        // code unit column 7, while the mark's column is 6.
        val text = "a: 😀 b: c\n"
        val exception = assertFailsWith<SnakeYamlParseException> { parse(text) }
        assertTraceRange(text, 7..7, exception.range)
    }

    @Test
    fun `malformed yaml location is correct for text with a leading BOM`() {
        // SnakeYaml doesn't count a leading BOM in the mark's column, but the text starts with it,
        // so the mark's line and column can't be used for the location: the mark's column is 4 at
        // the second colon, while the colon is at code unit 5 of the text.
        val text = "\uFEFFa: b: c\n"
        val exception = assertFailsWith<SnakeYamlParseException> { parse(text) }
        assertTraceRange(text, 5..5, exception.range)
    }

    @Test
    fun `precise trace of a plain scalar maps identity`() {
        val text = $$"key: ${some.value}\n"
        val root = parseRoot(text) as YamlValue.Mapping
        val value = assertIs<YamlValue.Scalar>(root.keyValues.single().value)
        val textValue = value.textValue
        assertEquals(5..5 + textValue.length, value.traceRangeIn(text))
        val precise = assertIs<FileWithRangeTraceImpl>(value.asPreciseTrace(2..8))
        // 7 decoded chars map to 7 raw chars: [7, 14)
        assertEquals(7..14, rangeToOffsets(text, precise.range))
    }

    @Test
    fun `precise trace of a single-quoted scalar accounts for escaped quotes`() {
        val text = $$"key: 'it''s ${ref}'\n"
        val root = parseRoot(text) as YamlValue.Mapping
        val value = assertIs<YamlValue.Scalar>(root.keyValues.single().value)
        assertEquals($$"it's ${ref}", value.textValue)
        // `it's` is 4 chars decoded, `''` is 2 chars raw: offsets shift by 1 after the escaped quote
        val precise = assertIs<FileWithRangeTraceImpl>(value.asPreciseTrace(0..3))
        assertEquals(6..11, rangeToOffsets(text, precise.range))
        val preciseRef = assertIs<FileWithRangeTraceImpl>(value.asPreciseTrace(5..<5 + $$"${ref}".length))
        // [12, 18): up to the closing quote, not through it
        assertEquals(12..18, rangeToOffsets(text, preciseRef.range))
    }

    @Test
    fun `precise trace to the end of a double-quoted scalar excludes the closing quote`() {
        val text = "key: \"value\"\n"
        val root = parseRoot(text) as YamlValue.Mapping
        val value = assertIs<YamlValue.Scalar>(root.keyValues.single().value)
        assertEquals("value", value.textValue)
        // The range that reaches the end of the value maps to the raw content between the quotes, [6, 11)
        val precise = assertIs<FileWithRangeTraceImpl>(value.asPreciseTrace(0..4))
        assertEquals(6..11, rangeToOffsets(text, precise.range))
    }

    @Test
    fun `precise trace to the end of a single-quoted scalar excludes the closing quote`() {
        val text = "key: 'it''s'\n"
        val root = parseRoot(text) as YamlValue.Mapping
        val value = assertIs<YamlValue.Scalar>(root.keyValues.single().value)
        assertEquals("it's", value.textValue)
        // The escaped quote `''` spans 2 raw chars, and the closing quote is not covered: [6, 11)
        val precise = assertIs<FileWithRangeTraceImpl>(value.asPreciseTrace(0..3))
        assertEquals(6..11, rangeToOffsets(text, precise.range))
    }

    @Test
    fun `precise trace of a double-quoted scalar accounts for escapes`() {
        val text = $$"key: \"a\\t${ref}\"\n"
        val root = parseRoot(text) as YamlValue.Mapping
        val value = assertIs<YamlValue.Scalar>(root.keyValues.single().value)
        assertEquals($$"a\t${ref}", value.textValue)
        val ref = $$"${ref}"
        val precise = assertIs<FileWithRangeTraceImpl>(value.asPreciseTrace(2..1 + ref.length))
        // [9, 15): up to the closing quote, not through it
        assertEquals(9..15, rangeToOffsets(text, precise.range))
    }

    @Test
    fun `precise trace falls back for multi-line scalars`() {
        val root = parseRoot("key: one\n  two\n") as YamlValue.Mapping
        val value = assertIs<YamlValue.Scalar>(root.keyValues.single().value)
        assertEquals("one two", value.textValue)
        assertEquals(value.trace, value.asPreciseTrace(0..2))
    }

    @Test
    fun `document with only a marker reads as no root value`() {
        // `---` with no content is an empty document: it reads as no root value at all,
        // and not as a missing value error.
        assertNull(parse("---\n# TODO").root)
        assertNull(parse("---").root)
    }

    @Test
    fun `document with a tag-only marker reads as a missing value`() {
        val root = parse("--- !tag").root
        val missing = assertIs<YamlValue.Missing>(root)
        assertEquals("!tag", missing.tag?.text)
    }

    @Test
    fun `precise trace falls back for block scalars`() {
        val root = parseRoot("key: |\n  line\n") as YamlValue.Mapping
        val value = assertIs<YamlValue.Scalar>(root.keyValues.single().value)
        assertEquals("line\n", value.textValue)
        assertEquals(value.trace, value.asPreciseTrace(0..2))
    }
}
