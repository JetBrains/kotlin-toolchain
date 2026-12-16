/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.native

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.amper.ProcessRunner
import org.jetbrains.amper.cli.context.AmperProjectTempRoot
import org.jetbrains.amper.cli.logging.infoNoConsole
import org.jetbrains.amper.cli.userReadableError
import org.jetbrains.amper.compilation.KotlinArtifactsDownloader
import org.jetbrains.amper.compilation.KotlinNativeCompiler
import org.jetbrains.amper.core.AmperUserCacheRoot
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.ProjectTaskName
import org.jetbrains.amper.engine.Task
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.frontend.Model
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.isDescendantOf
import org.jetbrains.amper.frontend.schema.KotlinVersion
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.kotlin.native.asCommonizerTarget
import org.jetbrains.amper.processes.ArgsMode
import org.jetbrains.amper.processes.LoggingProcessOutputListener
import org.jetbrains.amper.processes.output.ProcessOutputMode
import org.jetbrains.amper.processes.runJava
import org.jetbrains.amper.stdlib.collections.joinToString
import org.jetbrains.amper.tasks.EmptyTaskResult
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.telemetry.setListAttribute
import org.jetbrains.amper.telemetry.spanBuilder
import org.jetbrains.amper.telemetry.use
import org.slf4j.LoggerFactory
import kotlin.io.path.Path
import kotlin.io.path.absolutePathString

/**
 * Commonizer task that is used solely for IDE import.
 */
internal class CommonizeNativeDistributionTask(
    private val model: Model,
    private val userCacheRoot: AmperUserCacheRoot,
    private val tempRoot: AmperProjectTempRoot,
    private val incrementalCache: IncrementalCache,
    private val processRunner: ProcessRunner,
    private val nativeCompilers: Map<KotlinVersion, TaskDependency<ProvideKotlinNativeCompilerTask.Result>>,
) : Task<EmptyTaskResult> {

    override val taskName: Name = Name

    override val executionPool: ExecutionPool
        get() = ExecutionPool.CpuIntensive

    private val kotlinDownloader = KotlinArtifactsDownloader(userCacheRoot, incrementalCache)

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): EmptyTaskResult {
        val sharedPlatformSetsByKotlinVersion = model.nativePlatformSetsToCommonizeByKotlinVersion()
        coroutineScope {
            sharedPlatformSetsByKotlinVersion.forEach { [kotlinVersion, sharedPlatformSets] ->
                val compiler = nativeCompilers.getValue(kotlinVersion).result.compiler
                launch {
                    commonize(kotlinVersion, sharedPlatformSets, compiler)
                }
            }
        }
        return EmptyTaskResult
    }

    context(_: TaskGraphExecutionContext)
    private suspend fun commonize(
        kotlinVersion: KotlinVersion,
        sharedPlatformSets: Set<List<Platform>>,
        compiler: KotlinNativeCompiler,
    ) {
        val sharedPlatforms = sharedPlatformSets.map { it.asCommonizerTarget() }.toSet()

        // TODO Maybe this should be separated into something more than a suspend function.
        val commonizerClasspath = kotlinDownloader.downloadKotlinCommonizerEmbeddable(kotlinVersion)

        compiler.konanDistribution.commonizerCache.writeCacheForUncachedTargets(sharedPlatforms) { todoOutputTargets ->
            val commonizerArgs = buildList {
                add("native-dist-commonize")
                add("-distribution-path"); add(compiler.konanDistribution.homeDir.absolutePathString())
                add("-output-path"); add(compiler.konanDistribution.commonizedRoot.absolutePathString())
                add("-output-targets"); add(todoOutputTargets.joinToString(separator = ";") { it.targetNameForCompiler })
            }

            spanBuilder("kotlin-native-distribution-commonize")
                .setAttribute("compiler-version", kotlinVersion.notation)
                .setListAttribute("commonizer-args", commonizerArgs)
                .use {
                    incrementalCache.execute(
                        key = "native-dist-commonize-$todoOutputTargets",
                        inputValues = mapOf("commonizerArgs" to commonizerArgs.joinToString()),
                        inputFiles = listOf(
                            compiler.konanDistribution.homeDir,
                            compiler.konanDistribution.commonizedRoot,
                            *commonizerClasspath.toTypedArray()
                        )
                    ) {
                        logger.infoNoConsole("Commonizing Kotlin/Native distribution...")
                        val result = processRunner.runJava(
                            jdk = compiler.jdk,
                            workingDir = Path("."),
                            mainClass = "org.jetbrains.kotlin.commonizer.cli.CommonizerCLI",
                            classpath = commonizerClasspath,
                            programArgs = commonizerArgs,
                            argsMode = ArgsMode.ArgFile(tempRoot = tempRoot),
                            outputMode = ProcessOutputMode.listen(LoggingProcessOutputListener(logger)),
                        )
                        if (result.exitCode.value != 0) {
                            userReadableError("Kotlin commonizer invocation failed (see errors above)")
                        }
                        return@execute IncrementalCache.ExecutionResult(emptyList())
                    }.outputFiles
                }
        }
    }

    object Name : ProjectTaskName<EmptyTaskResult>("commonizeNativeDistribution", "commonize native distribution")

    private val logger = LoggerFactory.getLogger(javaClass)
}

internal fun Model.nativePlatformSetsToCommonizeByKotlinVersion(): Map<KotlinVersion, Set<List<Platform>>> {
    val sharedPlatformSetsByKotlinVersion = mutableMapOf<KotlinVersion, MutableSet<List<Platform>>>()
    for (module in modules) {
        for (fragment in module.fragments) {
            val platforms = fragment.platforms.filter { it.isDescendantOf(Platform.NATIVE) }
            if (platforms.size > 1) {
                val kotlinVersion = fragment.settings.kotlin.version
                sharedPlatformSetsByKotlinVersion.getOrPut(kotlinVersion) { mutableSetOf() } += platforms.toList()
            }
        }
    }
    return sharedPlatformSetsByKotlinVersion
}
