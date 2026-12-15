/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.catalogs

import org.jetbrains.amper.frontend.FileContentProvider
import org.jetbrains.amper.frontend.FileVersionCatalog
import org.jetbrains.amper.frontend.VersionCatalog
import org.jetbrains.amper.frontend.api.FileWithRangeTraceImpl
import org.jetbrains.amper.frontend.api.TraceableString
import org.jetbrains.amper.frontend.asBuildProblemSource
import org.jetbrains.amper.frontend.project.ProjectDiagnosticId
import org.jetbrains.amper.frontend.reportBundleError
import org.jetbrains.amper.problems.reporting.Position
import org.jetbrains.amper.problems.reporting.ProblemReporter
import org.jetbrains.amper.problems.reporting.SourceRange
import org.jetbrains.amper.problems.reporting.TextPositions
import org.tomlj.Toml
import org.tomlj.TomlInvalidTypeException
import org.tomlj.TomlParseResult
import org.tomlj.TomlPosition
import org.tomlj.TomlTable
import java.nio.file.Path

private class TomlCatalog(
    override val location: Path,
    private val libraries: Map<String, TomlLibraryDefinition>,
) : FileVersionCatalog {
    override val entries: Map<String, TraceableString>
        get() = libraries.map {
            val definition = it.value
            it.key to TraceableString(definition.libraryString, trace = definition.trace)
        }.toMap()
}

private class TomlLibraryDefinition(
    val libraryString: String,
    val trace: FileWithRangeTraceImpl,
)

/**
 * A Gradle compliant version catalog, that supports only:
 * 1. `[versions]` and `[libraries]` sections, no `[plugins]` or `[bundles]`
 * 2. versions or version refs, no version constraints
 * 3. the Gradle library declaration styles: a `group:name:version` string, an inline table
 *    (`my-lib = { module = "..." }`), a dotted declaration (`my-lib.module = "..."`), or a
 *    `[libraries.my-lib]` sub-table
 */
internal fun parseGradleVersionCatalog(
    catalogFile: Path,
    contentProvider: FileContentProvider,
    problemReporter: ProblemReporter? = null,
): VersionCatalog? {
    val content = contentProvider.getContent(catalogFile) ?: return null
    // tomlj doesn't strip BOM, so we strip it manually before parsing.
    // The positions in the stripped text are used for the traces as well.
    val text = content.removePrefix("﻿")
    val parseResult = Toml.parse(text)
    val catalogText = CatalogText(catalogFile, text)
    reportTomlErrors(parseResult, catalogFile, problemReporter)
    val librariesTable = parseResult.get("libraries") as? TomlTable ?: return null
    val versionsTable = parseResult.get("versions") as? TomlTable

    fun String.normalizeLibraryKey() = "libs." + replace("-", ".").replace("_", ".")

    val libraries = buildMap {
        for (key in librariesTable.keySet()) {
            val keyPath = [key]
            val position = librariesTable.inputPositionOf(keyPath) ?: continue
            val start = catalogText.offsetAt(position)
            val end = catalogText.keyTokenEndAt(start)
            val value = librariesTable.getInlineNotation(keyPath, versionsTable) ?: continue
            put(
                key.normalizeLibraryKey(),
                TomlLibraryDefinition(value, catalogText.traceAt(start..end))
            )
        }
    }
    return TomlCatalog(catalogFile, libraries)
}

/**
 * Reports each TOML syntax error of the [parseResult] with its position in the catalog file to the
 * given [problemReporter], if there is one.
 */
private fun reportTomlErrors(
    parseResult: TomlParseResult,
    file: Path,
    problemReporter: ProblemReporter?,
) {
    if (problemReporter == null) return
    for (error in parseResult.errors()) {
        val errorPosition = error.position()
        val position = Position(errorPosition.line() - 1, errorPosition.column() - 1)
        val source = FileWithRangeTraceImpl(file, SourceRange(position, position))

        problemReporter.reportBundleError(
            source = source.asBuildProblemSource(),
            diagnosticId = ProjectDiagnosticId.MalformedProjectLibraryCatalog,
            messageKey = "project.library.catalog.malformed",
            error.message,
        )
    }
}

/**
 * The text of a TOML catalog file: converts the tomlj positions into text offsets, computes the ends
 * of the key tokens, and builds the traces, all on a single index of the line starts.
 */
private class CatalogText(
    private val file: Path,
    private val text: String,
) {
    private val lines: TextPositions = TextPositions(text)

    /**
     * The 0-based text offset of the given tomlj [position] (1-based line and column).
     */
    fun offsetAt(position: TomlPosition): Int {
        val lineStart = lines.getLineStartOffset(position.line() - 1) ?: return text.length
        return (lineStart + position.column() - 1).coerceAtMost(text.length)
    }

    /**
     * The trace of the given [range] of offsets in the [text] ([IntRange.first] is inclusive,
     * [IntRange.last] is the exclusive end).
     */
    fun traceAt(range: IntRange): FileWithRangeTraceImpl = FileWithRangeTraceImpl(
        file = file,
        range = SourceRange(
            start = lines.positionAt(range.first),
            end = lines.positionAt(range.last),
        ),
    )

    /**
     * The offset just after the key token that starts at the given [start] offset:
     * either a quoted key or a bare key.
     */
    fun keyTokenEndAt(start: Int): Int = when (val quote = text.getOrNull(start)) {
        '\'', '"' -> quotedKeyEndAt(start, quote)
        else -> bareKeyEndAt(start)
    }

    private fun bareKeyEndAt(start: Int): Int {
        var index = start
        while (index < text.length && text[index].isBareKeyChar()) index++
        return index
    }

    /**
     * The offset just after the closing [quote] of the key that starts at [start],
     * or the offset of the end of the line if there is no closing quote.
     */
    private fun quotedKeyEndAt(start: Int, quote: Char): Int {
        var index = start + 1
        while (index < text.length) {
            val c = text[index]
            when {
                // Keys don't span lines: the syntax error should have been reported by tomlj
                c == '\n' -> return index
                // In basic strings, a backslash escapes the next char, so it can't close the quote
                quote == '"' && c == '\\' -> index += 2
                c == quote -> return index + 1
                else -> index++
            }
        }
        return index
    }
}

/**
 * Whether the char is allowed in a bare TOML key.
 */
private fun Char.isBareKeyChar(): Boolean =
    this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' || this == '-' || this == '_'

/**
 * Get the `group:name:version` notation of the given library entry, or `null` if it can't be read:
 *
 * * `my-lib = "com.mycompany:mylib:1.4"`
 * * `my-lib = { module = "com.mycompany:mylib", version = "1.4" }`
 * * `my-lib = { module = "com.mycompany:mylib", version.ref = "my-version" }` — resolved via [versionsTable]
 * * `my-lib.module = "com.mycompany:mylib"` + `my-lib.version.ref = "my-version"` — the dotted style creates
 * the same nested tables as the inline-table style
 */
// TODO: Add simple diagnostics for incorrect semantics
private fun TomlTable.getInlineNotation(keyPath: List<String>, versionsTable: TomlTable?): String? {
    return when (val libraryValue = get(keyPath)) {
        is String -> libraryValue
        is TomlTable -> try {
            val version = libraryValue.get("version") as? String
            val versionRef = (libraryValue.get("version") as? TomlTable)?.get("ref") as? String

            val module = libraryValue.get("module") as? String
            val group = libraryValue.get("group") as? String
            val name = libraryValue.get("name") as? String

            val finalModuleName = when {
                module != null -> module
                group != null && name != null -> "$group:$name"
                else -> null
            } ?: return null

            // The version might come from BOM
            if (version == null && versionRef == null) return finalModuleName

            val finalVersion = when {
                version != null -> version
                else -> versionsTable?.get(versionRef) as? String
            } ?: return null

            "$finalModuleName:$finalVersion"
        } catch (_: TomlInvalidTypeException) {
            // TODO: Diagnostic?
            return null
        }

        else -> null
    }
}
