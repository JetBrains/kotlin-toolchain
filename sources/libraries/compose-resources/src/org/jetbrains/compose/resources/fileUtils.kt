/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.compose.resources

import java.io.File

internal fun File.listNotHiddenFiles(): List<File> =
    listFiles()?.filter { !it.isHidden }.orEmpty()

private val isWindows = System.getProperty("os.name").startsWith("Win", ignoreCase = true)

private fun File.isTextResourceFile(): Boolean =
    path.endsWith(".xml", true) || path.endsWith(".svg", true)

internal fun File.resourceContentHash(): Int {
    if (isWindows && isTextResourceFile()) {
        // Windows has different line endings in comparison with Unixes,
        // thus text resource files binary differ there, so we need to handle this.
        return readText().replace("\r\n", "\n").toByteArray().contentHashCode()
    } else {
        return readBytes().contentHashCode()
    }
}
