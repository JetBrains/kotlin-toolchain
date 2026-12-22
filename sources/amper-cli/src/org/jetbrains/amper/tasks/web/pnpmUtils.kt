/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.web

import java.nio.file.Path
import kotlin.io.path.div
import kotlin.io.path.writeText

internal const val PNPM_VERSION = "11.28.8"

/**
 * Makes this directory a self-contained pnpm project with the update notifier disabled.
 *
 * Without its own `pnpm-workspace.yaml`, pnpm looks for a project or a workspace in the parent directories, and might
 * install packages there instead of this directory. For the same reason the file is written directly: the
 * `pnpm config set --location=project` command is subject to this lookup too.
 */
internal fun Path.configurePnpmProject() {
    (this / "pnpm-workspace.yaml").writeText("updateNotifier: false\n")
}
