/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.dependency.resolution

import org.jetbrains.amper.dependency.resolution.diagnostics.DependencyResolutionDiagnostics.InvalidValueInMetadata
import org.jetbrains.amper.dependency.resolution.diagnostics.DiagnosticReporter
import org.jetbrains.amper.dependency.resolution.diagnostics.Message
import org.jetbrains.amper.dependency.resolution.diagnostics.asMessage
import org.jetbrains.amper.dependency.resolution.metadata.xml.Project
import org.jetbrains.gradle.module.metadata.format.File
import org.jetbrains.gradle.module.metadata.format.Module
import java.nio.file.InvalidPathException
import kotlin.io.path.Path

/**
 * Returns `true` if DR can use this string as one segment of a file path and of a URL.
 *
 * DR doesn't encode the URLs it builds, so a valid string has no whitespace or control characters.
 * The checks for `\`, `:` and a trailing `.` are for Windows:
 * - `\` separates segments, and `C:` is a drive.
 * - Windows removes trailing dots from a name, so `lib.` is `lib`. The same check bans `.` and `..`.
 */
internal fun String.isValidPathSegment(): Boolean =
    isNotEmpty()
            && none { it.isWhitespace() || it.isISOControl() || it in "/\\:" }
            && !endsWith('.')
            && isValidPathOnThisHost()

internal fun String.isValidPathOnThisHost(): Boolean = try {
    val _ = Path(this)
    true
} catch (_: InvalidPathException) {
    false
}

/**
 * Returns `true` if DR can use this group in a file path and a URL.
 * The Maven layout makes a directory of each part of the group between dots,
 * and a group that starts with `.` gives an absolute path.
 */
internal fun String.isValidGroup(): Boolean = isValidPathSegment() && split('.').none { it.isEmpty() }

/**
 * Returns `true` if DR resolves this url of a file in a module file to a path inside the directory of the group.
 * DR resolves the url against `<module>/<version>` in that directory, so the url can go up two levels at most,
 * for example, `../33.4.8-jre/guava-33.4.8-jre.jar`.
 */
internal fun String.isValidFileUrl(): Boolean {
    val parts = split('/')
    val levelsUp = parts.takeWhile { it == ".." }.size
    val names = parts.drop(levelsUp)
    return levelsUp <= 2 && names.isNotEmpty() && names.all { it.isValidPathSegment() }
}

/**
 * Returns the error if given coordinates can't be used by DR in a file path or a URL.
 * The classifier and the packaging type are parts of a file name, so an empty one is valid.
 */
internal fun MavenCoordinates.invalidCoordinatesMessage(): Message? {
    return when {
        !groupId.isValidGroup() -> invalidValueMessage("group", groupId)
        !artifactId.isValidPathSegment() -> invalidValueMessage("module", artifactId)
        version != null && !version.isValidPathSegment() -> invalidValueMessage("version", version)
        !classifier.isNullOrEmpty() && !classifier.isValidPathSegment() -> invalidValueMessage("classifier", classifier)
        !packagingType.isNullOrEmpty() && !packagingType.isValidPathSegment() -> invalidValueMessage("packaging type", packagingType)
        else -> null
    }
}

/**
 * Returns `true` if DR can use the coordinates of this dependency in a file path or a URL.
 * Otherwise, reports the error to [diagnosticsReporter].
 */
internal fun MavenDependencyImpl.validateCoordinates(diagnosticsReporter: DiagnosticReporter): Boolean {
    val message = coordinates.invalidCoordinatesMessage() ?: return true
    diagnosticsReporter.addMessage(message)
    return false
}

/**
 * Returns `true` if DR can use the url and the name of each file in [module] in a file path or a URL.
 * Otherwise, reports the error to [diagnosticsReporter].
 *
 * DR doesn't use the urls of `available-at` and of the component, so it doesn't check them.
 * These urls are paths to other modules, for example, `../../lib-jvm/1.0/lib-jvm-1.0.module`.
 */
internal fun MavenDependencyImpl.validateVariantFiles(module: Module, diagnosticsReporter: DiagnosticReporter): Boolean {
    for (file in module.variants.flatMap { it.files }) {
        val message = when {
            !file.url.isValidFileUrl() -> invalidValueMessage("file url", file.url)
            !file.name.isValidPathSegment() -> invalidValueMessage("file name", file.name)
            else -> continue
        }
        diagnosticsReporter.addMessage(message)
        return false
    }
    return true
}

/**
 * Returns `true` if DR can use the packaging of [project] in a file name.
 * Otherwise, reports the error to [diagnosticsReporter].
 */
internal fun MavenDependencyImpl.validatePackaging(project: Project, diagnosticsReporter: DiagnosticReporter): Boolean {
    val packaging = project.packaging
    if (packaging.isNullOrEmpty() || packaging.isValidPathSegment()) return true
    diagnosticsReporter.addMessage(invalidValueMessage("packaging", packaging))
    return false
}

private fun MavenDependencyImpl.invalidValueMessage(name: String, value: String): Message =
    InvalidValueInMetadata.asMessage(this, name, value)

private fun MavenCoordinates.invalidValueMessage(name: String, value: String): Message =
    InvalidValueInMetadata.asMessage(this, name, value)

/**
 * Returns this module file without the hashes that aren't hex strings.
 * DR names directories after the hashes, and computes a hash that the metadata doesn't give.
 */
internal fun Module.withHexHashesOnly(): Module =
    if (variants.any { it.files.any { it.containsInvalidHash() } } ) {
        copy(variants = variants.map { variant ->
            variant.copy(files = variant.files.map { it.withHexHashesOnly() })
        })
    } else this

private fun File.withHexHashesOnly(): File = copy(
    sha512 = sha512?.takeIfHex(),
    sha256 = sha256?.takeIfHex(),
    sha1 = sha1?.takeIfHex(),
    md5 = md5?.takeIfHex(),
)

private fun File.containsInvalidHash(): Boolean =
    sha512 != null && sha512!!.takeIfHex() == null
            || sha256 != null && sha256!!.takeIfHex() == null
            || sha1 != null && sha1!!.takeIfHex() == null
            || md5 != null && md5!!.takeIfHex() == null
