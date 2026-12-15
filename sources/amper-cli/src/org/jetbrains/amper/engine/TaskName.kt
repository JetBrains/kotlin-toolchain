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

class AdHocTaskName internal constructor(
    id: TaskId,
    spec: TaskMonikerSpec,
) : TaskName<TaskResult>(id, spec)

fun TaskName(id: TaskId, spec: TaskMonikerSpec): TaskName<TaskResult> = AdHocTaskName(id, spec)

/**
 * Constructs a project-scoped (global) task name.
 *
 * @param internalName a part of the [TaskId]
 * @param operationMoniker user-readable operation moniker.
 */
fun TaskName(
    internalName: String,
    operationMoniker: String,
): TaskName<TaskResult> {
    require(operationMoniker.isNotBlank()) { "blank `operationMoniker`" }
    return AdHocTaskName(
        id = TaskId(internalName),
        spec = TaskMonikerSpec.ProjectScoped(operationMoniker),
    )
}

/**
 * Constructs a module-scoped task name.
 *
 * NOTE: Prefer using a [org.jetbrains.amper.tasks.TaskNameFactory.Module] for non-adhoc tasks.
 *
 * @param internalName a part of the [TaskId]
 * @param operationMoniker user-readable operation moniker.
 */
fun TaskName(
    module: AmperModule,
    internalName: String,
    operationMoniker: String,
): TaskName<TaskResult> {
    require(operationMoniker.isNotBlank()) { "blank `operationMoniker`" }
    return AdHocTaskName(
        id = TaskId.moduleTask(module, internalName),
        spec = TaskMonikerSpec.ModuleScoped(
            moduleName = module.userReadableName,
            operationMoniker = operationMoniker,
        ),
    )
}

/**
 * Constructs an xcodebuild platform-scoped task name.
 */
fun TaskName(
    module: AmperModule,
    xcodebuildPlatform: XcodebuildPlatform,
    internalName: String,
    operationMoniker: String,
): TaskName<TaskResult> = AdHocTaskName(
    id = TaskId.moduleTask(module, "${internalName}${xcodebuildPlatform.sdk.doCapitalize()}"),
    spec = TaskMonikerSpec.ModuleScoped(
        moduleName = module.userReadableName,
        operationMoniker = "$operationMoniker ${xcodebuildPlatform.destination}".also {
            require(it.isNotBlank()) { "blank `operationMoniker`" }
        },
    ),
)

/**
 * Constructs a compilation-scoped task name. Given parameters describe a compilation.
 *
 * NOTE: Prefer using a [org.jetbrains.amper.tasks.TaskNameFactory.LeafPlatform] for non-adhoc tasks.
 *
 * @param internalName a part of the [TaskId]
 * @param operationMoniker user-readable operation moniker.
 */
fun TaskName(
    module: AmperModule,
    platform: Platform,
    isTest: Boolean = false,
    buildType: BuildType? = null,
    suffix: String = "",
    internalName: String,
    operationMoniker: String,
): TaskName<TaskResult> {
    require(operationMoniker.isNotBlank()) { "blank `operationMoniker`" }
    require(platform.isLeaf) { "$platform is not a leaf platform" }
    require(platform != Platform.JVM || buildType == null) { "BuildType must not be present in task names for JVM" }

    val uppercasePlatform = platform.pretty.replaceFirstChar { it.uppercase() }
    val buildTypeSuffix = buildType?.name ?: ""
    val testSuffix = isTest.testSuffix
    return AdHocTaskName(
        id = TaskId.moduleTask(module, "${internalName}$uppercasePlatform$testSuffix$buildTypeSuffix$suffix"),
        spec = TaskMonikerSpec.CompilationScoped(
            moduleName = module.userReadableName,
            platform = platform.pretty,
            isTest = isTest,
            buildType = buildType?.value,
            operationMoniker = operationMoniker,
        ),
    )
}

/**
 * Constructs a fragment-scoped task name.
 *
 * NOTE: Prefer using a [org.jetbrains.amper.tasks.TaskNameFactory.Fragment] for non-adhoc tasks.
 *
 * @param internalName a part of the [TaskId]
 * @param operationMoniker user-readable operation moniker.
 */
fun TaskName(
    fragment: Fragment,
    internalName: String,
    operationMoniker: String,
): TaskName<TaskResult> {
    require(operationMoniker.isNotBlank()) { "blank `operationMoniker`" }
    return AdHocTaskName(
        id = TaskId.moduleTask(fragment.module, "$internalName${fragment.name.doCapitalize()}"),
        spec = TaskMonikerSpec.FragmentScoped(
            moduleName = fragment.module.userReadableName,
            fragmentName = fragment.name,
            operationMoniker = operationMoniker,
        ),
    )
}