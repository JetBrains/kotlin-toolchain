/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.helpers

import org.jetbrains.amper.frontend.FileContentProvider
import org.jetbrains.amper.frontend.VersionCatalog
import org.jetbrains.amper.frontend.project.AmperFrontendProjectRoot
import org.jetbrains.amper.frontend.project.AmperProjectContext
import org.jetbrains.amper.frontend.project.StandaloneAmperProjectContext
import org.jetbrains.amper.frontend.schema.MavenPlugin
import org.jetbrains.amper.problems.reporting.ProblemReporter
import org.jetbrains.amper.system.info.Arch
import org.jetbrains.amper.system.info.OsFamily
import org.jetbrains.amper.system.info.SystemInfo
import java.nio.file.Path
import kotlin.io.path.div
import kotlin.test.fail

class TestSystemInfo(
    override val family: OsFamily,
    override val arch: Arch,
) : SystemInfo

data class TestProjectContext(
    override val projectRoot: AmperFrontendProjectRoot,
    override val amperModuleFiles: List<Path>,
    override val contentProvider: FileContentProvider = testFileContentProvider(),
) : AmperProjectContext {
    override val enabledLocalAmperPluginModuleFiles = emptyList<Path>()
    override val projectBuildDir: Path get() = projectRoot.path / "build"
    override var projectVersionsCatalog: VersionCatalog? = null
    override val externalMavenPlugins = emptyList<MavenPlugin>()
}

/**
 * A [FileContentProvider] for tests: reads the content from disk, but strips the expected-diagnostic annotations
 * (`<!...!>`) from it, so that the annotated test input files parse as if the annotations were not there.
 */
internal fun testFileContentProvider(): FileContentProvider = FileContentProvider { path ->
    FileContentProvider.FromDisk.getContent(path)?.removeDiagnosticAnnotations()
}

/**
 * Reads the project context for the given test project, using a [testFileContentProvider] that strips the
 * expected-diagnostic annotations from the test input files.
 *
 * This is different from creating a [TestProjectContext], which is a fake context with a manually constructed list
 * of modules. This function reads the project context from a real `project.yaml`/`module.yaml` file.
 *
 * @see testFileContentProvider
 */
context(problemReporter: ProblemReporter)
internal fun readTestProjectContext(testProjectDir: Path): AmperProjectContext =
    StandaloneAmperProjectContext.create(testProjectDir, buildDir = null, testFileContentProvider())
        ?: fail("Invalid project root: $testProjectDir")
