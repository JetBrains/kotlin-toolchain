/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.maven

import org.apache.maven.project.MavenProject
import org.jetbrains.amper.engine.TaskName
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.schema.MavenMojoSettings
import org.jetbrains.amper.frontend.schema.SchemaMavenCoordinates
import org.jetbrains.amper.frontend.schema.UnscopedCatalogDependency
import org.jetbrains.amper.frontend.schema.toMavenCoordinates
import org.jetbrains.amper.frontend.tree.CompleteObjectNode
import org.jetbrains.amper.frontend.tree.get
import org.jetbrains.amper.frontend.tree.instance
import org.jetbrains.amper.frontend.types.maven.amperMavenPluginId
import org.jetbrains.amper.maven.publish.createPlexusContainer
import org.jetbrains.amper.tasks.CommonTaskType
import org.jetbrains.amper.tasks.ModuleSequenceCtx
import org.jetbrains.amper.tasks.ProjectTasksBuilder
import org.jetbrains.amper.tasks.ProjectTasksBuilder.Companion.getTaskOutputPath
import org.jetbrains.amper.tasks.TaskNameFactory
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.getTaskName

// Set up maven tasks only for JVM modules. 
fun ProjectTasksBuilder.setupMavenCompatibilityTasks() {
    if (!includePluginTasks) {
        return
    }

    // Skip maven tasks registration if we have no maven plugins specified.
    if (context.projectContext.externalMavenPlugins.isEmpty()) return

    allModules().alsoPlatforms(Platform.JVM).withEach {
        // We create a Maven project once for every Amper run. This Maven project
        // then is shared between all mojo executions, so that any changes
        // done by one of them will be visible to others.
        val sharedMavenProject = DelegatedMavenProject(MavenProject())
        val mojoTaskNamesByPhase = setupMavenPluginTasks(sharedMavenProject)
        setupUmbrellaMavenTasks(sharedMavenProject, mojoTaskNamesByPhase)
    }
}

context(taskBuilder: ProjectTasksBuilder)
private fun ModuleSequenceCtx.setupUmbrellaMavenTasks(
    sharedMavenProject: MavenProject,
    mojoTaskNamesByPhase: Map<KnownMavenPhase, List<TaskName<TaskResult>>>,
) {
    // Convenient helper, since we operate only for the JVM platform and specific module.
    operator fun TaskNameFactory.LeafPlatform.invoke(isTest: Boolean) = getTaskName(module, Platform.JVM, isTest)

    // Register "before" and "after" tasks for each phase.
    KnownMavenPhase.entries.forEach { phase ->
        // Register before task
        taskBuilder.tasks.registerTask(
            task = phase.createBeforeTask(sharedMavenProject),
            dependsOn = buildList {
                phase.dependsOn?.afterTaskName?.let(::add)
                when (phase) {
                    KnownMavenPhase.`generate-sources` ->
                        add(CommonTaskType.Dependencies.getTaskName(module, Platform.JVM, isTest = false))
                    KnownMavenPhase.`generate-test-sources` ->
                        add(CommonTaskType.Dependencies.getTaskName(module, Platform.JVM, isTest = true))
                    KnownMavenPhase.compile ->
                        add(CommonTaskType.Compile.getTaskName(module, Platform.JVM, isTest = false))
                    KnownMavenPhase.`test-compile` ->
                        add(CommonTaskType.Compile.getTaskName(module, Platform.JVM, isTest = true))
                    KnownMavenPhase.`prepare-package` ->
                        add(CommonTaskType.Test.getTaskName(module, Platform.JVM))
                    else -> Unit
                }
            },
        )

        // Register after task (depends on before task and previous phase after task)
        taskBuilder.tasks.registerTask(
            task = AfterMavenPhaseTask(
                taskName = phase.afterTaskName,
                module = module,
                isTest = phase.isTest,
            ),
            dependsOn = buildList {
                add(phase.beforeTaskName)
                phase.dependsOn?.afterTaskName?.let(::add)
                addAll(mojoTaskNamesByPhase[phase].orEmpty())
            },
        )
    }
}

context(taskBuilder: ProjectTasksBuilder)
private fun ModuleSequenceCtx.setupMavenPluginTasks(sharedMavenProject: MavenProject): Map<KnownMavenPhase, List<TaskName<TaskResult>>> {
    val mojoTaskNamesByPhase = mutableMapOf<KnownMavenPhase, MutableList<TaskName<TaskResult>>>()
    module.amperMavenPluginsDescriptions.forEach plugin@{ pluginDescription ->
        // TODO What actual classloader to place here? Do we even need maven mojos to be aware of
        //  amper classes? Should classes be shared between different maven mojos/plugins?
        //  Even instances of plexus beans that are discovered on the classpath?
        val container = createPlexusContainer(KnownMavenPhase::class.java.classLoader)

        // Adjust the Maven API class loader (that is used as a "parent" for plugin classloaders) 
        // so that classes that are already on the Amper classpath won't be loaded twice for 
        // plugins that depend on these classes.
        container.classRealmManager.mavenApiRealm.apply {
            importFrom(container.containerRealm, "org.apache.maven.doxia")
            importFrom(container.containerRealm, "org.apache.maven.reporting")
            importFrom(container.containerRealm, "org.apache.velocity")
        }

        // Create mojo execution tasks.
        val mojoTasks = pluginDescription.mojos.mapNotNull { mojo ->
            val mavenCompatPluginId = amperMavenPluginId(pluginDescription, mojo)

            // There must be a node, at least to read "enabled" property.
            val mojoSettings = module.mavenPluginSettings.backingTree[mavenCompatPluginId]
                ?.let { it as? CompleteObjectNode }
                ?.instance<MavenMojoSettings>()
                ?: return@mapNotNull null

            if (!mojoSettings.enabled) return@mapNotNull null

            val configurationNode = mojoSettings.backingTree["configuration"]?.let { it as? CompleteObjectNode }
            val dumpedProperties = configurationNode?.mavenXmlDump(module.source.moduleDir) { key ->
                key != "enabled"
            }?.prependIndent("  ") ?: ""

            val configString = "<properties>\n$dumpedProperties\n</properties>"

            val mavenPlugin = MavenPlugin().apply {
                artifactId = pluginDescription.artifactId
                groupId = pluginDescription.groupId
                version = pluginDescription.version
                dependencies = mojoSettings.dependencies
                    ?.map {
                        when (it) {
                            is SchemaMavenCoordinates -> it.toMavenCoordinates()
                            is UnscopedCatalogDependency -> error("Catalog dependencies should be substituted earlier")
                        }
                    }
                    ?.map {
                        MavenDependency(
                            groupId = it.groupId,
                            artifactId = it.artifactId,
                            version = it.version?.value,
                            type = "jar",
                            scope = MavenArtifact.SCOPE_RUNTIME,
                        )
                    }.orEmpty()
            }

            val taskName = TaskName(module, mavenCompatPluginId, "running maven goal `$mavenCompatPluginId`")
            ExecuteMavenMojoTask(
                taskName = taskName,
                module = module,
                buildOutputRoot = taskBuilder.context.getTaskOutputPath(taskName),
                terminal = taskBuilder.context.terminal,
                plexus = container,
                mavenPlugin = mavenPlugin,
                mojo = mojo,
                mavenProject = sharedMavenProject,
                configString = configString,
            )
        }

        // Register mojo execution tasks and link them to the phases.
        mojoTasks.forEach { mojoTask ->
            // Set the verify phase as default, so it will set up basic knowledge about the project for maven.
            val phase = mojoTask.mojo.phase?.let(KnownMavenPhase::get) ?: KnownMavenPhase.verify
            taskBuilder.tasks.registerTask(mojoTask, dependsOn = phase.beforeTaskName)
            mojoTaskNamesByPhase.getOrPut(phase) { mutableListOf() }.add(mojoTask.taskName)
        }
    }
    return mojoTaskNamesByPhase.mapValues { entry -> entry.value.toList() }
}
