/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.project

import org.jetbrains.amper.frontend.diagnostics.FrontendDiagnosticId
import org.jetbrains.amper.frontend.tree.TreeDiagnosticId
import org.jetbrains.amper.problems.reporting.CollectingProblemReporter
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

internal class StandaloneAmperProjectContextTest {

    @TempDir
    lateinit var tempDir: Path

    private val problemReporter = CollectingProblemReporter()

    @Test
    fun `glob module discovery finds module files in the first level directories`() {
        val root = newProjectRoot()
        root.createProjectFile("modules: [\"*\"]")
        val m1 = root.createModuleDir("m1")
        val m2 = root.createModuleDir("m2")
        // module files deeper than a single directory level don't match the '*' glob
        root.resolve("deep").createModuleDir("deeper")

        val context = assertNotNull(findProjectContext(root))

        val expected = [m1, m2].map { (it / "module.yaml").toRealPath() }
        assertEquals(expected, context.amperModuleFiles.sorted())
    }

    @Test
    fun `glob module discovery follows symlinked module directories`() {
        val root = newProjectRoot()
        root.createProjectFile("modules: [\"*\"]")
        val linkedDir = tempDir.createModuleDir("actual-dir")
        assumeSymlinkSupported(link = root.resolve("link"), target = linkedDir)

        val context = assertNotNull(findProjectContext(root))

        assertEquals([(linkedDir / "module.yaml").toRealPath()], context.amperModuleFiles)
    }

    @Test
    fun `explicit module directory may be a symlink pointing outside the project root`() {
        val root = newProjectRoot()
        root.createProjectFile("modules: [\"linked\"]")
        val linkedDir = tempDir.createModuleDir("actual-dir")
        assumeSymlinkSupported(link = root.resolve("linked"), target = linkedDir)

        val context = assertNotNull(findProjectContext(root))

        assertEquals([(linkedDir / "module.yaml").toRealPath()], context.amperModuleFiles)
        assertTrue(
            problemReporter.problems.none { it.diagnosticId == ProjectDiagnosticId.ModuleDirectoryIsNotUnderRoot },
            "Expected no problems, but got: ${problemReporter.problems}",
        )
    }

    @Test
    fun `module file that is a symlink keeps the module directory at the link location`() {
        val root = newProjectRoot()
        val sharedDir = tempDir.resolve("shared").createDirectories()
        sharedDir.resolve("module.yaml").writeText("product: jvm/app\n")
        val moduleDir = root.resolve("linked-module").createDirectories()
        assumeSymlinkSupported(
            link = moduleDir.resolve("module.yaml"),
            target = sharedDir.resolve("module.yaml"),
        )
        root.createProjectFile("modules: [\"linked-module\"]")

        val context = assertNotNull(findProjectContext(root))

        // The module file is reported at its link location: a symlink on the module file itself must not move
        // the module to the symlink target's directory.
        assertEquals([moduleDir.toRealPath() / "module.yaml"], context.amperModuleFiles)
    }

    @Test
    fun `glob module discovery skips unreadable directories`() {
        val root = newProjectRoot()
        root.createProjectFile("modules: [\"*\"]")
        val m1 = root.createModuleDir("m1")
        val unreadableDir = root.createModuleDir("secret")

        val setUnreadable = unreadableDir.toFile().setReadable(false)
        assumeTrue(setUnreadable, "File system doesn't support marking a directory as unreadable")
        val listingRestricted = try {
            val _ = unreadableDir.listDirectoryEntries()
            false
        } catch (_: IOException) {
            true
        }
        assumeTrue(listingRestricted, "Setting readable to false didn't restrict listing directory entries")
        try {
            val context = assertNotNull(findProjectContext(root))

            assertEquals([(m1 / "module.yaml").toRealPath()], context.amperModuleFiles)
        } finally {
            unreadableDir.toFile().setReadable(true)
        }
    }

    @Test
    fun `glob module discovery finds modules at deeper directory levels`() {
        val root = newProjectRoot()
        root.createProjectFile("modules: [\"libs/*/*\"]")
        val libs = root.resolve("libs").createDirectories()
        val m1 = libs.resolve("g1").createModuleDir("m1")
        val m2 = libs.resolve("g2").createModuleDir("m2")
        // modules at a shallower level don't match the 'libs/*/*' glob
        libs.createModuleDir("direct")

        val context = assertNotNull(findProjectContext(root))

        val expected = [m1, m2].map { (it / "module.yaml").toRealPath() }
        assertEquals(expected, context.amperModuleFiles.sorted())
    }

    @Test
    fun `glob module discovery supports alternation in the pattern`() {
        val root = newProjectRoot()
        root.createProjectFile("modules: [\"{apps,libs}/*\"]")
        val apps = root.resolve("apps").createDirectories()
        val libs = root.resolve("libs").createDirectories()
        val a1 = apps.createModuleDir("a1")
        val l1 = libs.createModuleDir("l1")
        // directories outside the alternation don't match
        root.createModuleDir("other")

        val context = assertNotNull(findProjectContext(root))

        val expected = [a1, l1].map { (it / "module.yaml").toRealPath() }
        assertEquals(expected, context.amperModuleFiles.sorted())
    }

    @Test
    fun `module directory outside the root is reported`() {
        val root = newProjectRoot()
        root.createProjectFile("modules: [\"../outside\"]")
        tempDir.createModuleDir("outside")

        val context = assertNotNull(findProjectContext(root))

        assertTrue(context.amperModuleFiles.isEmpty(), "Expected no module files, but got: ${context.amperModuleFiles}")
        assertTrue(
            problemReporter.problems.any { it.diagnosticId == ProjectDiagnosticId.ModuleDirectoryIsNotUnderRoot },
            "Expected 'module directory is not under root' problem, but got: ${problemReporter.problems}",
        )
    }

    @Test
    fun `module declaration for the root itself is reported as redundant`() {
        val root = newProjectRoot()
        root.resolve("module.yaml").writeText("product: jvm/app\n")
        root.createProjectFile("modules: [\".\"]")

        val context = assertNotNull(findProjectContext(root))

        assertEquals([(root / "module.yaml").toRealPath()], context.amperModuleFiles)
        assertTrue(
            problemReporter.problems.any { it.diagnosticId == ProjectDiagnosticId.ModuleRootIsIncludedByDefault },
            "Expected 'module root is included by default' problem, but got: ${problemReporter.problems}",
        )
    }

    @Test
    fun `missing module directory is reported as unresolved declaration`() {
        val root = newProjectRoot()
        root.createProjectFile("modules: [\"missing\"]")

        val context = assertNotNull(findProjectContext(root))

        assertTrue(context.amperModuleFiles.isEmpty(), "Expected no module files, but got: ${context.amperModuleFiles}")
        assertTrue(
            problemReporter.problems.any { it.diagnosticId == FrontendDiagnosticId.UnresolvedModuleDeclaration },
            "Expected 'unresolved module declaration' problem, but got: ${problemReporter.problems}",
        )
    }

    @Test
    fun `find from a nested module falls back to a single-module project`() {
        val root = newProjectRoot()
        root.createProjectFile("modules: [\"other\"]")
        root.createModuleDir("other")
        val moduleDir = root.createModuleDir("nested")

        val context = assertNotNull(findProjectContext(moduleDir))

        assertEquals([(moduleDir / "module.yaml").toRealPath()], context.amperModuleFiles)
        assertEquals(moduleDir.toRealPath(), context.projectRoot.path)
    }

    @Test
    fun `catalog problems from a rejected candidate project are not reported`() {
        val root = newProjectRoot()
        root.createProjectFile("modules: [\"other\"]")
        root.createModuleDir("other")
        val moduleDir = root.createModuleDir("nested")
        // The rejected candidate context must not leak its catalog diagnostics into the single-module context
        root.resolve("libs.versions.toml").writeText("[libraries\n")

        val context = assertNotNull(findProjectContext(moduleDir))

        assertEquals([(moduleDir / "module.yaml").toRealPath()], context.amperModuleFiles)
        assertTrue(
            problemReporter.problems.none { it.diagnosticId == ProjectDiagnosticId.MalformedProjectLibraryCatalog },
            "The malformed catalog of the rejected candidate project was reported: ${problemReporter.problems}",
        )
    }

    @Test
    fun `malformed version catalog is reported at project context creation`() {
        val root = newProjectRoot()
        root.resolve("module.yaml").writeText("product: jvm/app\n")
        root.resolve("libs.versions.toml").writeText("[libraries\n")

        val context = assertNotNull(findProjectContext(root))

        assertEquals([(root / "module.yaml").toRealPath()], context.amperModuleFiles)
        assertTrue(
            problemReporter.problems.any { it.diagnosticId == ProjectDiagnosticId.MalformedProjectLibraryCatalog },
            "Expected the malformed-catalog problem to be reported at the project context creation, " +
                    "but got: ${problemReporter.problems}",
        )
    }

    @Test
    fun `malformed project file is reported and the root module file is still read`() {
        val root = newProjectRoot()
        root.resolve("module.yaml").writeText("product: jvm/app\n")
        // Unclosed flow sequence: the file can't be parsed as YAML
        root.createProjectFile("modules: [\"m1\"")

        val context = assertNotNull(findProjectContext(root))

        // The module list is lost with the unreadable project file, but the root module file is still read
        assertEquals([(root / "module.yaml").toRealPath()], context.amperModuleFiles)
        assertTrue(
            problemReporter.problems.any { it.diagnosticId == TreeDiagnosticId.MalformedYaml },
            "Expected the malformed-YAML problem to be reported, but got: ${problemReporter.problems}",
        )
        assertTrue(
            problemReporter.problems.none { it.diagnosticId == ProjectDiagnosticId.ProjectHasNoModules },
            "The missing-module problem is misleading for a malformed project file, " +
                    "but got: ${problemReporter.problems}",
        )
    }

    @Test
    fun `malformed project file without a root module file yields an empty project`() {
        val root = newProjectRoot()
        root.createProjectFile("modules: [\"m1\"")

        val context = assertNotNull(findProjectContext(root))

        assertTrue(
            context.amperModuleFiles.isEmpty(),
            "Expected no module files, but got: ${context.amperModuleFiles}",
        )
        assertTrue(
            problemReporter.problems.any { it.diagnosticId == TreeDiagnosticId.MalformedYaml },
            "Expected the malformed-YAML problem to be reported, but got: ${problemReporter.problems}",
        )
        assertTrue(
            problemReporter.problems.none { it.diagnosticId == ProjectDiagnosticId.ProjectHasNoModules },
            "The missing-module problem is misleading for a malformed project file, " +
                    "but got: ${problemReporter.problems}",
        )
    }

    @Test
    fun `created project context exposes the canonical project root`() {
        val root = newProjectRoot()
        root.resolve("module.yaml").writeText("product: jvm/app\n")

        val context = assertNotNull(findProjectContext(root))

        assertEquals(root.toRealPath(), context.projectRoot.path)
    }

    /**
     * A fresh project root directory. Everything created directly in [tempDir] is outside the project root.
     */
    private fun newProjectRoot(): Path = tempDir.resolve("project").createDirectories()

    private fun Path.createModuleDir(name: String): Path {
        val dir = resolve(name).createDirectories()
        dir.resolve("module.yaml").writeText("product: jvm/app\n")
        return dir
    }

    private fun Path.createProjectFile(content: String): Path {
        val file = resolve("project.yaml")
        file.writeText(content)
        return file
    }

    /**
     * Creates a symbolic link at [link] pointing to [target], skipping the test when the file system doesn't
     * support it (e.g., on Windows without elevated privileges).
     */
    private fun assumeSymlinkSupported(link: Path, target: Path) {
        val linkCreated = try {
            Files.createSymbolicLink(link, target)
            true
        } catch (_: IOException) {
            false
        } catch (_: UnsupportedOperationException) {
            false
        }
        assumeTrue(linkCreated, "Symbolic links are not supported on this system")
    }

    private fun findProjectContext(start: Path): AmperProjectContext? = context(problemReporter) {
        StandaloneAmperProjectContext.find(start, buildDir = null)
    }
}
