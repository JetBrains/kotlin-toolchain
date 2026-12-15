/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.tree.reading

/**
 * Maps offsets in the decoded value of a scalar (as reported by the SnakeYaml event) to the raw text offsets of
 * the scalar token in the original file text.
 *
 * The raw token is the [contentRange] slice of the [raw] text: the scalar as it is written in the file,
 * including the quotes for quoted scalars, but excluding the tag and anchor prefixes that are stripped by the
 * event walker.
 *
 * The mapping is exact for single-line plain and quoted scalars, which covers all practically interesting cases
 * (reference interpolation inside scalars, path diagnostics, etc.). For multi-line scalars (folding, block
 * scalars), the mapping is not supported, and [mapToRawRange] returns `null` so that callers can fall back
 * to a less precise location.
 *
 * The decoding is validated against the expected [value]: if this class cannot reproduce the exact value that
 * SnakeYaml has produced, it refuses to map offsets instead of returning imprecise ones.
 */
internal class SnakeYamlScalarOffsets(
    /**
     * The whole text of the file.
     */
    private val raw: String,
    /**
     * The range `[first, last)` of the raw scalar token (including quotes, if any) in [raw].
     */
    val contentRange: IntRange,
    /**
     * The decoded scalar value, as reported by the SnakeYaml event.
     */
    private val value: String,
    /**
     * The style of the scalar as written in the file.
     */
    private val style: SnakeYamlScalarStyle,
) {
    /**
     * Maps the given [rangeInValue] (offsets in the decoded [value], inclusive bounds) to the raw text offsets.
     *
     * @return the raw range in terms of the original file text (the end is exclusive),
     *   or `null` if the mapping is not supported for this scalar.
     */
    fun mapToRawRange(rangeInValue: IntRange): IntRange? {
        if (rangeInValue.first < 0 || rangeInValue.last >= value.length) return null
        val offsets = offsets ?: return null
        val start = offsets[rangeInValue.first]
        // The end is the raw offset of the decoded char that follows the range, or the raw token end
        // if the range reaches the end of the value. For a quoted scalar, the token end is the position
        // right after the closing quote, which the range must not cover.
        val end = when {
            rangeInValue.last + 1 < value.length -> offsets[rangeInValue.last + 1]
            style != SnakeYamlScalarStyle.PLAIN -> contentRange.last - 1
            else -> contentRange.last
        }
        if (start < 0 || end < 0 || start > end) return null
        return start..end
    }

    /**
     * `offsets[d]` is the raw offset of the decoded char `d`, or `-1` if unknown.
     * Has `value.length + 1` elements: the last one is used as the exclusive end sentinel.
     */
    private val offsets: IntArray? = computeOffsets()

    private fun computeOffsets(): IntArray? = when (style) {
        SnakeYamlScalarStyle.PLAIN -> computeIdentityOffsets()
        SnakeYamlScalarStyle.SINGLE_QUOTED -> computeSingleQuotedOffsets()
        SnakeYamlScalarStyle.DOUBLE_QUOTED -> computeDoubleQuotedOffsets()
    }

    /**
     * Plain scalars are reported by SnakeYaml with marks that tightly wrap the content,
     * so for single-line scalars the raw slice is exactly the value.
     */
    private fun computeIdentityOffsets(): IntArray? {
        if (contentRange.last - contentRange.first == value.length &&
            raw.regionMatches(contentRange.first, value, 0, value.length)
        ) {
            return IntArray(value.length + 1) { contentRange.first + it }
        }
        // Multi-line (folded) plain scalars and other surprises are not supported.
        return null
    }

    private fun computeSingleQuotedOffsets(): IntArray? {
        val inner = innerQuotedSlice(quote = '\'') ?: return null
        val result = IntArray(value.length + 1) { -1 }
        val decoded = StringBuilder(value.length)
        var rawIndex = 0
        var decodedIndex = 0
        while (rawIndex < inner.length) {
            if (decodedIndex >= value.length) return null // decoding mismatch, bail out
            val c = inner[rawIndex]
            if (c == '\'' && rawIndex + 1 < inner.length && inner[rawIndex + 1] == '\'') {
                // An escaped single quote: `''` decodes to `'`
                result[decodedIndex] = contentRange.first + 1 + rawIndex
                decoded.append('\'')
                rawIndex += 2
            } else {
                result[decodedIndex] = contentRange.first + 1 + rawIndex
                decoded.append(c)
                rawIndex += 1
            }
            decodedIndex += 1
        }
        if (decoded.toString() != value) return null
        return result
    }

    private fun computeDoubleQuotedOffsets(): IntArray? {
        val inner = innerQuotedSlice(quote = '"') ?: return null
        val result = IntArray(value.length + 1) { -1 }
        val decoded = StringBuilder(value.length)
        var rawIndex = 0
        var decodedIndex = 0
        while (rawIndex < inner.length) {
            if (decodedIndex >= value.length) return null // decoding mismatch, bail out
            val rawStart = contentRange.first + 1 + rawIndex
            val c = inner[rawIndex]
            if (c != '\\') {
                result[decodedIndex] = rawStart
                decoded.append(c)
                rawIndex += 1
            } else {
                rawIndex += 1
                if (rawIndex >= inner.length) return null // dangling escape, should not happen
                when (val escape = inner[rawIndex]) {
                    'x', 'u', 'U' -> {
                        val hexLength = when (escape) {
                            'x' -> 2
                            'u' -> 4
                            else -> 8
                        }
                        if (rawIndex + hexLength >= inner.length) return null
                        val codePoint = inner.substring(rawIndex + 1, rawIndex + 1 + hexLength).toIntOrNull(16)
                            ?: return null
                        rawIndex += 1 + hexLength
                        // A code point may decode into a surrogate pair - map both chars to the same raw position
                        val chars = String(Character.toChars(codePoint))
                        for (ch in chars) {
                            if (decodedIndex >= value.length) return null
                            result[decodedIndex] = rawStart
                            decoded.append(ch)
                            decodedIndex += 1
                        }
                        continue
                    }

                    // A `\` before a line break is a line continuation, which is multi-line and unsupported
                    '\n', '\r' -> return null

                    else -> {
                        val decodedChar = simpleEscape(escape) ?: return null
                        result[decodedIndex] = rawStart
                        decoded.append(decodedChar)
                        rawIndex += 1
                    }
                }
            }
            decodedIndex += 1
        }
        if (decoded.toString() != value) return null
        return result
    }

    /**
     * The content of a single-line quoted scalar without the quotes, or `null` if this is not a single-line
     * quoted scalar.
     */
    private fun innerQuotedSlice(quote: Char): String? {
        val slice = raw.substring(contentRange.first, contentRange.last)
        if (slice.length < 2 || !slice.startsWith(quote) || !slice.endsWith(quote) || '\n' in slice) return null
        return slice.substring(1, slice.length - 1)
    }

    companion object {
        /**
         * The decoded char of a simple (non-hex) escape sequence, or `null` for unknown escapes.
         */
        private fun simpleEscape(escape: Char): Char? = when (escape) {
            '0' -> '\u0000'
            'a' -> '\u0007'
            'b' -> '\b'
            't', '\t' -> '\t'
            'n' -> '\n'
            'v' -> '\u000B'
            'f' -> '\u000C'
            'r' -> '\r'
            'e' -> '\u001B'
            ' ' -> ' '
            '"' -> '"'
            '/' -> '/'
            '\\' -> '\\'
            'N' -> '\u0085'
            '_' -> '\u00A0'
            'L' -> '\u2028'
            'P' -> '\u2029'
            else -> null
        }
    }
}

/**
 * The subset of the YAML scalar styles that is interesting for offset mapping.
 */
internal enum class SnakeYamlScalarStyle {
    PLAIN,
    SINGLE_QUOTED,
    DOUBLE_QUOTED,
}
