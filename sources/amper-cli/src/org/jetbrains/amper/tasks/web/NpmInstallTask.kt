/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.web

import kotlinx.serialization.json.Json
import org.jetbrains.amper.ProcessRunner
import org.jetbrains.amper.cli.logging.infoNoConsole
import org.jetbrains.amper.cli.userReadableError
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.Task
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.incrementalcache.executeForFiles
import org.jetbrains.amper.jar.useZipFile
import org.jetbrains.amper.nodejs.NodeJsProvider
import org.jetbrains.amper.pnpm.PnpmProvider
import org.jetbrains.amper.processes.output.ProcessOutputMode
import org.jetbrains.amper.tasks.ResolveExternalDependenciesTask
import org.jetbrains.amper.tasks.TaskOutputRoot
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.native.filterLoadableKLibs
import org.jetbrains.amper.tasks.web.NpmInstallTask.Companion.json
import org.jetbrains.amper.telemetry.spanBuilder
import org.jetbrains.amper.telemetry.use
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.pathString
import kotlin.io.path.writeText

/**
 * Collects all klib dependencies, inspects each for a `package.json` file,
 * merges all discovered NPM dependencies into a single `package.json`,
 * and installs them using pnpm.
 */
class NpmInstallTask(
    val module: AmperModule,
    val platform: Platform,
    private val taskOutputPath: TaskOutputRoot,
    override val taskName: Name,
    private val processRunner: ProcessRunner,
    private val incrementalCache: IncrementalCache,
    private val nodeJsProvider: NodeJsProvider,
    private val pnpmProvider: PnpmProvider,
    private val externalDependencies: TaskDependency<ResolveExternalDependenciesTask.Result>,
) : Task<NpmInstallTask.Result> {
    override val executionPool: ExecutionPool
        get() = ExecutionPool.IoIntensive

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): Result {
        val runtimeClasspath = externalDependencies.result.runtimeClasspath
            .distinct()
            .filterLoadableKLibs()

        val nodeModulesPath = incrementalCache.executeForFiles(
            "${taskName.id.value}-extract-npm-dependencies",
            inputValues = emptyMap(),
            inputFiles = runtimeClasspath,
        ) {
            val uniqueNpmDependencies = extractAllNpmDependencies(runtimeClasspath, logger::warn)

            if (uniqueNpmDependencies.isEmpty()) {
                logger.debug("No npm dependencies found in klib files for module '${module.userReadableName}'")
                return@executeForFiles emptyList()
            }

            val outputDir = taskOutputPath.path.createDirectories()

            incrementalCache.executeForFiles(
                "${taskName.id.value}-install-npm-dependencies",
                inputFiles = emptyList(),
                inputValues = uniqueNpmDependencies
            ) {
                val packageJsonString = buildPackageJson(
                    module.userReadableName,
                    uniqueNpmDependencies,
                )

                val packageJsonPath = taskOutputPath.path.resolve(PACKAGE_JSON).also {
                    it.writeText(
                        packageJsonString
                    )
                }

                logger.debug(
                    "Generated package.json with {} npm dependencies at {}",
                    uniqueNpmDependencies.size,
                    packageJsonPath
                )

                val pnpm = context(executionContext.eventSink) {
                    pnpmProvider.downloadPnpm(PNPM_VERSION)
                }

                spanBuilder("pnpm install").use {
                    processRunner.disablePnpmUpdateNotifier(
                        workingDir = outputDir,
                        pnpm = pnpm,
                        logger = logger,
                        span = it,
                    )

                    // TODO maybe we could use --reporter=ndjson and parse events to report some progress
                    val result = processRunner.runProcess(
                        workingDir = outputDir,
                        command = [pnpm.executable.pathString, "install"],
                        span = it,
                        outputMode = ProcessOutputMode.captureStderr(),
                    )
                    if (result.exitCode.value != 0) {
                        userReadableError("pnpm install failed with exit code ${result.exitCode}:\n${result.stderr}")
                    }
                }
                logger.infoNoConsole("pnpm install completed successfully")

                listOf(packageJsonPath.resolveSibling(NODE_MODULES))
            }
        }

        return Result(
            nodeModulesPath = nodeModulesPath.singleOrNull(),
        )
    }

    internal companion object {
        val json = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
        }
    }

    class Result(
        val nodeModulesPath: Path?,
    ) : TaskResult

    private val logger = LoggerFactory.getLogger(javaClass)

    class Name(compilation: Compilation) : CompilationTaskName<Result>(
        compilation = compilation,
        internalName = "npmInstall",
        operationMoniker = "installing npm dependencies",
    )
}

internal fun extractAllNpmDependencies(
    runtimeClasspath: List<Path>,
    onWarn: (String) -> Unit,
): Map<String, String> {
    val resultedDependencies = mutableMapOf<String, NpmVersionCandidate>()

    runtimeClasspath
        .flatMap { klibPath ->
            readPackageJsonDependenciesFromKlib(klibPath)
        }
        .forEach { (name, versionCandidate) ->
            val existing = resultedDependencies[name]

            if (existing != null && existing.version != versionCandidate.version) {
                onWarn(
                    "Conflicting npm dependency versions for '$name': " +
                            "'${existing.version}' (from ${existing.klibPath} vs " +
                            "'${versionCandidate.version}' (from ${versionCandidate.klibPath}). " +
                            "Using '${versionCandidate.version}'."
                )
            }
            resultedDependencies[name] = versionCandidate
        }

    return resultedDependencies
        .mapValues { [_, value] -> value.version }
}

/**
 * Reads the `package.json` file from inside a klib and returns the `dependencies` with information about source klib
 */
private fun readPackageJsonDependenciesFromKlib(klibPath: Path): List<NpmDependencyCandidate> {
    klibPath.useZipFile { zip ->
        val packageJsonEntry = zip.entries().asSequence()
            .firstOrNull { it.name == "package.json" }
            ?: return emptyList()

        val content = zip.getInputStream(packageJsonEntry).bufferedReader().readText()

        val packageJson = json.decodeFromString<PackageJson>(content)

        return packageJson.dependencies
            .map { [name, version] ->
                NpmDependencyCandidate(
                    name,
                    NpmVersionCandidate(version, klibPath)
                )
            }
    }
}

internal fun buildPackageJson(
    moduleName: String,
    dependencies: Map<String, String>,
): String {
    val packageJson = PackageJson(
        name = moduleName,
        version = "1.0.0",
        private = true,
        dependencies = dependencies,
    )

    return json.encodeToString(packageJson)
}

private class NpmDependencyCandidate(val name: String, val versionCandidate: NpmVersionCandidate)

private class NpmVersionCandidate(val version: String, val klibPath: Path)
