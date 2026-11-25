/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.core.extract

import java.nio.file.FileSystemException
import java.nio.file.Path

/**
 * Reports that an outdated extraction can't be deleted: another process holds its files open,
 * or the user doesn't have the permission to delete them.
 */
class DirectoryInUseException(
    val directory: Path,
    message: String,
    cause: FileSystemException,
) : Exception(message, cause)
