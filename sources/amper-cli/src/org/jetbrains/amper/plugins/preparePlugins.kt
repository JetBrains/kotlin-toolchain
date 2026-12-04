/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.plugins

import com.android.utils.associateNotNull
import org.jetbrains.amper.cli.context.ProjectCliContext
import org.jetbrains.amper.frontend.plugins.parsePluginManifestFromModuleFile
import org.jetbrains.amper.plugins.schema.model.PluginData
import org.jetbrains.amper.telemetry.spanBuilder
import org.jetbrains.amper.telemetry.use

/**
 * Silently prepares plugins on the best effort basis.
 * All the validation must be done separately.
 */
suspend fun preparePlugins(
    context: ProjectCliContext,
): List<PluginData> {
    return spanBuilder("Prepare plugins").use {
        val projectContext = context.projectContext
        val seenPluginIds = hashSetOf<String>()
        val pluginInfos = projectContext.enabledLocalAmperPluginModuleFiles.associateNotNull { pluginModuleFile ->
            val pluginManifest = spanBuilder("Read plugin manifest").use {
                context(projectContext.contentProvider, projectContext.projectRoot) {
                    parsePluginManifestFromModuleFile(
                        moduleFile = pluginModuleFile,
                    )
                }
            } ?: return@associateNotNull null
            if (!seenPluginIds.add(pluginManifest.id.value)) {
                // Skip the plugin with a duplicate id
                return@associateNotNull null
            }

            pluginModuleFile.parent to pluginManifest
        }

        if (pluginInfos.isEmpty()) {
            return@use emptyList() // Nothing to prepare after validation
        }

        // Note: plugin may have duplicate ids at this point.
        //  We process everything on the best-effort basis to report as much as possible.
        spanBuilder("Generate local plugins schema")
            .use {
                doPreparePlugins(
                    terminal = context.terminal,
                    projectRoot = context.projectRoot,
                    incrementalCache = context.incrementalCache,
                    plugins = pluginInfos,
                    processRunner = context.processRunner,
                    problemReporter = context.problemReporter,
                )
            }
    }
}
