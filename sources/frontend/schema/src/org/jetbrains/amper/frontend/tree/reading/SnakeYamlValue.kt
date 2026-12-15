/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.tree.reading

import org.jetbrains.amper.frontend.api.FileWithRangeTrace
import org.jetbrains.amper.frontend.api.FileWithRangeTraceImpl
import org.jetbrains.amper.frontend.api.Trace
import org.jetbrains.amper.problems.reporting.Position
import org.jetbrains.amper.problems.reporting.SourceRange
import org.jetbrains.amper.problems.reporting.TextPositions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.error.Mark
import org.yaml.snakeyaml.error.MarkedYAMLException
import org.yaml.snakeyaml.error.YAMLException
import org.yaml.snakeyaml.events.AliasEvent
import org.yaml.snakeyaml.events.CollectionEndEvent
import org.yaml.snakeyaml.events.CollectionStartEvent
import org.yaml.snakeyaml.events.DocumentEndEvent
import org.yaml.snakeyaml.events.DocumentStartEvent
import org.yaml.snakeyaml.events.Event
import org.yaml.snakeyaml.events.MappingEndEvent
import org.yaml.snakeyaml.events.MappingStartEvent
import org.yaml.snakeyaml.events.ScalarEvent
import org.yaml.snakeyaml.events.SequenceEndEvent
import org.yaml.snakeyaml.events.SequenceStartEvent
import org.yaml.snakeyaml.reader.ReaderException
import java.io.StringReader
import java.nio.file.Path

/**
 * The result of reading YAML documents from a text via [parseSnakeYamlDocuments].
 */
internal class SnakeYamlDocuments(
    /**
     * The root value of the first document, or `null` if the first document has no top-level value.
     * Values of the subsequent documents are not read.
     */
    val root: YamlValue?,
    /**
     * The ranges of the documents that follow the first one (used to report them as unsupported).
     */
    val subsequentDocumentRanges: List<SourceRange>,
)

/**
 * Thrown when the text cannot be parsed as YAML at all.
 * Carries the location to report the problem at.
 */
internal class SnakeYamlParseException(
    val range: SourceRange,
    message: String,
) : Exception(message)

/**
 * Reads YAML documents from the given [text] on top of the SnakeYaml raw parser API (events),
 * producing a backend-agnostic [YamlValue] tree.
 *
 * @param file the file the [text] comes from, used for traces.
 */
internal fun parseSnakeYamlDocuments(text: String, file: Path): SnakeYamlDocuments {
    val snakeText = SnakeYamlText(file, text)
    val events: List<Event> = try {
        Yaml(loaderOptions).parse(StringReader(text)).toList()
    } catch (e: YAMLException) {
        throw e.toSnakeYamlParseException(snakeText)
    }
    return SnakeYamlEventWalker(snakeText, events).walk()
}

/**
 * SnakeYaml's own warning about duplicate keys is not needed: duplicates are reported by the tree
 * parsing, and the event stream is not affected by them.
 */
private val loaderOptions = LoaderOptions().apply { isWarnOnDuplicateKeys = false }

private fun YAMLException.toSnakeYamlParseException(text: SnakeYamlText): SnakeYamlParseException {
    val marked = this as? MarkedYAMLException
    // Marked exceptions carry the location in their marks, and their messages repeat the location and
    // contain a source snippet with a caret line, which the diagnostic shows via its source range
    // anyway. So only the problem statement itself is reported.
    val mark = marked?.problemMark ?: marked?.contextMark
    // Reader exceptions carry no marks: the disallowed character is located by its position in the
    // stream, counted in code points, exactly like the mark indexes are.
    val location = when (this) {
        is ReaderException -> text.positionAt(text.markOffset(position))
        else -> mark?.let { text.positionAtMark(it) } ?: text.positionAt(0)
    }
    return SnakeYamlParseException(
        SourceRange(location, location),
        marked?.problem ?: message ?: "Malformed YAML",
    )
}

/**
 * The text of a YAML file: converts the location data produced by the SnakeYaml parser into
 * [traces][Trace] with [Position]s, all in code units of the text string.
 *
 * SnakeYaml counts offsets and columns in Unicode code points: for a character outside the BMP, it
 * advances its marks by one, while the string offsets advance by two code units. The conversion here
 * makes sure the traces point to the exact same places as the string slicing below does.
 */
private class SnakeYamlText(
    /**
     * The file the text comes from, used for traces.
     */
    val file: Path,
    /**
     * The whole text of the file.
     */
    val text: String,
) {
    private val lines: TextPositions = TextPositions(text)

    /**
     * `markOffsets[i]` is the offset of the i-th code point of the [text],
     * or `null` when the whole text is within the BMP, in which case the offsets coincide.
     */
    private val markOffsets: IntArray? = buildMarkOffsets(text)

    /**
     * Converts the given SnakeYaml mark offset (in code points of the text) into an offset
     * in the [text] string (in code units).
     */
    fun markOffset(codePointOffset: Int): Int = markOffsets?.getOrNull(codePointOffset) ?: codePointOffset

    /**
     * The [Position] of the given SnakeYaml mark, via the mark's index.
     *
     * The mark's line and column are not used: SnakeYaml doesn't count a leading BOM in its
     * columns and counts `\u0085`, `\u2028`, and `\u2029` as line breaks, while the positions
     * follow the line counting of the IntelliJ document machinery, so the two disagree on where
     * lines and columns start. The mark's index has no such special cases: it counts the code
     * points of the text, exactly like [markOffset] does, so it converts to a code unit offset,
     * and the offset to a [Position].
     */
    fun positionAtMark(mark: Mark): Position = positionAt(markOffset(mark.index))

    /**
     * The [Position] at the given offset in the [text].
     */
    fun positionAt(offset: Int): Position = lines.positionAt(offset)

    /**
     * The trace of the given [range] of offsets in the [text] ([IntRange.first] is inclusive,
     * [IntRange.last] is the exclusive end).
     */
    fun trace(range: IntRange): FileWithRangeTrace = FileWithRangeTraceImpl(
        file = file,
        range = SourceRange(
            start = positionAt(range.first),
            end = positionAt(range.last),
        ),
    )

    companion object {
        private fun buildMarkOffsets(text: String): IntArray? {
            if (!text.hasSurrogatePairs()) return null
            val offsets = IntArray(text.codePointCount(0, text.length) + 1)
            var offset = 0
            var codePoints = 0
            while (offset < text.length) {
                offsets[codePoints++] = offset
                val c = text[offset]
                offset += if (c.isHighSurrogate() && offset + 1 < text.length && text[offset + 1].isLowSurrogate()) 2 else 1
            }
            offsets[codePoints] = offset
            return offsets
        }

        private fun String.hasSurrogatePairs(): Boolean {
            var index = 0
            while (index < length - 1) {
                if (this[index].isHighSurrogate() && this[index + 1].isLowSurrogate()) return true
                index++
            }
            return false
        }
    }
}

/**
 * A node parsed from the events, together with its text range (with the exclusive end bound),
 * which the walker uses to compute the ranges of the parents.
 */
private data class ParsedNode(
    val node: YamlValue,
    val rangeStart: Int,
    val rangeEnd: Int,
)

/**
 * Walks the parsed [events] and builds a [YamlValue] tree.
 */
private class SnakeYamlEventWalker(
    private val text: SnakeYamlText,
    private val events: List<Event>,
) {
    private val raw: String get() = text.text

    private var index = 0

    private val current: Event get() = events[index]

    private fun next(): Event = events[index++]

    fun walk(): SnakeYamlDocuments {
        index = 1 // skip StreamStart
        var root: YamlValue? = null
        var rootAssigned = false
        val subsequentDocumentRanges = mutableListOf<SourceRange>()
        while (index < events.size && current is DocumentStartEvent) {
            val document = parseDocument()
            if (!rootAssigned) {
                root = documentRoot(document)
                rootAssigned = true
            } else {
                subsequentDocumentRanges += document.range
            }
        }
        return SnakeYamlDocuments(root, subsequentDocumentRanges)
    }

    /**
     * The root value of a parsed document.
     *
     * A document that consists only of a document marker (`---`) and comments is an empty document:
     * its only content is an empty plain scalar (see [SnakeYamlMissing]), and it reads as no root
     * value at all. A tag-only document (`--- !tag`) still reads as a [YamlValue.Missing] value, which
     * the tree parsing reports at the tag.
     */
    private fun documentRoot(document: ParsedDocument): YamlValue? =
        document.value?.node?.takeUnless { it is SnakeYamlMissing && it.tag == null }

    private data class ParsedDocument(val value: ParsedNode?, val range: SourceRange)

    private fun parseDocument(): ParsedDocument {
        val start = next() as DocumentStartEvent
        val value = if (current is DocumentEndEvent) null else parseNode()
        next() as DocumentEndEvent
        // The document range covers everything from the `---` indicator (or the document start)
        // to the end of its content.
        val rangeStart = text.markOffset(start.startMark.index)
        val rangeEnd = value?.rangeEnd ?: text.markOffset(start.endMark.index)
        return ParsedDocument(value, text.trace(rangeStart..rangeEnd).range)
    }

    private fun parseNode(): ParsedNode = when (val event = current) {
        is ScalarEvent -> parseScalar(event)
        is MappingStartEvent -> parseMapping(event)
        is SequenceStartEvent -> parseSequence(event)
        is AliasEvent -> parseAlias(event)
        else -> error("Unexpected event in place of a node: $event")
    }

    private fun parseAlias(event: AliasEvent): ParsedNode {
        next()
        val range = markRange(event.startMark.index, event.endMark.index)
        return ParsedNode(SnakeYamlAlias(text.trace(range)), range.first, range.last)
    }

    private fun parseScalar(event: ScalarEvent): ParsedNode {
        next()
        val eventStart = text.markOffset(event.startMark.index)
        val eventEnd = text.markOffset(event.endMark.index)
        val prefixes = parsePrefixes(
            anchor = event.anchor,
            tag = event.tag,
            windowStart = eventStart,
            windowEnd = eventEnd,
        )
        val contentEnd = if (event.isLiteral || event.isFolded) {
            // Block scalar events include the trailing line break into their span; strip it,
            // so that the range covers the content only
            var end = eventEnd
            while (end > prefixes.contentStart && (raw[end - 1] == '\n' || raw[end - 1] == '\r')) end--
            end
        } else {
            eventEnd
        }
        val contentRange = prefixes.contentStart..contentEnd

        // A plain empty scalar is a missing value: either an omitted one (`key:`), or a tag-only one (`key: !tag`)
        if (event.isPlain && event.value.isEmpty()) {
            val missing = SnakeYamlMissing(
                text = text,
                tag = prefixes.tag,
                anchor = prefixes.anchor,
                // With a tag, the whole event span covers the tag token; without one, the range is
                // the (empty) span of the value itself.
                range = if (prefixes.tag != null) eventStart..eventEnd else contentRange,
            )
            return ParsedNode(missing, missing.range.first, missing.range.last)
        }

        val style = when {
            event.isSQuoted -> SnakeYamlScalarStyle.SINGLE_QUOTED
            event.isDQuoted -> SnakeYamlScalarStyle.DOUBLE_QUOTED
            event.isPlain -> SnakeYamlScalarStyle.PLAIN
            else -> null // block scalars (`|`, `>`): offset mapping is not supported, fall back to the node trace
        }
        // Capture only the data the lazy offset mapping needs: referencing `raw` or `event` here would
        // keep the whole event walker and its event list alive as long as the scalar is cached.
        val rawText = raw
        val decodedValue = event.value
        val offsetsStyle = style
        val scalar = SnakeYamlScalar(
            text = text,
            textValue = event.value,
            isLiteral = event.isPlain,
            range = contentRange,
            tag = prefixes.tag,
            anchor = prefixes.anchor,
            offsetsFactory = {
                offsetsStyle?.let { SnakeYamlScalarOffsets(rawText, contentRange, decodedValue, it) }
            },
        )
        return ParsedNode(scalar, contentRange.first, contentRange.last)
    }

    private fun parseMapping(event: MappingStartEvent): ParsedNode {
        next()
        val keyValues = mutableListOf<SnakeYamlKeyValue>()
        while (current !is MappingEndEvent) {
            keyValues += parseKeyValue()
        }
        val end = next() as MappingEndEvent
        val range = collectionRange(event, end, lastChildEnd = { keyValues.last().rangeEnd })
        val (tag, anchor) = collectionPrefixes(event, firstChildStart = { keyValues.first().rangeStart })
        val mapping = SnakeYamlMapping(
            trace = text.trace(range),
            tag = tag,
            anchor = anchor,
            keyValues = keyValues,
        )
        return ParsedNode(mapping, range.first, range.last)
    }

    private fun parseSequence(event: SequenceStartEvent): ParsedNode {
        next()
        val items = mutableListOf<ParsedNode>()
        while (current !is SequenceEndEvent) {
            items += parseNode()
        }
        val end = next() as SequenceEndEvent
        val range = collectionRange(event, end, lastChildEnd = { items.last().rangeEnd })
        val (tag, anchor) = collectionPrefixes(event, firstChildStart = { items.first().rangeStart })
        val sequence = SnakeYamlSequence(
            trace = text.trace(range),
            tag = tag,
            anchor = anchor,
            items = items.map { it.node },
        )
        return ParsedNode(sequence, range.first, range.last)
    }

    /**
     * The range of a collection node. For flow collections, the events' marks wrap the whole construct
     * (including `{`/`[` and `}`/`]`). For block collections, the marks are empty, so the range spans
     * from the collection start (which is also the position of the first `-` item indicator or of the
     * tag/anchor prefixes, if any) to the end of the last child.
     */
    private fun collectionRange(
        start: CollectionStartEvent,
        end: CollectionEndEvent,
        lastChildEnd: () -> Int,
    ): IntRange = if (start.isFlow) {
        // Flow collection marks wrap the whole construct, including empty ones like `{}`/`[]`
        markRange(start.startMark.index, end.endMark.index)
    } else {
        // Block collections always have at least one child
        text.markOffset(start.startMark.index)..lastChildEnd()
    }

    private fun parseKeyValue(): SnakeYamlKeyValue {
        val key = parseNode()
        val value = parseNode()
        val kvRange = key.rangeStart..value.rangeEnd
        return SnakeYamlKeyValue(text.trace(kvRange), key.node, value.node, kvRange.first, kvRange.last)
    }

    private data class NodePrefixes(
        val tag: YamlTag?,
        val anchor: YamlAnchor?,
        /**
         * The offset where the node content starts - after the tag and anchor prefixes, if any.
         */
        val contentStart: Int,
    )

    /**
     * Parses the optional tag and anchor prefixes of the node. SnakeYaml returns no dedicated marks
     * for the tag and anchor tokens, so they are searched in the text window instead: for scalars,
     * the window is the node's event span. For collections, the span of the start event is empty
     * (block style) or doesn't cover the content (flow style), so the window extends up to the
     * first child.
     */
    private fun parsePrefixes(anchor: String?, tag: String?, windowStart: Int, windowEnd: Int): NodePrefixes {
        var parsedTag: YamlTag? = null
        var parsedAnchor: YamlAnchor? = null
        var i = windowStart
        while (i < windowEnd) {
            when {
                raw[i] == '!' && tag != null && parsedTag == null -> {
                    val tokenEnd = tagTokenEnd(i, windowEnd)
                    parsedTag = SnakeYamlTag(raw.substring(i, tokenEnd), text.trace(i..tokenEnd))
                    i = skipInlineWhitespace(tokenEnd, windowEnd)
                }

                raw[i] == '&' && anchor != null && parsedAnchor == null -> {
                    val anchorEnd = i + 1 + anchor.length
                    parsedAnchor = SnakeYamlAnchor(text.trace(i..anchorEnd))
                    i = skipInlineWhitespace(anchorEnd, windowEnd)
                }

                else -> return NodePrefixes(parsedTag, parsedAnchor, i)
            }
        }
        return NodePrefixes(parsedTag, parsedAnchor, i)
    }

    /**
     * The tag/anchor prefixes of a collection sit between the collection start and its first child.
     * For empty flow collections, the start event span itself is the window.
     */
    private fun collectionPrefixes(event: CollectionStartEvent, firstChildStart: () -> Int): NodePrefixes =
        parsePrefixes(
            anchor = event.anchor,
            tag = event.tag,
            windowStart = text.markOffset(event.startMark.index),
            windowEnd = if (event.isFlow) text.markOffset(event.endMark.index) else firstChildStart(),
        )

    /**
     * The exclusive end offset of the tag token that starts at [start].
     */
    private fun tagTokenEnd(start: Int, windowEnd: Int): Int {
        var i = start
        while (i < windowEnd && !raw[i].isWhitespace() && raw[i] != '&') i++
        return i
    }

    private fun skipInlineWhitespace(position: Int, windowEnd: Int): Int {
        var i = position
        while (i < windowEnd && (raw[i] == ' ' || raw[i] == '\t')) i++
        return i
    }

    /**
     * The raw text range of the given pair of SnakeYaml mark offsets.
     */
    private fun markRange(startMark: Int, endMark: Int): IntRange =
        text.markOffset(startMark)..text.markOffset(endMark)
}

private class SnakeYamlScalar(
    private val text: SnakeYamlText,
    override val textValue: String,
    override val isLiteral: Boolean,
    /**
     * The raw text range of the scalar token (including the quotes for quoted ones, if any):
     * [IntRange.first] is inclusive, [IntRange.last] is the exclusive end.
     */
    private val range: IntRange,
    override val tag: YamlTag?,
    override val anchor: YamlAnchor?,
    offsetsFactory: () -> SnakeYamlScalarOffsets?,
) : YamlValue.Scalar {

    private val offsets: SnakeYamlScalarOffsets? by lazy(offsetsFactory)

    override val trace: FileWithRangeTrace get() = text.trace(range)

    override fun asPreciseTrace(rangeInTextValue: IntRange): Trace =
        offsets?.mapToRawRange(rangeInTextValue)?.let { text.trace(it) } ?: trace
}

private class SnakeYamlSequence(
    override val trace: FileWithRangeTrace,
    override val tag: YamlTag?,
    override val anchor: YamlAnchor?,
    override val items: List<YamlValue>,
) : YamlValue.Sequence

private class SnakeYamlMapping(
    override val trace: FileWithRangeTrace,
    override val tag: YamlTag?,
    override val anchor: YamlAnchor?,
    override val keyValues: List<YamlKeyValue>,
) : YamlValue.Mapping

private class SnakeYamlAlias(
    override val trace: FileWithRangeTrace,
) : YamlValue.Alias {
    override val tag: YamlTag? get() = null
    override val anchor: YamlAnchor? get() = null
}

private class SnakeYamlMissing(
    private val text: SnakeYamlText,
    override val tag: YamlTag?,
    override val anchor: YamlAnchor?,
    val range: IntRange,
) : YamlValue.Missing {
    override val trace: FileWithRangeTrace get() = text.trace(range)
}

private class SnakeYamlKeyValue(
    override val trace: FileWithRangeTrace,
    override val key: YamlValue,
    override val value: YamlValue,
    val rangeStart: Int,
    val rangeEnd: Int,
) : YamlKeyValue

private class SnakeYamlTag(
    override val text: String,
    override val trace: FileWithRangeTrace,
) : YamlTag

private class SnakeYamlAnchor(
    override val trace: FileWithRangeTrace,
) : YamlAnchor
