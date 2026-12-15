/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.engine

import org.jetbrains.amper.events.payload.TaskMonikerSpec
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Fragment
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.TaskId
import org.jetbrains.amper.tasks.EmptyTaskResult
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.native.swiftpm.XcodebuildPlatform
import org.jetbrains.amper.util.BuildType
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TaskNameTest {

    @Test
    fun projectScopedName() {
        val name = TestProjectTaskName<TestResult>("compile", "compiling")

        assertEquals(TaskId("compile"), name.id)
        assertEquals(TaskMonikerSpec.ProjectScoped("compiling"), name.spec)
    }

    @Test
    fun moduleScopedName() {
        val name = TestModuleTaskName(testModule, "jar", "writing a JAR")

        assertEquals(TaskId(":sample:jar"), name.id)
        assertEquals(TaskMonikerSpec.ModuleScoped("writing a JAR", "sample"), name.spec)
    }

    @Test
    fun xcodebuildScopedName() {
        val name = TestXcodebuildTaskName(testModule, XcodebuildPlatform.`iOS Simulator`, "xcode", "building")

        assertEquals(TaskId(":sample:xcodeIphonesimulator"), name.id)
        assertEquals(TaskMonikerSpec.ModuleScoped("building iOS Simulator", "sample"), name.spec)
    }

    @Test
    fun compilationScopedName() {
        val name = TestCompilationTaskName(
            Compilation(testModule, Platform.JS, isTest = true, buildType = BuildType.Release),
            internalName = "compile",
            operationMoniker = "compiling",
            suffix = "Sources",
        )

        assertEquals(TaskId(":sample:compileJsTestReleaseSources"), name.id)
        assertEquals(
            TaskMonikerSpec.CompilationScoped(
                operationMoniker = "compiling",
                moduleName = "sample",
                platform = Platform.JS.pretty,
                isTest = true,
                buildType = BuildType.Release.value,
            ),
            name.spec,
        )
    }

    @Test
    fun compilationScopedNameWithDefaultOptions() {
        val name = TestCompilationTaskName(
            Compilation(testModule, Platform.JVM),
            internalName = "compile",
            operationMoniker = "compiling",
            suffix = "",
        )

        assertEquals(TaskId(":sample:compileJvm"), name.id)
        assertEquals(
            TaskMonikerSpec.CompilationScoped("compiling", "sample", Platform.JVM.pretty),
            name.spec,
        )
    }

    @Test
    fun compilationScopeValidatesPlatformAndBuildType() {
        assertFailsWith<IllegalArgumentException> { Compilation(testModule, Platform.COMMON) }
        assertFailsWith<IllegalArgumentException> {
            Compilation(testModule, Platform.JVM, buildType = BuildType.Release)
        }
    }

    @Test
    fun fragmentScopedName() {
        val fragment = testFragment(testModule, "common")
        val name = TestFragmentTaskName(fragment, "compile", "compiling")

        assertEquals(TaskId(":sample:compileCommon"), name.id)
        assertEquals(TaskMonikerSpec.FragmentScoped("compiling", "sample", "common"), name.spec)
    }

    @Test
    fun namesWithTheSameIdAreEqualAcrossSubclasses() {
        val projectName = TestProjectTaskName<TestResult>("shared", "first")
        val otherName = OtherTestProjectTaskName("shared", "second")

        assertTrue(projectName == otherName)
        assertEquals(projectName.hashCode(), otherName.hashCode())
    }

    @Test
    fun executionResultsCanBeReadWithTypedNames() {
        val name = TestProjectTaskName<EmptyTaskResult>("compile", "compiling")
        val results = ExecutionResults(mapOf(name.id to ExecutionResult.Success(name.id, EmptyTaskResult)))

        val result: EmptyTaskResult = results[name]

        assertEquals(EmptyTaskResult, result)
    }

    private class TestProjectTaskName<R : TaskResult>(internalName: String, operationMoniker: String) :
        ProjectTaskName<R>(internalName, operationMoniker)

    private class OtherTestProjectTaskName(internalName: String, operationMoniker: String) :
        ProjectTaskName<EmptyTaskResult>(internalName, operationMoniker)

    private class TestModuleTaskName(module: AmperModule, internalName: String, operationMoniker: String) :
        ModuleTaskName<TestResult>(module, internalName, operationMoniker)

    private class TestXcodebuildTaskName(
        module: AmperModule,
        platform: XcodebuildPlatform,
        internalName: String,
        operationMoniker: String,
    ) : XcodebuildTaskName<TestResult>(module, platform, internalName, operationMoniker)

    private class TestCompilationTaskName(
        compilation: Compilation,
        internalName: String,
        operationMoniker: String,
        suffix: String,
    ) : CompilationTaskName<TestResult>(compilation, internalName, operationMoniker, suffix)

    private class TestFragmentTaskName(fragment: Fragment, internalName: String, operationMoniker: String) :
        FragmentTaskName<TestResult>(fragment, internalName, operationMoniker)

    private interface TestResult : TaskResult

    private val testModule = proxy<AmperModule>("getUserReadableName" to "sample")

    private fun testFragment(module: AmperModule, name: String) =
        proxy<Fragment>("getModule" to module, "getName" to name)

    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T> proxy(vararg properties: Pair<String, Any?>): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            properties.firstOrNull { it.first == method.name }?.second
                ?: error("Unexpected property access: ${method.name}")
        } as T
}