/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.dr.resolver

import org.jetbrains.amper.dependency.resolution.DependencyNode
import org.jetbrains.amper.dependency.resolution.Key
import org.jetbrains.amper.dependency.resolution.ResolutionScope
import org.jetbrains.amper.dependency.resolution.diagnostics.Message
import org.jetbrains.amper.frontend.Model
import org.jetbrains.amper.frontend.Platform
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestInfo
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Tests the structure of the module dependencies graph built for the CLI resolution.
 */
@Tag("gold-file")
class ModuleDependenciesGraphTest : BaseModuleDrTest() {
    override val testGoldenFilesRoot: Path = super.testGoldenFilesRoot / "moduleDependenciesGraph"

    // KTC-6215
    @Test
    fun `repeated module dependency is kept in the graph and printed with a star`(testInfo: TestInfo) =
        runModuleDependenciesTest {
            val aom = getTestProjectModel("jvm-repeated-module-dependencies", testDataRoot)

            doTestByFile(
                testInfo,
                aom,
                module = "app",
            )
        }

    @Test
    fun `repeated module dependency keeps its module dependencies`(testInfo: TestInfo) =
        runModuleDependenciesTest {
            val aom = getTestProjectModel("jvm-repeated-module-dependencies", testDataRoot)

            doTestByFile(testInfo, aom, module = "lib")
        }

    @Test
    fun `local module dependencies are distinct`() {
        val aom = getTestProjectModel("jvm-repeated-module-dependencies", testDataRoot)

        assertEquals(["b", "c", "d"], aom.localModuleDependencies(module = "app", isTest = false))
    }

    @Test
    fun `local module dependencies exclude module itself`() {
        val aom = getTestProjectModel("jvm-repeated-module-dependencies", testDataRoot)

        assertEquals(["testutils"], aom.localModuleDependencies(module = "d", isTest = true))
    }

    @Test
    fun `module dependency loop is cut`() {
        val aom = getTestProjectModel("jvm-module-dependency-loop", testDataRoot)

        assertEquals(["b"], aom.localModuleDependencies(module = "a", isTest = false))
    }

    @Test
    fun `module diamond chain is walked in linear time`(@TempDir projectRoot: Path) =
        runModuleDependenciesTest {
            // The bottom module of the chain is reachable from the top module through 2^40 paths.
            // So the test doesn't finish if a function processes a node one time for each path to the node.
            writeModuleDiamondChain(projectRoot, diamonds = 40)
            val aom = getTestProjectModel(projectRoot)

            // On the first run, the resolution uses the incremental cache and fills the notations of the cached graph
            doTest(aom, module = "m0")
        }

    @Test
    fun `getExternalDependencies expands shared node once`() {
        val bottom = CountingNode(childNodes = [])
        // The bottom node is reachable from the top node through 2^10 paths
        val top = (1..10).fold(bottom) { node, _ -> CountingNode([CountingNode([node]), CountingNode([node])]) }

        top.getExternalDependencies()

        assertEquals(1, bottom.childrenReads)
    }

    private fun Model.localModuleDependencies(module: String, isTest: Boolean): List<String> =
        with(ModuleDependencies) {
            moduleDependenciesOf(module).getLocalModuleDependencies(isTest, Platform.JVM, ResolutionScope.RUNTIME)
        }.map { it.userReadableName }.toList()

    private fun Model.moduleDependenciesOf(module: String): ModuleDependencies =
        with(ModuleDependencies) { moduleDependencies(defaultTestResolutionSettings) }
            .single { it.module.userReadableName == module }

    /**
     * Writes a chain of [diamonds] module diamonds.
     * `m<i>` depends on `l<i>` and `r<i>`, and both depend on `m<i+1>`.
     */
    private fun writeModuleDiamondChain(projectRoot: Path, diamonds: Int) {
        (projectRoot / "project.yaml").writeText("modules: [ \"*\" ]\n")
        for (i in 0..<diamonds) {
            projectRoot.writeModule("m$i", dependencies = ["l$i", "r$i"])
            projectRoot.writeModule("l$i", dependencies = ["m${i + 1}"])
            projectRoot.writeModule("r$i", dependencies = ["m${i + 1}"])
        }
        projectRoot.writeModule("m$diamonds", dependencies = [])
    }

    private fun Path.writeModule(name: String, dependencies: List<String>) {
        val moduleYaml = buildString {
            appendLine("product: jvm/lib")
            if (dependencies.isNotEmpty()) {
                appendLine("dependencies:")
                dependencies.forEach { appendLine("  - //$it: exported") }
            }
        }
        (this / name).createDirectories().resolve("module.yaml").writeText(moduleYaml)
    }
}

private class CountingNode(private val childNodes: List<DependencyNode>) : DependencyNode {
    var childrenReads = 0
        private set

    override val children: List<DependencyNode>
        get() {
            childrenReads++
            return childNodes
        }

    override val parents: Set<DependencyNode> = []
    override val key: Key<*> = Key<CountingNode>("node")
    override val messages: List<Message> = []
    override val graphEntryName: String = "node"
}
