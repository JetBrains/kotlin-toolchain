/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.js

import com.github.ajalt.mordant.terminal.Terminal
import org.jetbrains.amper.ProcessRunner
import org.jetbrains.amper.cli.context.AmperProjectTempRoot
import org.jetbrains.amper.compilation.KotlinCompilationType
import org.jetbrains.amper.compilation.KotlinUserSettings
import org.jetbrains.amper.compilation.ResolvedCompilerPlugin
import org.jetbrains.amper.compilation.kotlinJsCompilerArgs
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
import java.nio.file.Path

internal class JsCompileKlibTask(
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
) : WebCompileKlibTask(
    module,
    platform,
    taskOutputRoot,
    incrementalCache,
    taskName,
    tempRoot,
    isTest,
    processRunner,
    terminal,
    externalDependencies,
    compileDependencies,
    compilerDependency,
    compilerPluginsDependency,
) {
    override val expectedPlatform: Platform
        get() = Platform.JS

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
    ): List<String> = kotlinJsCompilerArgs(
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
        // Not set for libraries: this name is not qualified with the group, so the output files of libraries with
        // the same name but different groups could clash when linked into the same application.
        perModuleOutputName = moduleName.takeIf { needsLinkedExecutable(module, isTest) },
    )

    class Name(compilation: Compilation) : CompilationTaskName<Result>(
        compilation = compilation,
        internalName = "compile",
        operationMoniker = "compiling",
    )
}
