/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.native

import org.jetbrains.amper.jar.useZipFile
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.extension

private val logger: Logger = LoggerFactory.getLogger("org.jetbrains.amper.tasks.native.nativeTaskUtil")

internal fun Iterable<Path>.filterKLibs() = filter {
    when (it.extension) {
        "klib" -> true
        "jar", "aar" -> false  // FIXME: AMPER-3862, should also be "not reached".
        else -> error("Unexpected file '${it.fileName}' in the native classpath. A bug in the DR?")
    }
}

/**
 * Filter out non-klibs as well as empty klibs that the Kotlin compiler can't open.
 * E.g., there is no readable 'default/manifest' entry,
 * which is what the compiler's KLIB loader reads when opening a library.
 *
 * Multiplatform libraries that only redirect to other modules in their Gradle metadata publish empty jar
 * archives under '.klib' names for their js and WASM targets.
 * The KLIB loader cannot open such files, so the web-related tasks drop them.
 * Passing such a file to the compiler would only produce an invalid-format diagnostic at INFO level.
 */
internal fun Iterable<Path>.filterLoadableKLibs(): List<Path> {
    val libraries = filterKLibs().groupBy { it.hasKlibManifest() }
    val loadableLibraries = libraries[true].orEmpty()

    val droppedKlibs = libraries[false].orEmpty()
    if (droppedKlibs.isNotEmpty()) {
        logger.debug(
            "Dropped '.klib' files without the mandatory $KLIB_MANIFEST_ENTRY entry or invalid:\n{}",
            droppedKlibs.sorted().joinToString("\n").prependIndent("  "),
        )
    }
    return loadableLibraries
}

/**
 * Checks that this klib archive contains a 'default/manifest' entry, which is what the compiler's
 * KLIB loader reads when opening a library.
 */
private fun Path.hasKlibManifest(): Boolean = try {
    useZipFile { it.getEntry(KLIB_MANIFEST_ENTRY) != null }
} catch (e: IOException) {
    logger.warn("Could not open klib archive '$this'", e)
    false
}

private const val KLIB_MANIFEST_ENTRY = "default/manifest"