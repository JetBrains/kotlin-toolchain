/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.android

import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.DefaultTaskGraphExecutionUtils
import org.jetbrains.amper.engine.DependencyResultProvider
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.events.sink.NoopEventSink
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.maven.publish.PublicationCoordinatesOverrides
import org.jetbrains.amper.problems.reporting.NoopProblemReporter
import org.jetbrains.amper.tasks.ResolveExternalDependenciesTask
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.test.runTestWithMdc
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.div
import kotlin.io.path.outputStream
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

class TransformAarExternalDependenciesTaskTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `root classes jar is included`() {
        val aar = tempDir.createAar("classes.jar")

        assertEquals(listOf(aar / "classes.jar"), extractedAarClasspathJars(aar))
    }

    @Test
    fun `all direct libs jars are included in deterministic order`() {
        val aar = tempDir.createAar("libs/z.jar", "libs/a.jar", "libs/m.jar")

        assertEquals(
            listOf(aar / "libs/a.jar", aar / "libs/m.jar", aar / "libs/z.jar"),
            extractedAarClasspathJars(aar),
        )
    }

    @Test
    fun `root classes jar precedes libs jars`() {
        val aar = tempDir.createAar("classes.jar", "libs/b.jar", "libs/a.jar")

        assertEquals(
            listOf(aar / "classes.jar", aar / "libs/a.jar", aar / "libs/b.jar"),
            extractedAarClasspathJars(aar),
        )
    }

    @Test
    fun `non jar and nested libs entries are ignored`() {
        val aar = tempDir.createAar("libs/a.jar", "libs/readme.txt", "libs/nested/b.jar")

        assertEquals(listOf(aar / "libs/a.jar"), extractedAarClasspathJars(aar))
    }

    @Test
    fun `missing class jars produce an empty classpath`() {
        val aar = tempDir.createAar()

        assertEquals(emptyList(), extractedAarClasspathJars(aar))
    }

    @Test
    fun `aar replaced at the same path is extracted again`() = runTestWithMdc {
        val aar = tempDir / "m2/com/example/lib/0.1.0/lib-0.1.0.aar"
        val resolved = ResolveExternalDependenciesTask.Result(
            compileClasspath = listOf(aar),
            runtimeClasspath = listOf(aar),
            coordinateOverridesForPublishing = PublicationCoordinatesOverrides(),
        )
        val externalDependencies = object : TaskDependency<ResolveExternalDependenciesTask.Result> {}
        val context = TaskGraphExecutionContext(
            NoopProblemReporter,
            NoopEventSink,
            DefaultTaskGraphExecutionUtils(),
            dependencyResultProvider = object : DependencyResultProvider {
                override fun <R : TaskResult> resultOf(dependency: TaskDependency<R>): R {
                    check(dependency === externalDependencies)
                    @Suppress("UNCHECKED_CAST")
                    return resolved as R
                }
            },
        )
        val task = TransformAarExternalDependenciesTask(
            taskName = TransformAarExternalDependenciesTask.Name(Compilation(testModule(), Platform.ANDROID)),
            incrementalCache = IncrementalCache(tempDir / "incremental-cache", codeVersion = "1"),
            externalDependencies = externalDependencies,
        )

        aar.createZipWithClassesJar("old classes")
        with(context) { task.run(listOf(resolved)) }

        aar.createZipWithClassesJar("new classes, different size")
        val result = with(context) { task.run(listOf(resolved)) }

        assertEquals(
            "new classes, different size",
            result.compileClasspath.distinct().single().readText(),
            "classes.jar extracted from the replaced AAR is still the old one",
        )
    }

    private fun Path.createZipWithClassesJar(content: String) {
        createParentDirectories()
        ZipOutputStream(outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("classes.jar"))
            zip.write(content.toByteArray())
            zip.closeEntry()
        }
    }

    private fun Path.createAar(vararg entries: String): Path {
        createDirectories()
        entries.forEach { entry ->
            val path = this / entry
            path.createParentDirectories()
            path.writeText("")
        }
        return this
    }

    private fun testModule(): AmperModule =
        Proxy.newProxyInstance(AmperModule::class.java.classLoader, arrayOf(AmperModule::class.java)) { _, method, _ ->
            if (method.name == "getUserReadableName") "sample" else error("Unexpected call: ${method.name}")
        } as AmperModule
}
