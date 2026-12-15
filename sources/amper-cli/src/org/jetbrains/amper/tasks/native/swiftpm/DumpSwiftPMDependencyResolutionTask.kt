/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.native.swiftpm

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.ModuleTaskName
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.tasks.EmptyTaskResult
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.artifacts.ArtifactTaskBase
import kotlin.io.path.Path
import kotlin.io.path.outputStream

class DumpSwiftPMDependencyResolutionTask(
    val module: AmperModule,
) : ArtifactTaskBase<EmptyTaskResult>() {
    override val taskName: Name = Name(module)

    override val executionPool: ExecutionPool
        get() = ExecutionPool.IoIntensive

    val swiftPMDependenciesArtifact by swiftPMDependenciesArtifact(module)

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): EmptyTaskResult {
        Path(System.getenv("SWIFTPM_RESOLUTION_DUMP_PATH")).outputStream().use {
            @OptIn(ExperimentalSerializationApi::class)
            json.encodeToStream(swiftPMDependenciesArtifact.swiftPMDependencies, it)
        }
        return EmptyTaskResult
    }

    companion object {
        private val json = Json {
            prettyPrint = true
            encodeDefaults = true
            explicitNulls = true
            allowStructuredMapKeys = true
        }
    }

    class Name(module: AmperModule) : ModuleTaskName<EmptyTaskResult>(
        module = module,
        internalName = "dumpSwiftPMDependencyResolution",
        operationMoniker = "dumping SwiftPM dependency resolution",
    )
}