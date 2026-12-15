/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.engine

import org.jetbrains.amper.events.payload.TaskMonikerSpec
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Fragment
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.TaskId
import org.jetbrains.amper.frontend.doCapitalize
import org.jetbrains.amper.tasks.ProjectTasksBuilder.Companion.testSuffix
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.native.swiftpm.XcodebuildPlatform
import org.jetbrains.amper.util.BuildType

/**
 * Represents a [Task] name;
 * Provides an internal [id] for the execution engine purposes;
 * and a user-visible [renderOperationMonikerWidget] as well.
 *
 */
abstract class TaskName<out R : TaskResult> protected constructor(
    /**
     * Engine-level internal task id that identifies the task.
     */
    val id: TaskId,
    /**
     * A builder for creating a user-visible presentation of the root task operation in the status widget.
     *
     * TODO: Maybe use Bundle here somehow?
     */
    val spec: TaskMonikerSpec,
) {
    final override fun equals(other: Any?): Boolean = other is TaskName<*> && other.id == id

    final override fun hashCode(): Int = id.hashCode()

    override fun toString(): String = "TaskName(id=${id.value}, spec=$spec)"
}

abstract class ProjectTaskName<out R : TaskResult>(
    internalName: String,
    operationMoniker: String,
) : TaskName<R>(
    id = TaskId(internalName),
    spec = TaskMonikerSpec.ProjectScoped(operationMoniker.also { require(it.isNotBlank()) { "blank `operationMoniker`" } }),
)

abstract class ModuleTaskName<out R : TaskResult>(
    module: AmperModule,
    internalName: String,
    operationMoniker: String,
) : TaskName<R>(
    id = TaskId.moduleTask(module, internalName),
    spec = TaskMonikerSpec.ModuleScoped(
        moduleName = module.userReadableName,
        operationMoniker = operationMoniker.also { require(it.isNotBlank()) { "blank `operationMoniker`" } },
    ),
)

abstract class XcodebuildTaskName<out R : TaskResult>(
    module: AmperModule,
    platform: XcodebuildPlatform,
    internalName: String,
    operationMoniker: String,
) : ModuleTaskName<R>(
    module = module,
    internalName = "${internalName}${platform.sdk.doCapitalize()}",
    operationMoniker = "$operationMoniker ${platform.destination}",
)

data class Compilation(
    val module: AmperModule,
    val platform: Platform,
    val isTest: Boolean = false,
    val buildType: BuildType? = null,
) {
    init {
        require(platform.isLeaf) { "$platform is not a leaf platform" }
        require(platform != Platform.JVM || buildType == null) { "BuildType must not be present in task names for JVM" }
    }
}

abstract class CompilationTaskName<out R : TaskResult>(
    compilation: Compilation,
    internalName: String,
    operationMoniker: String,
    suffix: String = "",
) : TaskName<R>(
    id = TaskId.moduleTask(
        compilation.module,
        "${internalName}${compilation.platform.pretty.replaceFirstChar { it.uppercase() }}" +
                "${compilation.isTest.testSuffix}${compilation.buildType?.name.orEmpty()}$suffix",
    ),
    spec = TaskMonikerSpec.CompilationScoped(
        moduleName = compilation.module.userReadableName,
        platform = compilation.platform.pretty,
        isTest = compilation.isTest,
        buildType = compilation.buildType?.value,
        operationMoniker = operationMoniker.also { require(it.isNotBlank()) { "blank `operationMoniker`" } },
    ),
)

abstract class FragmentTaskName<out R : TaskResult>(
    fragment: Fragment,
    internalName: String,
    operationMoniker: String,
) : TaskName<R>(
    id = TaskId.moduleTask(fragment.module, "$internalName${fragment.name.doCapitalize()}"),
    spec = TaskMonikerSpec.FragmentScoped(
        moduleName = fragment.module.userReadableName,
        fragmentName = fragment.name,
        operationMoniker = operationMoniker.also { require(it.isNotBlank()) { "blank `operationMoniker`" } },
    ),
)
