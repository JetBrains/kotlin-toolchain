/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.helpers

import kotlinx.coroutines.runBlocking
import org.jetbrains.amper.frontend.aomBuilder.readProjectModel
import org.jetbrains.amper.problems.reporting.BuildProblem
import java.io.File
import kotlin.io.path.absolutePathString
import kotlin.io.path.div
import kotlin.test.fail

fun FrontendTestCaseBase.diagnosticsTest(
    caseName: String,
    additionalFiles: List<String> = emptyList(),
    adjustCtx: TestProjectContext.() -> Unit = {},
    additionalProblemChecks: (List<BuildProblem>) -> Unit = {},
) = DiagnosticsTestRun(caseName, this, additionalFiles, adjustCtx, additionalProblemChecks).doTest()

private class DiagnosticsTestRun(
    caseName: String,
    private val testCase: FrontendTestCaseBase,
    private val additionalPaths: List<String>,
    private val adjustCtx: TestProjectContext.() -> Unit,
    private val additionalProblemChecks: (List<BuildProblem>) -> Unit,
) : FrontendTest(caseName, testCase) {

    override val expectPostfix: String = ".yaml"

    override fun doTest() {
        super.doTest()
        additionalProblemChecks(problemReporter.problems)
    }

    override fun getInputContent(): String {
        val cleared = contentProvider.getContent(inputPath) ?: fail("No content for $inputPath")
        val additionalModules = additionalPaths.map { goldenFilesDir / it }

        // We only need to collect the diagnostics
        val _ = context(problemReporter) {
            val moduleFiles = listOf(inputPath).plus(additionalModules).sorted()
            runBlocking {
                projectContext.copy(amperModuleFiles = moduleFiles)
                    .apply(adjustCtx)
                    .readProjectModel(pluginData = emptyList(), mavenPluginXmls = emptyList())
            }
        }

        return annotateTextWithDiagnostics(inputPath, cleared, problemReporter.problems) {
            it.replace(testCase.testProjectDir.absolutePathString() + File.separator, "")
        }
    }
}
