/*
 * Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.wasm

import io.ktor.server.application.*
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.engine.RunTask
 import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.tasks.EmptyTaskResult
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.WebRunSettings
import org.jetbrains.amper.util.BuildType
import org.jetbrains.amper.util.openBrowser
import org.slf4j.LoggerFactory

private const val defaultWebBrowserRunPort = 8080

internal class BrowserRunTask(
    override val taskName: Name,
    override val platform: Platform,
    override val buildType: BuildType,
    override val module: AmperModule,
    private val runSettings: WebRunSettings,
    private val builtAppDependency: TaskDependency<WasmJsBuildTaskBase.Result>,
) : RunTask<EmptyTaskResult> {
    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(
        dependenciesResult: List<TaskResult>,
    ): EmptyTaskResult {
        val port = runSettings.port ?: defaultWebBrowserRunPort
        val openBrowser = runSettings.openBrowser
        val builtApp = builtAppDependency.result.appPath
            ?: return EmptyTaskResult

        return coroutineScope {
            val server = setupServer(
                port = port,
                appDirectory = builtApp,
            ).also { server ->
                if (openBrowser) {
                    server.monitor.subscribe(ApplicationStarted) {
                        launch {
                            openBrowser(it.engine.getUrl(), logger::debug)
                        }
                    }
                }
            }

            try {
                server.startSuspend(wait = true)
                EmptyTaskResult
            } finally {
                server.stop()
            }
        }
    }

    private val logger = LoggerFactory.getLogger(javaClass)

    class Name(compilation: Compilation) : CompilationTaskName<EmptyTaskResult>(
        compilation = compilation,
        internalName = "runWasmJsApp",
        operationMoniker = "running Wasm JS app",
    )
}
