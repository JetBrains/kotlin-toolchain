/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend

import com.intellij.psi.util.childrenOfType
import com.intellij.openapi.project.Project
import org.jetbrains.amper.frontend.api.FileWithRangeTrace
import org.jetbrains.amper.frontend.api.asTrace
import org.jetbrains.amper.frontend.api.getOriginalFilePath
import org.jetbrains.amper.frontend.contexts.EmptyContexts
import org.jetbrains.amper.frontend.contexts.MinimalModule
import org.jetbrains.amper.frontend.project.AmperFrontendProjectRoot
import org.jetbrains.amper.frontend.schema.ProductType
import org.jetbrains.amper.frontend.tree.TreeRefiner
import org.jetbrains.amper.frontend.tree.completeTree
import org.jetbrains.amper.frontend.tree.instance
import org.jetbrains.amper.frontend.tree.reading.UnknownPropertiesParsingMode
import org.jetbrains.amper.frontend.tree.reading.readTree
import org.jetbrains.amper.frontend.types.generated.DeclarationOfMinimalModule
import org.jetbrains.amper.intellij.IntelliJApplicationConfigurator
import org.jetbrains.amper.intellij.MockProjectInitializer
import org.jetbrains.amper.problems.reporting.NoopProblemReporter
import org.jetbrains.amper.problems.reporting.Position
import org.jetbrains.yaml.psi.YAMLDocument
import org.jetbrains.yaml.psi.YAMLMapping
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.div
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * Tests the inplace construction of PSI files from text: the PSI-based parsing backend creates the files in memory
 * instead of loading them through the IntelliJ virtual file system, with the content coming from [FileContentProvider].
 */
internal class PsiFileFromTextTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `created YAML file reports the original file path in traces`() {
        val path = tempDir / "module.yaml"

        val psiFile = createYamlFile(path, "product: jvm/app\n", parsingProject = null)

        assertEquals(path, psiFile.getOriginalFilePath())
    }

    @Test
    fun `created YAML file produces element traces with ranges`() {
        val path = tempDir / "module.yaml"

        val psiFile = createYamlFile(path, "product: jvm/app\n", parsingProject = null)
        val keyValue = (psiFile.childrenOfType<YAMLDocument>().single().topLevelValue as YAMLMapping)
            .keyValues.single()

        val trace = assertIs<FileWithRangeTrace>(keyValue.asTrace())
        assertEquals(path, trace.file)
        assertEquals(Position(0, 0), trace.range.start)
        assertEquals(Position(0, 16), trace.range.end)
    }

    @Test
    fun `readTree reads the content through the content provider`() {
        val moduleFile = tempDir / "module.yaml"
        moduleFile.writeText("product: jvm/app\n")
        // The provider returns different content than the disk: the parser must use the provider's one.
        val contentProvider = FileContentProvider { "product: jvm/lib\n" }

        val minimalModule = context(NoopProblemReporter, contentProvider, AmperFrontendProjectRoot(tempDir)) {
            val tree = readTree(
                moduleFile,
                declaration = DeclarationOfMinimalModule,
                unknownPropertiesMode = UnknownPropertiesParsingMode.SkipSilently,
            )
            TreeRefiner().refineTree(tree, EmptyContexts).completeTree()?.instance<MinimalModule>()
        }

        assertEquals(ProductType.JVM_LIB, minimalModule?.product?.type)
    }

    @Test
    fun `created YAML file from CRLF content produces traces with correct positions`() {
        val path = tempDir / "module.yaml"

        val psiFile = createYamlFile(path, "product: jvm/app\r\nrepositories: []\r\n", parsingProject = null)
        val keyValues = (psiFile.childrenOfType<YAMLDocument>().single().topLevelValue as YAMLMapping)
            .keyValues.toList()

        val secondKeyTrace = assertIs<FileWithRangeTrace>(keyValues[1].asTrace())
        assertEquals(path, secondKeyTrace.file)
        assertEquals(Position(1, 0), secondKeyTrace.range.start)
        assertEquals(Position(1, 16), secondKeyTrace.range.end)
    }

    @Test
    fun `readTree parses a file that starts with a byte order mark`() {
        val moduleFile = tempDir / "module.yaml"
        // The byte order mark is not a part of the content: without stripping it, it would turn into a prefix of
        // the first property key, like it did when the content came from the IntelliJ VFS.
        moduleFile.writeText("\uFEFFproduct: jvm/lib\n")

        val minimalModule = context(NoopProblemReporter, FileContentProvider.FromDisk, AmperFrontendProjectRoot(tempDir)) {
            val tree = readTree(
                moduleFile,
                declaration = DeclarationOfMinimalModule,
                unknownPropertiesMode = UnknownPropertiesParsingMode.SkipSilently,
            )
            TreeRefiner().refineTree(tree, EmptyContexts).completeTree()?.instance<MinimalModule>()
        }

        assertEquals(ProductType.JVM_LIB, minimalModule?.product?.type)
    }

    @Test
    fun `readTree falls back to empty content when the file content is unavailable`() {
        val moduleFile = tempDir / "module.yaml"
        moduleFile.writeText("product: jvm/app\n")
        // No content, as if the file existed but couldn't be read: reading must not throw. The empty content is
        // covered by the regular 'product is not defined' diagnostics.
        val contentProvider = FileContentProvider { null }

        val minimalModule = context(NoopProblemReporter, contentProvider, AmperFrontendProjectRoot(tempDir)) {
            val tree = readTree(
                moduleFile,
                declaration = DeclarationOfMinimalModule,
                unknownPropertiesMode = UnknownPropertiesParsingMode.SkipSilently,
            )
            TreeRefiner().refineTree(tree, EmptyContexts).completeTree()?.instance<MinimalModule>()
        }

        assertNull(minimalModule)
    }

    @Test
    fun `created YAML file uses the host-provided parsing project`() {
        // A host that runs inside IntelliJ provides its own project instead of the mock one, one per open project.
        val hostProject = MockProjectInitializer.initMockProject(IntelliJApplicationConfigurator.EMPTY)

        val psiFile = createYamlFile(tempDir / "module.yaml", "product: jvm/app\n", parsingProject = hostProject)

        assertEquals(hostProject, psiFile.project)
    }

    @Test
    fun `created yaml files without a host project share the default parsing project`() {
        val first = createYamlFile(tempDir / "first.yaml", "product: jvm/app\n", parsingProject = null)
        val second = createYamlFile(tempDir / "second.yaml", "product: jvm/lib\n", parsingProject = null)

        assertEquals(first.project, second.project)
    }

    @Test
    fun `readTree parses the file with the parsing project from the content provider`() {
        val moduleFile = tempDir / "module.yaml"
        moduleFile.writeText("product: jvm/app\n")
        // The host overrides the deprecated parsingProject on its provider: the frontend must use that project
        // for parsing. The content is also different from the disk, like an unsaved IDE document.
        val hostProject = MockProjectInitializer.initMockProject(IntelliJApplicationConfigurator.EMPTY)
        val contentProvider = object : FileContentProvider {
            override fun getContent(path: Path): String = "product: jvm/lib\n"

            @Suppress("DeprecatedCallableAddReplaceWith")
            @Deprecated(
                "Temporary API: it will be removed when the frontend parsing no longer needs the IntelliJ project " +
                        "machinery (KTC-6106)",
            )
            override val parsingProject: Project
                get() = hostProject
        }

        val minimalModule = context(NoopProblemReporter, contentProvider, AmperFrontendProjectRoot(tempDir)) {
            val tree = readTree(
                moduleFile,
                declaration = DeclarationOfMinimalModule,
                unknownPropertiesMode = UnknownPropertiesParsingMode.SkipSilently,
            )
            TreeRefiner().refineTree(tree, EmptyContexts).completeTree()?.instance<MinimalModule>()
        }

        assertEquals(ProductType.JVM_LIB, minimalModule?.product?.type)
    }
}
