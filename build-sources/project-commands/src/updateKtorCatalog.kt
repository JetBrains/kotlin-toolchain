/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

@file:Suppress("ReplacePrintlnWithLogging")

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.apache.maven.artifact.versioning.ComparableVersion
import org.jetbrains.amper.plugins.ExecutionAvoidance
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.TaskAction
import utils.fetchContent
import utils.replaceFileText
import java.nio.file.Path
import kotlin.io.path.div
import kotlin.io.path.readText

private const val mavenCentralUrl = "https://repo.maven.apache.org/maven2"
private const val generatedKtorCatalogStart = "// BEGIN GENERATED KTOR CATALOG"
private const val generatedKtorCatalogEnd = "// END GENERATED KTOR CATALOG"
private const val ktorCatalogIndent = "    "
private const val ktor300 = "3.0.0"
private const val firstPublishedKtorCatalogMinor = 2
private val ktorGuardVersionRegex =
    Regex("""if \(ComparableVersion\(ktorVersion\.value\) >= ComparableVersion\("([^"]+)"\)\)""")
private val ktorCatalogKeyRegex = Regex("""put\("(ktor\.[^"]+)"""")

/**
 * Adds the libraries introduced in Ktor catalogs released after the latest version guard of the generated Ktor catalog
 * region, up to the default Ktor version. Existing entries and guards are left untouched.
 *
 * Libraries are only considered new if they are absent from the Ktor catalog of the latest guard version, so entries
 * that were manually pruned from the generated region are not added back.
 */
@TaskAction(ExecutionAvoidance.Disabled)
fun updateKtorCatalog(
    @Input(inferTaskDependency = false) amperRootDir: Path,
    versions: Versions,
) {
    val targetVersion = versions.defaultsForUsers.ktor
    val catalogFile = amperRootDir / "sources/frontend/schema/src/org/jetbrains/amper/frontend/catalogs/ktorCatalog.kt"
    val region = generatedKtorCatalogRegion(catalogFile.readText())
    val existingKeys = ktorCatalogKeys(region)
    check(existingKeys.isNotEmpty()) { "The generated Ktor catalog region in $catalogFile has no entries" }

    val latestGuardVersion = latestKtorGuardVersion(region)
    val versionsToFetch = ktorCatalogVersionsToFetch(latestGuardVersion, targetVersion)
    if (versionsToFetch.isEmpty()) {
        println("The Ktor catalog is up to date: its latest guard $latestGuardVersion is not older than Ktor $targetVersion")
        return
    }

    val catalogVersions = [latestGuardVersion] + versionsToFetch
    println("Fetching Ktor catalogs: ${catalogVersions.joinToString()}")
    val catalogs = runBlocking { fetchKtorCatalogs(catalogVersions) }
    val newLibraries = newKtorLibrariesByVersion(
        existingKeys = existingKeys,
        baselineCatalog = catalogs.first().second,
        catalogs = catalogs.drop(1),
    )
    if (newLibraries.isEmpty()) {
        println("No new Ktor libraries since $latestGuardVersion")
        return
    }

    catalogFile.replaceFileText { source ->
        appendToGeneratedKtorCatalogRegion(source, renderKtorGuardBlocks(newLibraries))
    }
    newLibraries.forEach { versionLibraries ->
        println("Added Ktor ${versionLibraries.first} libraries: ${versionLibraries.second.joinToString { it.key }}")
    }
}

private suspend fun fetchKtorCatalogs(ktorVersions: List<String>): List<Pair<String, List<KtorCatalogLibrary>>> =
    coroutineScope {
        ktorVersions.map { version ->
            async(Dispatchers.IO) {
                val catalogUrl = "$mavenCentralUrl/io/ktor/ktor-version-catalog/$version/ktor-version-catalog-$version.toml"
                val libraries = parseKtorCatalogLibraries(fetchContent(catalogUrl))
                check(libraries.isNotEmpty()) { "No io.ktor libraries found in $catalogUrl" }
                version to libraries
            }
        }.awaitAll()
    }

internal fun ktorCatalogKeys(region: String): Set<String> =
    ktorCatalogKeyRegex.findAll(region).map { it.groupValues[1] }.toSet()

/**
 * Returns the highest version used in a `ktorVersion` guard of the [region], or 3.0.0 if there is no guard.
 */
internal fun latestKtorGuardVersion(region: String): String =
    ktorGuardVersionRegex.findAll(region)
        .map { it.groupValues[1] }
        .maxWithOrNull(compareBy { ComparableVersion(it) })
        ?: ktor300

/**
 * Returns, in ascending order, the `.0` release of each minor version after [latestGuardVersion] up to
 * [targetVersion], followed by [targetVersion] itself. Only versions newer than [latestGuardVersion] are returned.
 */
internal fun ktorCatalogVersionsToFetch(latestGuardVersion: String, targetVersion: String): List<String> {
    val guard = majorAndMinor(latestGuardVersion)
    val target = majorAndMinor(targetVersion)
    check(guard.first == 3 && target.first == 3 && guard.second >= firstPublishedKtorCatalogMinor) {
        "Unsupported Ktor versions $latestGuardVersion..$targetVersion: expected 3.x versions, with a latest guard of " +
                "3.$firstPublishedKtorCatalogMinor.0 or later (the first version with a published catalog)"
    }
    val minorReleases = (guard.second + 1..target.second).map { "3.$it.0" }
    return (minorReleases + targetVersion)
        .distinct()
        .filter { ComparableVersion(it) > ComparableVersion(latestGuardVersion) }
}

private fun majorAndMinor(version: String): Pair<Int, Int> {
    val versionParts = version.split('.')
    return versionParts[0].toInt() to versionParts[1].toInt()
}

/**
 * Groups the libraries that are neither in [existingKeys] nor in the [baselineCatalog] (the catalog of the latest guard
 * version) by the oldest of the [catalogs] (sorted in ascending version order) that contains them.
 * Versions without new libraries are omitted.
 */
internal fun newKtorLibrariesByVersion(
    existingKeys: Set<String>,
    baselineCatalog: List<KtorCatalogLibrary>,
    catalogs: List<Pair<String, List<KtorCatalogLibrary>>>,
): List<Pair<String, List<KtorCatalogLibrary>>> =
    catalogs.mapIndexed { index, catalog ->
        val previousLibraries = baselineCatalog + catalogs.take(index).flatMap { it.second }
        val knownKeys = existingKeys + previousLibraries.map { it.key }
        catalog.first to catalog.second.filter { it.key !in knownKeys }
    }.filter { it.second.isNotEmpty() }

internal data class KtorCatalogLibrary(
    val key: String,
    val artifact: String,
)

internal fun parseKtorCatalogLibraries(toml: String): List<KtorCatalogLibrary> {
    var inLibrariesSection = false
    val libraries = buildList {
        for (line in toml.lineSequence()) {
            val trimmedLine = line.trim()
            if (trimmedLine.startsWith("[")) {
                inLibrariesSection = trimmedLine == "[libraries]"
                continue
            }
            if (!inLibrariesSection || trimmedLine.isEmpty() || trimmedLine.startsWith("#")) {
                continue
            }

            val entry = Regex("""^([A-Za-z0-9._-]+)\s*=\s*\{(.*)}\s*$""").matchEntire(trimmedLine) ?: continue
            val fields = entry.groupValues[2]
            val group = quotedTomlField(fields, "group") ?: continue
            if (group != "io.ktor") {
                continue
            }

            val alias = entry.groupValues[1]
            val artifact = checkNotNull(quotedTomlField(fields, "name")) {
                "Missing artifact name for io.ktor catalog alias '$alias'"
            }
            add(KtorCatalogLibrary(key = "ktor.${alias.replace('-', '.')}", artifact = artifact))
        }
    }

    check("[libraries]" in toml) { "Ktor version catalog has no [libraries] section" }
    check(libraries.map { it.key }.distinct().size == libraries.size) { "Ktor version catalog has duplicate aliases" }
    return libraries
}

private fun quotedTomlField(fields: String, fieldName: String): String? =
    Regex("""(?:^|,)\s*${Regex.escape(fieldName)}\s*=\s*"([^"]+)"""")
        .find(fields)
        ?.groupValues
        ?.get(1)

internal fun renderKtorGuardBlocks(librariesByVersion: List<Pair<String, List<KtorCatalogLibrary>>>): String =
    buildString {
        librariesByVersion.forEach { versionLibraries ->
            append(ktorCatalogIndent)
            append("if (ComparableVersion(ktorVersion.value) >= ComparableVersion(\"${versionLibraries.first}\")) {\n")
            versionLibraries.second.sortedBy { it.key }.forEach { library ->
                appendKtorLibrary(library, "$ktorCatalogIndent    ")
            }
            append(ktorCatalogIndent)
            append("}\n")
        }
    }.trimEnd()

private fun StringBuilder.appendKtorLibrary(library: KtorCatalogLibrary, indent: String) {
    append(indent)
    append("put(\"${library.key}\", library(\"io.ktor:${library.artifact}\", ktorVersion))\n")
}

internal fun generatedKtorCatalogRegion(source: String): String {
    val markers = generatedKtorCatalogMarkers(source)
    return source.substring(markers.first.range.last + 1, markers.second.range.first)
}

/**
 * Inserts the [generated] lines right before the end marker of the generated Ktor catalog region.
 */
internal fun appendToGeneratedKtorCatalogRegion(source: String, generated: String): String {
    val endMarker = generatedKtorCatalogMarkers(source).second
    return source.replaceRange(endMarker.range.first, endMarker.range.first, "$generated\n")
}

private fun generatedKtorCatalogMarkers(source: String): Pair<MatchResult, MatchResult> {
    val startMarkers = Regex("(?m)^[ \\t]*${Regex.escape(generatedKtorCatalogStart)}[ \\t]*$").findAll(source).toList()
    val endMarkers = Regex("(?m)^[ \\t]*${Regex.escape(generatedKtorCatalogEnd)}[ \\t]*$").findAll(source).toList()
    check(startMarkers.size == 1 && endMarkers.size == 1) { "Expected exactly one pair of generated Ktor catalog markers" }
    val startMarker = startMarkers.single()
    val endMarker = endMarkers.single()
    check(startMarker.range.last < endMarker.range.first) { "Generated Ktor catalog markers are in the wrong order" }
    return startMarker to endMarker
}