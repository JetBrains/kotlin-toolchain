/*
 * Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.java

import org.jetbrains.amper.core.AmperUserCacheRoot
import org.jetbrains.amper.engine.TaskName
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.Fragment
import org.jetbrains.amper.frontend.schema.UnscopedDependency
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.tasks.AbstractResolveJvmExternalDependenciesTask
import org.jetbrains.amper.tasks.TaskResult

internal class ResolveJavaAnnotationProcessorDependenciesTask(
    override val taskName: TaskName<TaskResult>,
    module: AmperModule,
    private val fragments: List<Fragment>,
    userCacheRoot: AmperUserCacheRoot,
    incrementalCache: IncrementalCache,
) : AbstractResolveJvmExternalDependenciesTask(
    module,
    userCacheRoot,
    incrementalCache,
    "Java annotation processors for ",
) {

    override fun getMavenCoordinatesToResolve(): List<UnscopedDependency> =
        fragments.flatMap { it.settings.java.annotationProcessing.processors }
}
