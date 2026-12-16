/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.web

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

class GenerateImportMapTest {

    @Test
    fun `dot-directories in node_modules are not treated as packages`() {
        val nodeModules = createTempDirectory("node_modules")
        val pkg = nodeModules.resolve("pkg").createDirectories()
        pkg.resolve(PACKAGE_JSON).writeText("""{"name": "pkg", "version": "1.0.0", "main": "index.js"}""")
        pkg.resolve("index.js").writeText("")
        // npm links a dependency's CLI here when its package.json has a "bin" entry
        nodeModules.resolve(".bin").createDirectories().resolve("pkg-cli").writeText("")

        val importMap = generateImportMap(nodeModules)

        assertEquals(mapOf("pkg" to pkg.resolve("index.js")), importMap)
    }
}
