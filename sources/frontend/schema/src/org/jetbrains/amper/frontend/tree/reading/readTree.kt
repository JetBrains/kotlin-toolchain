/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.tree.reading

import org.jetbrains.amper.core.UsedInIdePlugin
import org.jetbrains.amper.frontend.FileContentProvider
import org.jetbrains.amper.frontend.api.FileTraceImpl
import org.jetbrains.amper.frontend.api.FileWithRangeTraceImpl
import org.jetbrains.amper.frontend.contexts.Context
import org.jetbrains.amper.frontend.contexts.Contexts
import org.jetbrains.amper.frontend.project.AmperFrontendProjectRoot
import org.jetbrains.amper.frontend.tree.MappingNode
import org.jetbrains.amper.frontend.tree.TreeDiagnosticId
import org.jetbrains.amper.frontend.tree.diagnoseDeprecatedDeclarations
import org.jetbrains.amper.frontend.tree.diagnoseUnknownProperties
import org.jetbrains.amper.frontend.tree.swiftpm.diagnoseTestOnlySwiftPMDependencies
import org.jetbrains.amper.frontend.types.SchemaObjectDeclaration
import org.jetbrains.amper.frontend.types.SchemaType
import org.jetbrains.amper.problems.reporting.ProblemReporter
import java.nio.file.Path
import kotlin.io.path.absolute

/**
 * Read a tree from the given [file], using the [declaration] as the schema.
 *
 * The file is read via the [contentProvider] and parsed only once per [yamlCache].
 * The tree is then built on top of the cached document to avoid reparsing in case when different trees
 * should be built from a single document.
 * For example, a module file is read both for the minimal module and for the full module tree,
 * so the callers that read the same files several times share one cache instance.
 *
 * @param unknownPropertiesMode whether to report unknown properties inside object mappings.
 * @param referenceParsingMode how to treat Amper references (`${...}`) syntax in the file. See [ReferencesParsingMode].
 * @param parseContexts whether to treat `@<id>` at the end of the object keys as contexts.
 * @param contexts the contexts of the whole file, e.g., a template context.
 * @param yamlCache the cache of the parsed YAML documents, shared by all the files that are read with it.
 */
@UsedInIdePlugin
context(
    _: ProblemReporter,
    contentProvider: FileContentProvider,
    projectRoot: AmperFrontendProjectRoot,
    yamlCache: YamlDocumentsCache,
)
fun readTree(
    file: Path,
    declaration: SchemaObjectDeclaration,
    vararg contexts: Context,
    unknownPropertiesMode: UnknownPropertiesParsingMode = UnknownPropertiesParsingMode.BestEffortAndReport,
    referenceParsingMode: ReferencesParsingMode = ReferencesParsingMode.IgnoreButWarn,
    parseContexts: Boolean = true,
): MappingNode {
    val type = declaration.toType()
    val rootContexts = contexts.toSet()
    val config = parsingConfig(file, unknownPropertiesMode, referenceParsingMode, parseContexts)
    // The content is only read on a cache miss, so a cached file is not read again. Malformed files
    // are not cached, so every read of such a file reads and parses it anew and reports the problem.
    val yamlDocuments = yamlCache.getOrLoad(file) {
        val content = contentProvider.getContent(file)
            // Unreadable files fall back to empty content as reading the project model must not throw
            ?: ""
        parseYamlOrReport(content, file)
    } ?: return emptyTree(file, type, rootContexts)
    reportUnsupportedSubsequentDocuments(yamlDocuments, file)
    return context(config, rootContexts) {
        yamlDocuments.root?.let { parseFileRoot(root = it, type = type) }
    } ?: emptyTree(file, type, rootContexts)
}

/**
 * The empty tree that is read when the file content cannot be read as a tree at all:
 * no properties, the trace pointing to the file itself.
 */
private fun emptyTree(file: Path, type: SchemaType.ObjectType, rootContexts: Set<Context>) =
    MappingNode([], type.declaration, FileTraceImpl(file), rootContexts)

context(projectRoot: AmperFrontendProjectRoot)
private fun parsingConfig(
    file: Path,
    unknownPropertiesMode: UnknownPropertiesParsingMode,
    referenceParsingMode: ReferencesParsingMode,
    parseContexts: Boolean,
): ParsingConfig = ParsingConfig(
    rootPath = projectRoot.path,
    basePath = file.absolute().parent,
    unknownPropertiesMode = unknownPropertiesMode,
    supportContexts = parseContexts,
    referenceParsingMode = referenceParsingMode,
)

/**
 * Parses the [text] as YAML documents, or reports the [TreeDiagnosticId.MalformedYaml] problem
 * and returns null if the text can't be parsed at all.
 */
context(_: ProblemReporter)
private fun parseYamlOrReport(text: String, file: Path): SnakeYamlDocuments? =
    try {
        parseSnakeYamlDocuments(text, file)
    } catch (e: SnakeYamlParseException) {
        reportParsing(
            FileWithRangeTraceImpl(file, e.range),
            TreeDiagnosticId.MalformedYaml,
            "validation.structure.malformed",
            e.message,
        )
        null
    }

/**
 * Reports the documents that follow the first one, as they are not supported.
 */
context(_: ProblemReporter)
private fun reportUnsupportedSubsequentDocuments(documents: SnakeYamlDocuments, file: Path) {
    documents.subsequentDocumentRanges.firstOrNull()?.let { range ->
        reportParsing(
            FileWithRangeTraceImpl(file, range),
            TreeDiagnosticId.MultipleYAMLDocumentsAreNotSupported,
            "validation.structure.unsupported.multiple.documents",
        )
    }
}

internal class ParsingConfig(
    val rootPath: Path,
    val basePath: Path,
    val unknownPropertiesMode: UnknownPropertiesParsingMode,
    val referenceParsingMode: ReferencesParsingMode,
    val supportContexts: Boolean,
)

/**
 * The backend-agnostic part of reading a file: parses the given root [value] into a tree
 * and runs the tree-level reading diagnostics on it.
 */
context(_: Contexts, config: ParsingConfig, _: ProblemReporter)
private fun parseFileRoot(
    root: YamlValue,
    type: SchemaType.ObjectType,
): MappingNode? {
    val parsedNode = parseNode(root, type)
    diagnoseTestOnlySwiftPMDependencies(parsedNode)
    if (config.reportUnknownProperties) {
        diagnoseUnknownProperties(parsedNode)
    }
    diagnoseDeprecatedDeclarations(parsedNode)
    return parsedNode as? MappingNode?
}

enum class ReferencesParsingMode {
    /**
     * Neither parse/nor diagnose references.
     */
    Ignore,

    /**
     * Parse and fully validate references.
     */
    Parse,

    /**
     * We do not parse references as in "yield ReferenceTreeValue", but we diagnose them with warnings.
     * Suited for files where references are not yet supported but planned.
     */
    IgnoreButWarn,
}

enum class UnknownPropertiesParsingMode {
    /**
     * Do not include unknown properties in the tree and do not report them.
     */
    SkipSilently,

    /**
     * Parse unknown properties on the best effort basis but do not report them.
     */
    BestEffortSilently,

    /**
     * Parse unknown properties on the best effort basis and report them.
     */
    BestEffortAndReport,
}
