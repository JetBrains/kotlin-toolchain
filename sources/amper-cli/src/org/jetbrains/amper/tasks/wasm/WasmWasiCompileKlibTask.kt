/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.wasm

import com.github.ajalt.mordant.terminal.Terminal
import org.jetbrains.amper.ProcessRunner
import org.jetbrains.amper.cli.context.AmperProjectTempRoot
import org.jetbrains.amper.compilation.KotlinCompilationType
import org.jetbrains.amper.compilation.KotlinUserSettings
import org.jetbrains.amper.compilation.ResolvedCompilerPlugin
import org.jetbrains.amper.compilation.kotlinWasmCompilerArgs
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Fragment
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.tasks.DownloadCompilerPluginsTask
import org.jetbrains.amper.tasks.ProvideEmbeddableKotlinCompilerTask
import org.jetbrains.amper.tasks.ResolveExternalDependenciesTask
import org.jetbrains.amper.tasks.SourceRoot
import org.jetbrains.amper.tasks.TaskOutputRoot
import org.jetbrains.amper.tasks.web.WebCompileKlibTask
import org.jetbrains.amper.util.BuildType
import java.nio.file.Path

internal class WasmWasiCompileKlibTask(
    module: AmperModule,
    platform: Platform,
    taskOutputRoot: TaskOutputRoot,
    incrementalCache: IncrementalCache,
    taskName: Name,
    tempRoot: AmperProjectTempRoot,
    isTest: Boolean,
    processRunner: ProcessRunner,
    terminal: Terminal,
    externalDependencies: TaskDependency<ResolveExternalDependenciesTask.Result>,
    compileDependencies: List<TaskDependency<Result>>,
    compilerDependency: TaskDependency<ProvideEmbeddableKotlinCompilerTask.Result>,
    compilerPluginsDependency: TaskDependency<DownloadCompilerPluginsTask.Result>,
    buildType: BuildType? = null,
) : WebCompileKlibTask(
    module,
    platform,
    taskOutputRoot,
    incrementalCache,
    taskName,
    tempRoot,
    isTest,
    buildType,
    processRunner,
    terminal,
    externalDependencies,
    compileDependencies,
    compilerDependency,
    compilerPluginsDependency,
) {
    override val expectedPlatform: Platform
        get() = Platform.WASM_WASI

    override fun kotlinCompilerArgs(
        kotlinUserSettings: KotlinUserSettings,
        compilerPlugins: List<ResolvedCompilerPlugin>,
        libraryPaths: List<Path>,
        outputPath: Path,
        friendPaths: List<Path>,
        fragments: List<Fragment>,
        sourceFiles: List<Path>,
        additionalSourceRoots: List<SourceRoot>,
        moduleName: String,
        klibUniqueName: String,
        compilationType: KotlinCompilationType,
        include: Path?,
    ): List<String> =
        kotlinWasmCompilerArgs(
            WasmTarget.WASI,
            kotlinUserSettings,
            compilerPlugins,
            libraryPaths,
            outputPath,
            friendPaths,
            fragments,
            sourceFiles,
            additionalSourceRoots,
            moduleName,
            compilationType,
            buildType,
            include,
            klibUniqueName = klibUniqueName,
        )

    class Name(compilation: Compilation) : CompilationTaskName<Result>(
        compilation = compilation,
        internalName = "compile",
        operationMoniker = "compiling",
    )
}
