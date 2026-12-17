/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.compose.resources

import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.MUTABLE_MAP
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.asClassName
import java.io.File
import java.nio.file.Path
import java.util.*
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.name
import kotlin.io.path.relativeTo

/**
 * Generates resource accessors as extension methods to the objects inside the `Res` class.
 *
 * This is intended to be generated into every platform-specific source set.
 *
 * Depends on the results of [prepareResources].
 *
 * @param packageName kotlin package name to generate the code in.
 * @param makeAccessorsPublic if `true` then the code is public, `internal` otherwise.
 * @param qualifier a source set specific string to be used in the converted resources file names
 *  internally. Must be consistent with the value passed to [prepareResources].
 * @param packagingDir is a relative path for resource packaging to be used to load resources at runtime.
 * @param generateResourceContentHashAnnotation if `true` then the accessors are annotated with `@ResourceContentHash`,
 *  which holds a hash of the content of the resource. A client such as Compose Hot Reload can use it to determine
 *  whether the content of a resource has changed. The annotation is only available since Compose 1.10.0.
 * @param preparedResourcesDirectory the output directory of the [prepareResources] step.
 * @param outputSourceDirectory the generated source directory; the package directories hierarchy will be created in the
 *  directory if needed.
 */
fun generateResourceAccessors(
    packageName: String,
    qualifier: String,
    packagingDir: String,
    makeAccessorsPublic: Boolean,
    generateResourceContentHashAnnotation: Boolean,
    preparedResourcesDirectory: Path,
    outputSourceDirectory: Path,
    resClassName: String,
) {
    val dirs = preparedResourcesDirectory.toFile().listNotHiddenFiles()

    dirs.forEach { f ->
        if (!f.isDirectory) {
            error("${f.name} is not directory! Raw files should be placed in " +
                    "'${preparedResourcesDirectory.name}/files' directory.")
        }
    }

    //type -> id -> resource item
    val resources: Map<ResourceType, Map<String, List<ResourceItem>>> = dirs
        .flatMap { dir ->
            dir.listNotHiddenFiles()
                .mapNotNull { it.fileToResourceItems(preparedResourcesDirectory) }
                .flatten()
        }
        .groupBy { it.type }
        .mapValues { [_, items] -> items.groupBy { it.name } }

    getAccessorsSpecs(
        resources = resources,
        packageName = packageName,
        sourceSetName = qualifier,
        moduleDir = packagingDir,
        isPublic = makeAccessorsPublic,
        resClassName = resClassName,
        generateResourceContentHashAnnotation = generateResourceContentHashAnnotation,
    ).forEach { it.writeTo(outputSourceDirectory) }
}

// We need to divide accessors by different files because
//
// if all accessors are generated in a single object
// then a build may fail with: org.jetbrains.org.objectweb.asm.MethodTooLargeException: Method too large: Res$drawable.<clinit> ()V
// e.g. https://github.com/JetBrains/compose-multiplatform/issues/4285
//
// if accessor initializers are extracted from the single object but located in the same file
// then a build may fail with: org.jetbrains.org.objectweb.asm.ClassTooLargeException: Class too large: Res$drawable
private const val ITEMS_PER_FILE_LIMIT = 100

private fun getAccessorsSpecs(
    //type -> id -> items
    resources: Map<ResourceType, Map<String, List<ResourceItem>>>,
    packageName: String,
    sourceSetName: String,
    moduleDir: String,
    isPublic: Boolean,
    resClassName: String,
    generateResourceContentHashAnnotation: Boolean,
): List<FileSpec> {
    val resModifier = if (isPublic) KModifier.PUBLIC else KModifier.INTERNAL
    val files = mutableListOf<FileSpec>()

    //we need to sort it to generate the same code on different platforms
    sortResources(resources).forEach { [type, idToResources] ->
        val chunks = idToResources.keys.chunked(ITEMS_PER_FILE_LIMIT)

        chunks.forEachIndexed { index, ids ->
            files.add(
                getChunkFileSpec(
                    type,
                    "${type.accessorName.uppercaseFirstChar()}$index.$sourceSetName",
                    sourceSetName.uppercaseFirstChar() + type.accessorName.uppercaseFirstChar() + index,
                    packageName,
                    moduleDir,
                    resModifier,
                    idToResources.subMap(ids.first(), true, ids.last(), true),
                    resClassName,
                    generateResourceContentHashAnnotation,
                )
            )
        }
    }

    return files
}

private fun getChunkFileSpec(
    type: ResourceType,
    fileName: String,
    chunkClassName: String,
    packageName: String,
    moduleDir: String,
    resModifier: KModifier,
    idToResources: Map<String, List<ResourceItem>>,
    resClassName: String,
    generateResourceContentHashAnnotation: Boolean,
): FileSpec {
    return FileSpec.builder(packageName, fileName).also { chunkFile ->
        chunkFile.addAnnotation(
            AnnotationSpec.builder(ClassName("kotlin", "OptIn"))
                .addMember("%T::class", internalAnnotationClass)
                .build()
        )

        chunkFile.addProperty(
            PropertySpec.builder("MD", String::class)
                .addModifiers(KModifier.PRIVATE, KModifier.CONST)
                .initializer("%S", moduleDir)
                .build()
        )

        idToResources.forEach { [resName, items] ->
            val initializer = CodeBlock.builder()
                .beginControlFlow("lazy {")
                .apply {
                    if (type.requiresKeyName()) {
                        add("%T(%S, %S, setOf(\n", type.getClassName(), "$type:$resName", resName)
                    } else {
                        add("%T(%S, setOf(\n", type.getClassName(), "$type:$resName")
                    }
                    items.forEach { item ->
                        add("  %T(setOf(", resourceItemClass)
                        addQualifiers(item)
                        add("), ")
                        //file separator should be '/' on all platforms
                        add("\"${'$'}{MD}${item.path.invariantSeparatorsPathString}\", ${item.offset}, ${item.size}")
                        add("),\n")
                    }
                    add("))\n")
                }
                .endControlFlow()
                .build()

            val accessorBuilder = PropertySpec.builder(resName, type.getClassName(), resModifier)
                .receiver(ClassName(packageName, resClassName, type.accessorName))
                .delegate(initializer)
            if (generateResourceContentHashAnnotation) {
                accessorBuilder.addAnnotation(
                    AnnotationSpec.builder(resourceContentHashAnnotationClass)
                        .useSiteTarget(AnnotationSpec.UseSiteTarget.DELEGATE)
                        .addMember("%L", items.fold(0) { acc, item -> ((acc * 31) + item.contentHash) })
                        .build()
                )
            }
            chunkFile.addProperty(accessorBuilder.build())
        }

        //__collect${chunkClassName}Resources function
        chunkFile.addFunction(
            FunSpec.builder("_collect${chunkClassName}Resources")
                .addAnnotation(internalAnnotation)
                .addModifiers(KModifier.INTERNAL)
                .addParameter(
                    "map",
                    MUTABLE_MAP.parameterizedBy(String::class.asClassName(), type.getClassName())
                )
                .also { collectFun ->
                    idToResources.keys.forEach { resName ->
                        collectFun.addStatement("map.put(%S, %N.%N.%N)", resName, resClassName, type.accessorName, resName)
                    }
                }
                .build()
        )
    }.build()
}

private fun File.fileToResourceItems(
    relativeTo: Path
): List<ResourceItem>? {
    val file = this
    val dirName = file.parentFile.name ?: return null
    val typeAndQualifiers = dirName.split("-")
    if (typeAndQualifiers.isEmpty()) return null

    val typeString = typeAndQualifiers.first().lowercase()
    val qualifiers = typeAndQualifiers.drop(1)
    val path = file.toPath().relativeTo(relativeTo)

    if (typeString == "string") {
        error("Forbidden directory name '$dirName'! String resources should be declared in 'values/strings.xml'.")
    }

    if (typeString == "files") {
        if (qualifiers.isNotEmpty()) error("The 'files' directory doesn't support qualifiers: '$dirName'.")
        return null
    }

    if (typeString == "values" && file.extension.equals(CONVERTED_RESOURCE_EXT, true)) {
        return getValueResourceItems(file, qualifiers, path)
    }

    val type = ResourceType.fromString(typeString) ?: error("Unknown resource type: '$typeString'.")
    return listOf(
        ResourceItem(
            type,
            qualifiers,
            file.nameWithoutExtension.asUnderscoredIdentifier(),
            path,
            file.resourceContentHash()
        )
    )
}

private fun getValueResourceItems(dataFile: File, qualifiers: List<String>, path: Path): List<ResourceItem> {
    val result = mutableListOf<ResourceItem>()
    dataFile.bufferedReader().use { f ->
        var offset = 0L
        var line: String? = f.readLine()
        while (line != null) {
            val size = line.encodeToByteArray().size

            //first line is meta info
            if (offset > 0) {
                result.add(getValueResourceItem(line, offset, size.toLong(), qualifiers, path))
            }

            offset += size + 1 // "+1" for newline character
            line = f.readLine()
        }
    }
    return result
}

private fun getValueResourceItem(
    recordString: String,
    offset: Long,
    size: Long,
    qualifiers: List<String>,
    path: Path
): ResourceItem {
    val record = ValueResourceRecord.createFromString(recordString)
    return ResourceItem(
        record.type,
        qualifiers,
        record.key.asUnderscoredIdentifier(),
        path,
        record.content.hashCode(),
        offset,
        size
    )
}

private fun sortResources(
    resources: Map<ResourceType, Map<String, List<ResourceItem>>>
): TreeMap<ResourceType, TreeMap<String, List<ResourceItem>>> {
    val result = TreeMap<ResourceType, TreeMap<String, List<ResourceItem>>>()
    resources
        .forEach { [type, items] ->
            val typeResult = TreeMap<String, List<ResourceItem>>()
            items
                .forEach { [name, resItems] ->
                    typeResult[name] = resItems.sortedBy { it.path }
                }
            result[type] = typeResult
        }
    return result
}

private fun ResourceType.requiresKeyName() =
    this in setOf(ResourceType.STRING, ResourceType.STRING_ARRAY, ResourceType.PLURAL_STRING)

private val resourceItemClass = ClassName("org.jetbrains.compose.resources", "ResourceItem")

private val internalAnnotation = AnnotationSpec.builder(internalAnnotationClass).build()

private val resourceContentHashAnnotationClass = ClassName("org.jetbrains.compose.resources", "ResourceContentHash")

private val languageRegex = Regex("[a-z]{2,3}") // ISO 639
private val scriptRegex = Regex("[A-Z][a-z]{3}") // ISO 15924
private val regionAlpha2Regex = Regex("[A-Z]{2}") // ISO 3166-1 alpha-2
private val regionNumericRegex = Regex("[0-9]{3}") // UN M.49
private val androidRegionRegex = Regex("r[A-Z]{2}|r[0-9]{3}") // Android `r` prefix

private fun CodeBlock.Builder.addQualifiers(resourceItem: ResourceItem): CodeBlock.Builder {
    val languageQualifier = ClassName("org.jetbrains.compose.resources", "LanguageQualifier")
    val scriptQualifier = ClassName("org.jetbrains.compose.resources", "ScriptQualifier")
    val regionQualifier = ClassName("org.jetbrains.compose.resources", "RegionQualifier")
    val themeQualifier = ClassName("org.jetbrains.compose.resources", "ThemeQualifier")
    val densityQualifier = ClassName("org.jetbrains.compose.resources", "DensityQualifier")

    val qualifiersMap = mutableMapOf<ClassName, String>()

    fun saveQualifier(className: ClassName, qualifier: String) {
        qualifiersMap[className]?.let {
            error("${resourceItem.path} contains repetitive qualifiers: '$it' and '$qualifier'.")
        }
        qualifiersMap[className] = qualifier
    }

    var bcpConsumed = false

    resourceItem.qualifiers.forEachIndexed { index, q ->
        when (q) {
            "light",
            "dark" -> {
                saveQualifier(themeQualifier, q)
            }

            "mdpi",
            "hdpi",
            "xhdpi",
            "xxhdpi",
            "xxxhdpi",
            "ldpi" -> {
                saveQualifier(densityQualifier, q)
            }

            else -> when {
                q.startsWith("b+") -> {
                    if (index != 0) {
                        error("BCP 47 'b+' segment must be the first qualifier in '${resourceItem.path}'.")
                    }
                    val [language, script, region] = expandBcpQualifier(q, resourceItem.path)
                    language?.let { saveQualifier(languageQualifier, it) }
                    script?.let { saveQualifier(scriptQualifier, it) }
                    region?.let { saveQualifier(regionQualifier, it) }
                    bcpConsumed = true
                }

                q.matches(languageRegex) -> {
                    if (bcpConsumed) {
                        error("Locale qualifier '$q' cannot follow a BCP 47 segment in '${resourceItem.path}'.")
                    }
                    saveQualifier(languageQualifier, q)
                }

                q.matches(androidRegionRegex) -> {
                    if (bcpConsumed) {
                        error("Locale qualifier '$q' cannot follow a BCP 47 segment in '${resourceItem.path}'.")
                    }
                    saveQualifier(regionQualifier, q)
                }

                q.matches(scriptRegex) -> {
                    error("Script qualifier '$q' must be inside a BCP 47 segment in '${resourceItem.path}'.")
                }

                else -> error("${resourceItem.path} contains unknown qualifier: '$q'.")
            }
        }
    }

    qualifiersMap[themeQualifier]?.let { q -> add("%T.${q.uppercase()}, ", themeQualifier) }
    qualifiersMap[densityQualifier]?.let { q -> add("%T.${q.uppercase()}, ", densityQualifier) }
    qualifiersMap[languageQualifier]?.let { q -> add("%T(\"$q\"), ", languageQualifier) }

    val lang = qualifiersMap[languageQualifier]
    val languageIdx = lang?.let { resourceItem.qualifiers.indexOf(it) } ?: -1

    qualifiersMap[scriptQualifier]?.let { q ->
        if (lang == null) {
            error("Script qualifier must be used only with language.\nFile: ${resourceItem.path}")
        }
        val scriptIdx = resourceItem.qualifiers.indexOf(q)
        if (scriptIdx >= 0 && scriptIdx <= languageIdx) {
            error("Script qualifier must be declared after language: '$lang-$q'.\nFile: ${resourceItem.path}")
        }
        add("%T(\"$q\"), ", scriptQualifier)
    }

    qualifiersMap[regionQualifier]?.let { q ->
        if (lang == null) {
            error("Region qualifier must be used only with language.\nFile: ${resourceItem.path}")
        }
        val regionCode = q.removePrefix("r")
        val regionIdx = resourceItem.qualifiers.indexOf(q)
        if (regionIdx >= 0 && regionIdx <= languageIdx) {
            error("Region qualifier must be declared after language: '$lang-$q'.\nFile: ${resourceItem.path}")
        }
        add("%T(\"$regionCode\"), ", regionQualifier)
    }

    return this
}

private fun expandBcpQualifier(segment: String, path: Path): Triple<String?, String?, String?> {
    val subtags = segment.removePrefix("b+").split("+")
    var language: String? = null
    var script: String? = null
    var region: String? = null
    var lastKind = -1
    for ([index, subtag] in subtags.withIndex()) {
        val kind = when {
            subtag.matches(languageRegex)      -> 0
            subtag.matches(scriptRegex)        -> 1
            subtag.matches(regionAlpha2Regex)  -> 2
            subtag.matches(regionNumericRegex) -> 2
            else -> error("Malformed BCP 47 subtag '$subtag' in '$path'.")
        }
        if (index == 0 && kind != 0) {
            error("BCP 47 segment must start with a language subtag in '$path'.")
        }
        if (kind <= lastKind) {
            error("BCP 47 subtags must follow language -> script -> region order in '$path'.")
        }
        when (kind) {
            0 -> language = subtag
            1 -> script = subtag
            2 -> region = "r$subtag"
        }
        lastKind = kind
    }
    return Triple(language, script, region)
}
