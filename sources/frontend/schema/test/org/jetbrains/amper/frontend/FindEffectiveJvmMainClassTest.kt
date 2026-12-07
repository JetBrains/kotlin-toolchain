/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend

import kotlinx.coroutines.runBlocking
import org.jetbrains.amper.frontend.aomBuilder.doReadProjectModel
import org.jetbrains.amper.frontend.helpers.FrontendTestCaseBase
import org.jetbrains.amper.frontend.helpers.readTestProjectContext
import org.jetbrains.amper.problems.reporting.CollectingProblemReporter
import kotlin.io.path.Path
import kotlin.io.path.div
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FindEffectiveJvmMainClassTest : FrontendTestCaseBase(Path("testResources") / "find-effective-jvm-main-class") {
    @Test
    fun `explicit main class takes precedence over conventional entry point`() {
        val mainClass = context(FileContentProvider.FromDisk) {
            readFragments("explicit-main-class").findEffectiveJvmMainClass()
        }
        assertEquals("configured.Main", mainClass)
    }

    @Test
    fun `conventional entry point uses package and ignores filename case`() {
        val mainClass = context(FileContentProvider.FromDisk) {
            readFragments("conventional-main-class").findEffectiveJvmMainClass()
        }
        assertEquals("com.example.app.MainKt", mainClass)
    }

    @Test
    fun `conventional entry point prefers files closer to the source root`() {
        val mainClass = context(FileContentProvider.FromDisk) {
            readFragments("breadth-first-main-class").findEffectiveJvmMainClass()
        }
        assertEquals("root.MainKt", mainClass)
    }

    @Test
    fun `returns null when neither explicit nor conventional entry point exists`() {
        val mainClass = context(FileContentProvider.FromDisk) {
            readFragments("no-main-class").findEffectiveJvmMainClass()
        }
        assertNull(mainClass)
    }

    @Test
    fun `conventional entry point reads the main file content via the content provider`() {
        // The provider's content differs from the on-disk content of the same file: the entry point must come
        // from the provider, like in the IDE, where an open document can contain changes that are not yet saved.
        val contentProvider = FileContentProvider { _ -> "package from.content.provider\n" }

        val mainClass = context(contentProvider) {
            readFragments("conventional-main-class").findEffectiveJvmMainClass()
        }
        assertEquals("from.content.provider.MainKt", mainClass)
    }

    private fun readFragments(projectName: String): List<Fragment> {
        val problemReporter = CollectingProblemReporter()
        return context(problemReporter) {
            runBlocking {
                readTestProjectContext(base / projectName)
                    .doReadProjectModel(pluginData = emptyList(), mavenPluginXmls = emptyList())
            }.modules
                .single()
                .fragments
        }
    }
}
