/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.compose.resources

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertTrue

class GenerateActualResourceCollectorsTest {

    @Test
    fun `collector calls do not depend on the order of accessor directories`() {
        val root = createTempDirectory("collectors")
        val desktop = accessorDir(root, "desktop", "String0.desktopMain.kt", "_collectDesktopMainString0Resources")
        val common = accessorDir(root, "common", "String0.commonMain.kt", "_collectCommonMainString0Resources")
        val output = root.resolve("out")

        generateActualResourceCollectors(
            packageName = "app.res",
            makeAccessorsPublic = false,
            useActualModifier = true,
            accessorDirectories = listOf(desktop, common),
            outputSourceDirectory = output,
        )

        val generated = output.resolve("app/res/ActualResourceCollectors.kt").readText()
        val commonCall = generated.indexOf("_collectCommonMainString0Resources(map)")
        val desktopCall = generated.indexOf("_collectDesktopMainString0Resources(map)")
        assertTrue(commonCall in 0..<desktopCall, "Expected sorted collector calls, got:\n$generated")
    }

    private fun accessorDir(root: Path, name: String, fileName: String, function: String): Path {
        val dir = root.resolve(name).createDirectories()
        dir.resolve(fileName).writeText("internal fun $function(map: MutableMap<String, StringResource>) {}\n")
        return dir
    }
}
