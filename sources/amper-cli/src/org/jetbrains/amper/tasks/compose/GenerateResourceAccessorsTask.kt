/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.compose

import org.jetbrains.amper.cli.context.AmperBuildOutputRoot
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.frontend.Fragment
import org.jetbrains.amper.frontend.aomBuilder.composeResourcesGeneratedAccessorsPath
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.tasks.artifacts.PureArtifactTaskBase
import org.jetbrains.amper.tasks.artifacts.Selectors
import org.jetbrains.amper.tasks.artifacts.api.Quantifier
import org.jetbrains.compose.resources.generateResourceAccessors
import kotlin.io.path.createDirectory
import kotlin.io.path.exists

/**
 * See [generateResourceAccessors] step.
 */
class GenerateResourceAccessorsTask(
    buildOutputRoot: AmperBuildOutputRoot,
    incrementalCache: IncrementalCache,
    fragment: Fragment,
    packageName: String,
    packagingDir: String,
    makeAccessorsPublic: Boolean,
    generateResourceContentHashAnnotation: Boolean,
    resClassName: String,
) : PureArtifactTaskBase(buildOutputRoot, incrementalCache, "compose resources > generating code > accessors") {
    override val executionPool: ExecutionPool
        get() = ExecutionPool.IoIntensive

    private val packageName by extraInput(packageName)
    private val makeAccessorsPublic by extraInput(makeAccessorsPublic)
    private val generateResourceContentHashAnnotation by extraInput(generateResourceContentHashAnnotation)
    private val packagingDir by extraInput(packagingDir)
    private val resClassName by extraInput(resClassName)

    private val prepared by Selectors.fromFragment(
        type = PreparedComposeResourcesDirArtifact::class,
        fragment = fragment,
        quantifier = Quantifier.Single,
    )
    private val codeDir by ComposeResourcesAccessorsDirArtifact(
        buildOutputRoot = buildOutputRoot,
        fragment = fragment,
        conventionPath = fragment.composeResourcesGeneratedAccessorsPath(buildOutputRoot.path),
    )

    override suspend fun runIncrementally(executionContext: TaskGraphExecutionContext) {
        if (prepared.preparedPath.exists()) {
            generateResourceAccessors(
                packageName = packageName,
                qualifier = prepared.fragmentName,
                makeAccessorsPublic = makeAccessorsPublic,
                generateResourceContentHashAnnotation = generateResourceContentHashAnnotation,
                packagingDir = packagingDir,
                preparedResourcesDirectory = prepared.preparedPath,
                outputSourceDirectory = codeDir.path.createDirectory(),
                resClassName = resClassName,
            )
        }
    }
}
