/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.ksp

import org.jetbrains.amper.CliReportingMavenResolver
import org.jetbrains.amper.ProcessRunner
import org.jetbrains.amper.cli.context.AmperBuildOutputRoot
import org.jetbrains.amper.cli.context.AmperProjectTempRoot
import org.jetbrains.amper.cli.logging.infoNoConsole
import org.jetbrains.amper.compilation.KotlinNativeCompiler
import org.jetbrains.amper.compilation.jvmModuleName
import org.jetbrains.amper.compilation.klibUniqueName
import org.jetbrains.amper.compilation.serializableCompilationSettings
import org.jetbrains.amper.compilation.singleLeafFragment
import org.jetbrains.amper.core.AmperUserCacheRoot
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Fragment
import org.jetbrains.amper.frontend.LeafFragment
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.aomBuilder.kspGeneratedClassesPath
import org.jetbrains.amper.frontend.aomBuilder.kspGeneratedJavaSourcesPath
import org.jetbrains.amper.frontend.aomBuilder.kspGeneratedKotlinSourcesPath
import org.jetbrains.amper.frontend.aomBuilder.kspGeneratedResourcesPath
import org.jetbrains.amper.frontend.dr.resolver.ModuleDependencies.Companion.toRepository
import org.jetbrains.amper.frontend.dr.resolver.toIncrementalCacheResult
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.incrementalcache.executeForFiles
import org.jetbrains.amper.kotlin.native.toKonanPlatform
import org.jetbrains.amper.ksp.Ksp
import org.jetbrains.amper.ksp.KspCommonConfig
import org.jetbrains.amper.ksp.KspCompilationType
import org.jetbrains.amper.ksp.KspConfig
import org.jetbrains.amper.ksp.KspJsConfig
import org.jetbrains.amper.ksp.KspJvmConfig
import org.jetbrains.amper.ksp.KspNativeConfig
import org.jetbrains.amper.ksp.KspOutputPaths
import org.jetbrains.amper.ksp.WebBackend
import org.jetbrains.amper.ksp.downloadKspJars
import org.jetbrains.amper.problems.reporting.ProblemReporter
import org.jetbrains.amper.stdlib.collections.joinToString
import org.jetbrains.amper.stdlib.io.path.clean
import org.jetbrains.amper.tasks.ClasspathElementType
import org.jetbrains.amper.tasks.ClasspathProvider
import org.jetbrains.amper.tasks.TaskOutputRoot
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.artifacts.ArtifactTaskBase
import org.jetbrains.amper.tasks.artifacts.JvmResourcesDirArtifact
import org.jetbrains.amper.tasks.artifacts.KotlinJavaSourceDirArtifact
import org.jetbrains.amper.tasks.artifacts.Selectors
import org.jetbrains.amper.tasks.artifacts.api.Quantifier
import org.jetbrains.amper.tasks.identificationPhrase
import org.jetbrains.amper.tasks.jvm.JvmCompileTask
import org.jetbrains.amper.tasks.jvm.ProvideJdkTask
import org.jetbrains.amper.tasks.native.NativeCompileKlibTask
import org.jetbrains.amper.tasks.native.ProvideKotlinNativeCompilerTask
import org.jetbrains.amper.tasks.web.WebCompileKlibTask
import org.jetbrains.amper.telemetry.spanBuilder
import org.jetbrains.amper.telemetry.use
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.extension

internal class KspTask(
    override val taskName: Name,
    private val module: AmperModule,
    private val isTest: Boolean,
    private val fragments: List<Fragment>,
    private val platform: Platform,
    private val buildOutputRoot: AmperBuildOutputRoot,
    private val userCacheRoot: AmperUserCacheRoot,
    private val tempRoot: AmperProjectTempRoot,
    private val taskOutputRoot: TaskOutputRoot,
    private val incrementalCache: IncrementalCache,
    private val processRunner: ProcessRunner,
    private val jdkDependency: TaskDependency<ProvideJdkTask.Result>,
    private val processorClasspathDependency: TaskDependency<KspProcessorClasspathTask.Result>,
    private val nativeCompilerDependency: TaskDependency<ProvideKotlinNativeCompilerTask.Result>?,
    private val classpathElements: List<TaskDependency<ClasspathProvider>>,
    private val compilationDependencies: List<TaskDependency<TaskResult>>,
): ArtifactTaskBase<KspTask.Result>() {

    // Since the task runs third-party KSP processors, it's not known whether they will be CPU- or IO-intensive,
    // so we conservatively assume they're CPU-intensive.
    override val executionPool: ExecutionPool
        get() = ExecutionPool.CpuIntensive

    private val mavenResolver = CliReportingMavenResolver(userCacheRoot, incrementalCache)

    private val leafFragment = fragments
        .filterIsInstance<LeafFragment>()
        .find { it.platform == platform }
        ?: error("Cannot find leaf fragment for platform $platform")

    private val additionalSourceDirs by Selectors.fromMatchingFragments(
        KotlinJavaSourceDirArtifact::class,
        module = module,
        isTest = isTest,
        hasPlatforms = setOf(platform),
        quantifier = Quantifier.AnyOrNone,
    ).let { selector ->
        // This is needed to break the loop (for now as an ad-hoc selector composition)
        // TODO: Gather more cases and think of a cleaner way to express this.
        selector.copy(
            description =  "${selector.description} and not already generated by KSP",
            predicate = { selector.predicate(it) && it !is KspGeneratedKotlinJavaSourceDirArtifact },
        )
    }

    private val generatedKotlinSourceDir by KspGeneratedKotlinJavaSourceDirArtifact(
        buildOutputRoot,
        fragment = leafFragment,
        conventionPath = leafFragment.kspGeneratedKotlinSourcesPath(buildOutputRoot.path),
    )

    private val generatedJavaSourceDir by KspGeneratedKotlinJavaSourceDirArtifact(
        buildOutputRoot,
        fragment = leafFragment,
        conventionPath = leafFragment.kspGeneratedJavaSourcesPath(buildOutputRoot.path),
    )

    private val generatedJvmResourcesDir by JvmResourcesDirArtifact(
        buildOutputRoot,
        fragment = leafFragment,
        conventionPath = leafFragment.kspGeneratedResourcesPath(buildOutputRoot.path),
    )

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): Result {
        val jdk = jdkDependency.result.jdk

        val kspVersion = fragments.singleLeafFragment().settings.kotlin.ksp.version
        val kspJars = downloadKspCli(kspVersion)
        val ksp = Ksp(kspVersion, jdk, kspJars, processRunner)

        val kspProcessorClasspath = processorClasspathDependency.result.processorClasspath

        val classpathElementResults = classpathElements.map { it.result }
        val compileJvmModuleDependencies = classpathElementResults.filterIsInstance<JvmCompileTask.Result>()
            .flatMap { it.classesOutputRoots }
        val compilationDependencyResults = compilationDependencies.map { it.result }
        val compileNativeModuleDependencies = compilationDependencyResults.filterIsInstance<NativeCompileKlibTask.Result>()
            .flatMap { it.dependencyKlibs + listOfNotNull(it.compiledKlib) }
        val compileWebModuleDependencies = compilationDependencyResults.filterIsInstance<WebCompileKlibTask.Result>()
            .mapNotNull { it.compiledKlib }
        val additionalClasspath = classpathElementResults.flatMap { it.compileClasspath }
            .filter { it.extension != "aar" } // we get the extracted classes instead
        val compileLibraries = buildList {
            addAll(compileJvmModuleDependencies)
            addAll(compileNativeModuleDependencies)
            addAll(compileWebModuleDependencies)
            addAll(additionalClasspath)
        }

        val kspOutputs = KspOutputPaths(
            moduleBaseDir = module.source.moduleDir,
            // In the KSP Gradle plugin, the cache root is unique per target and per default source set of the
            // compilation (so, jvm/jvmMain, jvm/jvmTest, ...). In our case, each KSP task is already per platform and
            // per compilation (jvm/linuxX64/... + main/test), so we can use the task output root as a base for caches.
            cachesDir = taskOutputRoot.path / "ksp-cache",
            // Same reasoning as for the caches: one KSP task per platform and per compilation, so the task output root
            // gives each KSP process a temp dir of its own. This avoids issues with misbehaving libraries like the
            // sqlite-jdbc driver.
            // See KTC-5866 (and https://github.com/xerial/sqlite-jdbc/issues/1140#issuecomment-5600601414).
            jvmTempDir = taskOutputRoot.path / "jvm-temp",
            // For outputs, we need to follow the conventions so the IDE can import files seamlessly
            kotlinSourcesDir = generatedKotlinSourceDir.path,
            javaSourcesDir = generatedJavaSourceDir.path,
            resourcesDir = generatedJvmResourcesDir.path,
            classesDir = leafFragment.kspGeneratedClassesPath(buildOutputRoot.path),
        )
        ksp.runKsp(
            compileLibraries = compileLibraries,
            kspOutputPaths = kspOutputs,
            kspProcessorClasspath = kspProcessorClasspath,
            // TODO make sure we use the same JDK as for Kotlin compilation when it becomes customizable
            kotlinCompilationJdkHome = jdk.homeDir,
            nativeCompilerDependency = nativeCompilerDependency,
        )

        return Result(
            compileClasspath = listOf(kspOutputs.classesDir),
        )
    }

    context(_: ProblemReporter)
    private suspend fun downloadKspCli(kspVersion: String): List<Path> {
        val repositories = module.mavenResolveRepositories.map { it.toRepository() }.distinct()
        val kspDownloadConfiguration = mapOf(
            "respositories" to repositories.joinToString("|"),
        )
        return incrementalCache.execute("download-ksp-cli-$kspVersion", kspDownloadConfiguration, emptyList()) {
            spanBuilder("download-ksp-cli")
                .setAttribute("ksp-version", kspVersion)
                .use {
                    mavenResolver
                        .downloadKspJars(kspVersion, repositories)
                        .toIncrementalCacheResult()
                }
        }.outputFiles
    }

    context(_: TaskGraphExecutionContext)
    private suspend fun Ksp.runKsp(
        compileLibraries: List<Path>,
        kspOutputPaths: KspOutputPaths,
        kspProcessorClasspath: List<Path>,
        kotlinCompilationJdkHome: Path,
        nativeCompilerDependency: TaskDependency<ProvideKotlinNativeCompilerTask.Result>?,
    ) {
        val compilationSettings = fragments.singleLeafFragment().serializableCompilationSettings()
        val kspCompilationType = KspCompilationType.forPlatform(platform)
        val sources = (fragments.flatMap { it.sourceRoots } + additionalSourceDirs.map { it.path }).filter { it.exists() }
        val sharedConfig: KspConfig.Builder.() -> Unit = {
            // KSP sees the same module name as the compile task of the compilation it processes: the version-gated,
            // group-qualified JVM module name for JVM/Android, and the qualified klib unique name otherwise.
            moduleName = when (kspCompilationType) {
                KspCompilationType.JVM -> module.jvmModuleName(compilationSettings.kotlin.compilerVersion, isTest)
                else -> module.klibUniqueName(isTest)
            }

            if (platform == Platform.COMMON) {
                commonSourceRoots = sources
            } else {
                sourceRoots = sources
            }

            libraries = compileLibraries
            processorOptions = fragments.flatMap { it.settings.kotlin.ksp.processorOptions.entries }
                .associate { it.key.value to it.value.value }
        }
        val kspConfig = when (kspCompilationType) {
            KspCompilationType.Common -> KspCommonConfig(kspOutputPaths, compilationSettings) { sharedConfig() }
            KspCompilationType.JVM -> KspJvmConfig(kspOutputPaths, compilationSettings) {
                sharedConfig()
                javaSourceRoots = sources
                jdkHome = kotlinCompilationJdkHome
            }
            KspCompilationType.JS -> KspJsConfig(kspOutputPaths, compilationSettings) {
                sharedConfig()
                backend = when (platform) {
                    Platform.WASM_JS -> WebBackend.WASM
                    Platform.WASM_WASI -> WebBackend.WASM
                    Platform.JS -> WebBackend.JS
                    else -> error("Unsupported platform $platform for KSP JS compilation")
                }
            }
            KspCompilationType.Native -> KspNativeConfig(kspOutputPaths, compilationSettings) {
                sharedConfig()
                targetName = platform.schemaValue

                val nativeCompiler = requireNotNull(nativeCompilerDependency) {
                    "${ProvideKotlinNativeCompilerTask::class.simpleName} result is not found in dependencies of $taskName"
                }.result.compiler
                // Add stdlib and platform libs manually like in the KSP Gradle plugin (AMPER-4398).
                // https://github.com/google/ksp/blob/e1b8468309aeff7912420a202300751783d0b2c9/gradle-plugin/src/main/kotlin/com/google/devtools/ksp/gradle/KspAATask.kt#L474-L486
                libraries = compileLibraries + provisionRequiredNativePlatformLibs(nativeCompiler)
            }
        }
        val legacyListMode = KspConfig.needsLegacyListMode(kspVersion)
        val configuration = mapOf(
            "kspVersion" to this.kspVersion,
            "kspCompilationType" to kspCompilationType.name,
            "kspProcessorClasspath" to kspProcessorClasspath.joinToString("|"),
            "kspConfig" to kspConfig.toCommandLineOptions(kspConfig.projectBaseDir, legacyListMode).joinToString(" "),
        )
        val inputFiles = kspProcessorClasspath + sources + compileLibraries

        incrementalCache.executeForFiles("${taskName.id.value}-run-ksp", configuration, inputFiles) {
            kspOutputPaths.outputDirs.forEach { it.clean() }
            try {
                kspOutputPaths.jvmTempDir.clean()
            } catch (e: IOException) {
                // Deleting leftovers is only hygiene: this dir is used by a single KSP process at a time, so anything
                // in here is from a previous run, and its owner is long gone. This is why failures must not fail the
                // build: on Windows, files that a dead process left behind can still be locked for a while (by an
                // antivirus scan, for instance).
                logger.debug("Failed to clean the KSP JVM temp dir", e)
            }
            if (sources.isEmpty()) {
                logger.debug("No sources were found for ${fragments.identificationPhrase()}, skipping KSP")
            } else {
                logger.infoNoConsole("Running KSP on ${fragments.identificationPhrase()}")
                run(
                    compilationType = kspCompilationType,
                    processorClasspath = kspProcessorClasspath,
                    config = kspConfig,
                    tempRoot = tempRoot,
                    jvmTempDir = kspOutputPaths.jvmTempDir,
                )
            }
            kspOutputPaths.outputDirs
        }
    }

    /**
     * Provisions the stdlib and platform libs of the K/N distribution manually like
     * [in the KSP Gradle plugin](https://github.com/google/ksp/blob/e1b8468309aeff7912420a202300751783d0b2c9/gradle-plugin/src/main/kotlin/com/google/devtools/ksp/gradle/KspAATask.kt#L474-L486).
     *
     * KSP needs this to know about stdlib declarations (see AMPER-4398 for example failures).
     */
    private fun provisionRequiredNativePlatformLibs(nativeCompiler: KotlinNativeCompiler): List<Path> {
        val konanData = nativeCompiler.konanDistribution
        return buildList {
            if (konanData.stdlibDir.exists()) {
                add(konanData.stdlibDir)
            }
            addAll(konanData.platformLibs(platform.toKonanPlatform()))
        }
    }

    class Result(
        override val compileClasspath: List<Path>,
    ) : TaskResult, ClasspathProvider {
        override val classpathElementType: ClasspathElementType = ClasspathElementType.GeneratedClasses
    }

    companion object {
        private val logger: Logger = LoggerFactory.getLogger(KspTask::class.java)
    }

    class Name(compilation: Compilation) : CompilationTaskName<Result>(
        compilation = compilation,
        internalName = "ksp",
        operationMoniker = "processing sources with KSP",
    )
}
