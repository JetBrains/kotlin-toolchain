/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.compose

import org.jetbrains.amper.cli.context.AmperBuildOutputRoot
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.frontend.Fragment
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.tasks.artifacts.PureArtifactTaskBase
import org.jetbrains.amper.tasks.artifacts.Selectors
import org.jetbrains.amper.tasks.artifacts.api.Quantifier
import org.jetbrains.compose.resources.prepareResources
import kotlin.io.path.createDirectories
import kotlin.io.path.isHidden
import kotlin.io.path.walk

/**
 * See [prepareResources] step.
 */
class PrepareComposeResourcesTask(
    buildOutputRoot: AmperBuildOutputRoot,
    incrementalCache: IncrementalCache,
    fragment: Fragment,
    packagingDir: String,
) : PureArtifactTaskBase(buildOutputRoot, incrementalCache, "compose resources > processing") {
    override val executionPool: ExecutionPool
        // Depends. With big resource blobs this is totally IO-bound, because such resources are just copied.
        // With XML-heavy cases, can be CPU-bound.
        // We put CPU-bound here per "conservativeness" guidelines;
        // however, in practice such tasks are very fast anyway.
        get() = ExecutionPool.CpuIntensive

    private val sourceDirs by Selectors.fromFragment(
        type = ComposeResourcesSourceDirArtifact::class,
        fragment = fragment,
        quantifier = Quantifier.AtLeastOne,
    )

    private val prepared by PreparedComposeResourcesDirArtifact(
        buildOutputRoot = buildOutputRoot,
        fragment = fragment,
        packagingDir = packagingDir,
        conventionPath = fragment.preparedComposeResourcesConventionPath(buildOutputRoot.path),
    )

    override suspend fun runIncrementally(executionContext: TaskGraphExecutionContext) {
        if (!sourceDirs.all { sourceDir -> sourceDir.path.walk().any { !it.isHidden() } }) {
            return
        }

        for (sourceDirArtifact in sourceDirs) {
            prepareResources(
                qualifier = prepared.fragmentName,
                originalResourcesDir = sourceDirArtifact.path,
                outputDirectory = prepared.preparedPath.createDirectories(),
            )
        }
    }
}
