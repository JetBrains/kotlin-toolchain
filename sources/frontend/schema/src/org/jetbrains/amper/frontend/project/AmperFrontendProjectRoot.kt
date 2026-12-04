/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.project

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import org.jetbrains.amper.core.UsedInIdePlugin
import java.nio.file.Path

/**
 * A holder-class for the project root path in the frontend.
 */
@UsedInIdePlugin
class AmperFrontendProjectRoot(
    val path: Path,
) {
    /**
     * The virtual file for the project root directory, resolved through the IntelliJ virtual file system.
     */
    @Deprecated(
        "The frontend internals are being migrated off the IntelliJ virtual file system, see KTC-6106. " +
                "Use `path` instead, or resolve the virtual file on the IntelliJ side when it is really needed.",
        ReplaceWith(
            $$"VirtualFileManager.getInstance().findFileByNioPath(path) ?: error(\"Virtual file by path $path doesn't exist\")",
            "com.intellij.openapi.vfs.VirtualFileManager"
        ),
    )
    @UsedInIdePlugin
    val virtualFile: VirtualFile
        get() = VirtualFileManager.getInstance().findFileByNioPath(path)
            ?: error("Virtual file by path $path doesn't exist")
}
