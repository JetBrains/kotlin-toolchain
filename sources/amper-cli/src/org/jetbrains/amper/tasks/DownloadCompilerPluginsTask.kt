/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks

import org.jetbrains.amper.compilation.KotlinArtifactsDownloader
import org.jetbrains.amper.compilation.ResolvedCompilerPlugin
import org.jetbrains.amper.compilation.compilerPluginConfigs
import org.jetbrains.amper.concurrency.mapConcurrently
import org.jetbrains.amper.core.AmperUserCacheRoot
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.FragmentTaskName
import org.jetbrains.amper.engine.Task
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.frontend.Fragment
import org.jetbrains.amper.frontend.dr.resolver.ModuleDependencies.Companion.toRepository
import org.jetbrains.amper.incrementalcache.IncrementalCache

internal class DownloadCompilerPluginsTask(
    private val fragment: Fragment,
    userCacheRoot: AmperUserCacheRoot,
    incrementalCache: IncrementalCache,
) : Task<DownloadCompilerPluginsTask.Result> {
    override val taskName: Name = Name(fragment)
    override val executionPool: ExecutionPool
        get() = ExecutionPool.IoIntensive

    private val downloader = KotlinArtifactsDownloader(userCacheRoot, incrementalCache)

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): Result = Result(
        plugins = fragment.compilerPluginConfigs().mapConcurrently { config ->
            ResolvedCompilerPlugin(
                config = config,
                classpath = downloader.downloadKotlinCompilerPlugin(
                    pluginConfig = config,
                    repositories = fragment.module.mavenResolveRepositories.map { it.toRepository() }),
            )
        },
    )

    class Result(val plugins: List<ResolvedCompilerPlugin>) : TaskResult

    class Name(fragment: Fragment) : FragmentTaskName<Result>(
        fragment = fragment,
        internalName = "downloadCompilerPlugins",
        operationMoniker = "resolving Kotlin compiler plugins",
    )
}
