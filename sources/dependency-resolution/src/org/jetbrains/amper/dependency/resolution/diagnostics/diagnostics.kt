/*
 * Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.dependency.resolution.diagnostics

import org.jetbrains.amper.dependency.resolution.DependencyResolutionBundle
import org.jetbrains.annotations.Nls

/**
 * @param reportTransitive whether the message should be reported for transitive dependencies,
 * see [Message.reportTransitive]
 */
class SimpleDiagnosticDescriptor(
    val id: String,
    val defaultSeverity: Severity,
    val reportTransitive: Boolean = true,
)

internal fun SimpleDiagnosticDescriptor.asMessage(
    vararg messageArgs: Any?,
    extra: @Nls String? = null,
    exception: Throwable? = null,
    overrideSeverity: Severity? = null,
    childMessages: List<Message> = emptyList(),
    preventCaching: Boolean = false,
): SimpleMessage = SimpleMessage(
    text = DependencyResolutionBundle.message(id, *messageArgs),
    extra = extra ?: "",
    severity = overrideSeverity ?: defaultSeverity,
    reportTransitive = reportTransitive,
    throwable = exception,
    childMessages = childMessages,
    id = id,
    preventCaching = preventCaching
)

object DependencyResolutionDiagnostics {
    val ContentLengthMismatch = SimpleDiagnosticDescriptor("content.length.mismatch", Severity.ERROR)

    /**
     * A library supporting the requested platforms might declare a dependency that isn't multiplatform
     * (e.g., `io.kotest:kotest-framework-engine:5.9.1` declares JVM-only `org.jetbrains.kotlinx:kotlinx-coroutines-debug:1.8.0`
     * in 'desktopMain', a source set of its native variants).
     * Such a dependency is simply not used in multiplatform source sets, there is nothing the user should fix.
     */
    val DependencyIsNotMultiplatform = SimpleDiagnosticDescriptor(
        "dependency.is.not.multiplatform",
        Severity.ERROR,
        reportTransitive = false,
    )
    val FailedRepackagingKMPLibrary = SimpleDiagnosticDescriptor("failed.repackaging.kmp.library", Severity.ERROR)
    val HashesMismatch = SimpleDiagnosticDescriptor("hashes.mismatch", Severity.ERROR)
    val IncompleteKotlinArchive = SimpleDiagnosticDescriptor("incomplete.kotlin.archive", Severity.ERROR)
    val InvalidKotlinArchive = SimpleDiagnosticDescriptor("invalid.kotlin.archive", Severity.ERROR)
    val InvalidValueInMetadata = SimpleDiagnosticDescriptor("invalid.value.in.metadata", Severity.ERROR)
    val KotlinMetadataHashNotResolved = SimpleDiagnosticDescriptor("kotlin.metadata.hash.not.resolved", Severity.ERROR)
    val KotlinMetadataMissing = SimpleDiagnosticDescriptor("kotlin.metadata.missing", Severity.ERROR)
    val KotlinMetadataNotResolved = SimpleDiagnosticDescriptor("kotlin.metadata.not.resolved", Severity.ERROR)
    val KotlinProjectStructureMetadataMissing = SimpleDiagnosticDescriptor("kotlin.project.structure.metadata.missing", Severity.ERROR)
    val ModuleFileNotDownloaded = SimpleDiagnosticDescriptor("module.file.not.downloaded", Severity.ERROR)
    val MoreThanOneVariant = SimpleDiagnosticDescriptor("more.than.one.variant", Severity.WARNING)
    val NoMatchingVariantForPlatform = SimpleDiagnosticDescriptor("no.matching.variant.for.platform", Severity.ERROR)
    val NoVariantForPlatform = SimpleDiagnosticDescriptor("no.variant.for.platform", Severity.ERROR)
    val PomWasFoundButMetadataIsMissing = SimpleDiagnosticDescriptor("pom.was.found.but.metadata.is.missing", Severity.WARNING)
    val PomWasNotFound = SimpleDiagnosticDescriptor("pom.was.not.found", Severity.WARNING)
    val ProjectHasMoreThanTenAncestors = SimpleDiagnosticDescriptor("project.has.more.than.ten.ancestors", Severity.WARNING)
    val SeveralKotlinArchives = SimpleDiagnosticDescriptor("several.kotlin.archives", Severity.ERROR)
    val SuccessfulDownload = SimpleDiagnosticDescriptor("successful.download", Severity.INFO)
    val SuccessfulLocalResolution = SimpleDiagnosticDescriptor("successful.local.resolution", Severity.INFO)
    val UnableToDetermineDependencyVersion = SimpleDiagnosticDescriptor("unable.to.determine.dependency.version", Severity.ERROR)
    val UnableToDetermineDependencyVersionForKotlinLibrary = SimpleDiagnosticDescriptor("unable.to.determine.dependency.version.for.kotlin.library", Severity.ERROR)
    val UnableToParseMetadata = SimpleDiagnosticDescriptor("unable.to.parse.metadata", Severity.ERROR)
    val UnableToParsePom = SimpleDiagnosticDescriptor("unable.to.parse.pom", Severity.ERROR)
    val UnableToReachURL = SimpleDiagnosticDescriptor("unable.to.reach.url", Severity.ERROR)
    val UnableToResolveChecksums = SimpleDiagnosticDescriptor("unable.to.resolve.checksums", Severity.ERROR)
    val UnableToSaveDownloadedFile = SimpleDiagnosticDescriptor("unable.to.save.downloaded.file", Severity.ERROR)
    val UnresolvedMavenDependencyPackagingType = SimpleDiagnosticDescriptor("unresolved.maven.dependency.packaging.type", Severity.WARNING)
    val UnexpectedErrorOnDownload = SimpleDiagnosticDescriptor("unexpected.error.on.download", Severity.ERROR)
    val UnexpectedDependencyFormat = SimpleDiagnosticDescriptor("unexpected.dependency.format", Severity.ERROR)
    val UnspecifiedDependencyVersion = SimpleDiagnosticDescriptor("unspecified.dependency.version", Severity.ERROR)
    val UnsupportedCapabilities = SimpleDiagnosticDescriptor("unsupported.capabilities", Severity.ERROR)
}
