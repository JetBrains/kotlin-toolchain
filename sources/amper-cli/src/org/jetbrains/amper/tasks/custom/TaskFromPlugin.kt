/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.custom

import com.github.ajalt.mordant.terminal.Terminal
import org.jetbrains.amper.cli.context.AmperBuildOutputRoot
import org.jetbrains.amper.cli.logging.infoNoConsole
import org.jetbrains.amper.cli.telemetry.setAmperModule
import org.jetbrains.amper.cli.userReadableError
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.TaskName
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.events.payload.TaskMonikerSpec
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Fragment
import org.jetbrains.amper.frontend.api.toStableJsonLikeString
import org.jetbrains.amper.frontend.plugins.GeneratedPathKind
import org.jetbrains.amper.frontend.plugins.TaskFromPluginDescription
import org.jetbrains.amper.frontend.plugins.generated.ShadowCompilationArtifact
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.tasks.EmptyTaskResult
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.artifacts.CinteropDefFileArtifact
import org.jetbrains.amper.tasks.artifacts.JvmResourcesDirArtifact
import org.jetbrains.amper.tasks.artifacts.KotlinJavaSourceDirArtifact
import org.jetbrains.amper.tasks.artifacts.api.Artifact
import org.jetbrains.amper.tasks.artifacts.api.ArtifactSelector
import org.jetbrains.amper.tasks.artifacts.api.ArtifactTask
import org.jetbrains.amper.tasks.jvm.JvmClassesJarTask
import org.jetbrains.amper.tasks.jvm.JvmMergedClassesTask
import org.jetbrains.amper.tasks.jvm.JvmRuntimeClasspathTask
import org.jetbrains.amper.telemetry.spanBuilder
import org.jetbrains.amper.telemetry.use
import org.jetbrains.amper.util.StandardStreamsCapture
import org.slf4j.LoggerFactory
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.reflect.jvm.kotlinFunction

internal class TaskFromPlugin(
    val module: AmperModule,
    val description: TaskFromPluginDescription,
    val buildOutputRoot: AmperBuildOutputRoot,
    val incrementalCache: IncrementalCache,
    val terminal: Terminal,
    private val compilationResults: Map<ShadowCompilationArtifact, CompilationArtifactDependency>,
    private val runtimeClasspathDependency: TaskDependency<JvmRuntimeClasspathTask.Result>,
) : ArtifactTask<EmptyTaskResult> {

    class ExternalTaskGeneratedKotlinJavaSourcesArtifact(
        buildOutputRoot: AmperBuildOutputRoot,
        fragment: Fragment,
        path: Path,
    ) : KotlinJavaSourceDirArtifact(buildOutputRoot, fragment, path)

    class ExternalTaskGeneratedJvmResourcesArtifact(
        buildOutputRoot: AmperBuildOutputRoot,
        fragment: Fragment,
        path: Path,
    ) : JvmResourcesDirArtifact(buildOutputRoot, fragment, path)

    class ExternalTaskGeneratedCinteropDefFileArtifact(
        buildOutputRoot: AmperBuildOutputRoot,
        fragment: Fragment,
        path: Path,
    ) : CinteropDefFileArtifact(buildOutputRoot, fragment, path)

    override val taskName = Name(description)

    override val consumes: List<ArtifactSelector<*, *>> = emptyList()

    override val produces: List<Artifact> = description.outputs
        .mapNotNull { (path, outputMark) ->
            when (outputMark?.kind) {
                null -> null
                GeneratedPathKind.KotlinSources,
                GeneratedPathKind.JavaSources,
                    -> ExternalTaskGeneratedKotlinJavaSourcesArtifact(
                    buildOutputRoot = buildOutputRoot,
                    fragment = outputMark.associateWith,
                    path = path.value,
                )
                GeneratedPathKind.JvmResources -> ExternalTaskGeneratedJvmResourcesArtifact(
                    buildOutputRoot = buildOutputRoot,
                    fragment = outputMark.associateWith,
                    path = path.value,
                )
                GeneratedPathKind.CinteropDefFile -> ExternalTaskGeneratedCinteropDefFileArtifact(
                    buildOutputRoot = buildOutputRoot,
                    fragment = outputMark.associateWith,
                    path = path.value,
                )
            }
        }

    sealed interface CompilationArtifactDependency {
        class Classes(val dep: TaskDependency<JvmMergedClassesTask.Result>): CompilationArtifactDependency
        class Jar(val dep: TaskDependency<JvmClassesJarTask.Result>): CompilationArtifactDependency
    }

    override val executionPool: ExecutionPool
        // Better be conservative until we provide a way for the plugin authors to specify this
        get() = ExecutionPool.CpuIntensive

    override fun injectConsumes(artifacts: Map<ArtifactSelector<*, *>, List<Artifact>>) {
        // No need to consume anything, because we match inputs by paths already
    }

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(
        dependenciesResult: List<TaskResult>,
    ): EmptyTaskResult {
        compilationResults.forEach { [artifact, dependency] ->
            when (dependency) {
                is CompilationArtifactDependency.Classes -> artifact.artifact = dependency.dep.result.path
                is CompilationArtifactDependency.Jar -> artifact.artifact = dependency.dep.result.jarPath
            }
        }

        val doNotUseExecutionAvoidance = description.explicitOptOutOfExecutionAvoidance ||
                // We do not use execution-avoidance if there are no outputs declared.
                description.outputs.isEmpty()

        if (doNotUseExecutionAvoidance) {
            logger.debug("No outputs declared, not using execution avoidance")
            doExecuteTaskAction(
                taskRuntimeClasspath = runtimeClasspathDependency.result.jvmRuntimeClasspath,
            )
            return EmptyTaskResult
        }

        incrementalCache.execute(
            key = taskName.id.value,
            inputValues = mapOf(
                "action" to description.actionClassJvmName + '.' + description.actionFunctionJvmName,
                "arguments" to description.actionArguments.toStableJsonLikeString(),
            ),
            inputFiles = buildList {
                addAll(runtimeClasspathDependency.result.jvmRuntimeClasspath)
                for (input in description.inputs) add(input.path.value)
                for (resolvedRequest in description.requestedClasspaths) addAll(resolvedRequest.node.resolvedFiles)
                for (sourcesRequest in description.requestedModuleSources) addAll(sourcesRequest.node.sourceDirectories)
                for (artifactRequest in description.requestedCompilationArtifacts) add(artifactRequest.node.artifact)
            },
        ) {
            doExecuteTaskAction(
                taskRuntimeClasspath = runtimeClasspathDependency.result.jvmRuntimeClasspath,
            )
            IncrementalCache.ExecutionResult(
                outputFiles = description.outputs.map { it.path.value }
                    .filter { it.exists() },
            )
        }

        return EmptyTaskResult
    }

    private suspend fun doExecuteTaskAction(
        taskRuntimeClasspath: List<Path>,
    ) {
        // TODO: Cache the classloader per plugin?
        val classLoader = URLClassLoader(
            taskName.id.value,
            taskRuntimeClasspath.map { it.toUri().toURL() }.toTypedArray(),
            ClassLoader.getPlatformClassLoader(),
        )

        val actionFacade = classLoader.loadClass(description.actionClassJvmName)
        val actionMethod = actionFacade.methods.first { it.name == description.actionFunctionJvmName }.kotlinFunction!!
        val marshaller = ValueMarshaller(classLoader)
        val argumentsMap = description.actionArguments.refinedChildren.entries.associateBy(
            keySelector = { [name, _] -> actionMethod.parameters.first { it.name == name } },
            valueTransform = { [_, kv] -> marshaller.marshallValue(kv.value) },
        )

        spanBuilder("Run task '${description.name}' from plugin '${description.pluginId.value}'")
            .setAmperModule(module)
            .setAttribute("taskName", description.name)
            .setAttribute("pluginId", description.pluginId.value)
            .setAttribute("action", description.actionFunctionJvmName)
            .use {
                val currentThread = Thread.currentThread()
                val oldClassloader = currentThread.contextClassLoader
                try {
                    currentThread.contextClassLoader = classLoader
                    StandardStreamsCapture.capturing(
                        onStderrLine = { logger.error("${tagForLogs()} $it") },
                        onStdoutLine = {
                            logger.infoNoConsole(it)
                            val fullTaskId = terminal.theme.muted(tagForLogs())
                            terminal.println("$fullTaskId $it")
                        },
                    ) {
                        actionMethod.callBy(argumentsMap)
                    }
                } catch (e: InvocationTargetException) {
                    val targetException = e.targetException
                    context(classLoader) {
                        elideSystemStackTracePart(targetException)
                    }

                    userReadableError(targetException.stackTraceToString())
                } finally {
                    currentThread.contextClassLoader = oldClassloader
                }
            }
    }

    // TODO revisit how we present this
    // This currently happens to match the internal ID, but it is just a happy accident and has no reason to
    private fun tagForLogs(): String = "[${module.userReadableName}][${description.name}@${description.pluginId.value}]"

    private val logger = LoggerFactory.getLogger(javaClass)

    class Name(description: TaskFromPluginDescription) : TaskName<EmptyTaskResult>(
        id = description.backendTaskId,
        spec = TaskMonikerSpec.FromPlugin(
            moduleName = description.enabledIn.userReadableName,
            pluginId = description.pluginId.value,
            name = description.name,
        ),
    )
}

/**
 * We do not include the "system" part of the stack trace, only the user-code part.
 */
context(userCodeClassLoader: ClassLoader)
private fun elideSystemStackTracePart(throwable: Throwable) {
    val stackTrace = throwable.stackTrace.toList()

    // Remove the "system" part of the stacktrace - it is of no interest to the user.
    throwable.stackTrace = stackTrace.subList(
        fromIndex = 0,
        toIndex = stackTrace.indexOfLast { it.classLoaderName == userCodeClassLoader.name } + 1,
    ).map { it.withoutClassloaderName() }.toTypedArray()

    throwable.cause?.let { elideSystemStackTracePart(it) }
}

private fun StackTraceElement.withoutClassloaderName() = StackTraceElement(
    /* classLoaderName = */ null,  // remove the classloader name
    /* moduleName = */ moduleName,
    /* moduleVersion = */ moduleVersion,
    /* declaringClass = */ className,
    /* methodName = */ methodName,
    /* fileName = */ fileName,
    /* lineNumber = */lineNumber,
)