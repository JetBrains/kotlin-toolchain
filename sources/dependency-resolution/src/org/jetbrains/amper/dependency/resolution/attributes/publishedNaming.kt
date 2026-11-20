/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.dependency.resolution.attributes

/**
 * The suffix added to the published Gradle metadata variant names.
 * It is an implementation detail and is a subject to change,
 * see https://docs.google.com/document/d/18MsmrX2iYuoKS3HvY-_xnk_SMenLQzSPArj4yuy1Hfw/edit?tab=t.0
 */
const val PUBLISHED_SUFFIX = "-published"

/**
 * The usage kinds of the published variants.
 * The full variant name includes this part, e.g. `iosArm64ApiElements-published`.
 */
enum class PublishedUsage(val variantNamePart: String) {
    API("ApiElements"),
    RUNTIME("RuntimeElements"),
    SOURCES("SourcesElements"),
    RESOURCES("ResourcesElements"),
}

/**
 * The full published variant name (see [PublishedUsage]).
 */
fun publishedVariantName(platformName: String, usage: PublishedUsage): String =
    "$platformName${usage.variantNamePart}$PUBLISHED_SUFFIX"

/**
 * The platform-specific suffix of the moduleId used by KTC/KGP for the publication of a platform-specific library.
 * For a KAR publication it goes to the capabilities declared on the KAR-based variants.
 *
 * The decamelized Wasm names are the stable published forms, pinned by KGP's own tests:
 * KT-89849 fixed the KAR Wasm capability from the lowercased `wasmjs` to `wasm-js`
 * before the first release of the format, so the lowercased spelling never shipped.
 */
fun platformModuleSuffix(platformName: String): String =
    when (platformName) {
        "wasmJs" -> "wasm-js"
        "wasmWasi" -> "wasm-wasi"
        else -> platformName.lowercase()
    }
