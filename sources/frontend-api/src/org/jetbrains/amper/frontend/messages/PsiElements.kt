/*
 * Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.messages

import com.intellij.openapi.vfs.toNioPathOrNull
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import java.nio.file.Path

fun PsiElement.getOriginalFilePathOrNull(): Path? = when (this) {
    is PsiFile -> originalFile.virtualFile?.toNioPathOrNull()
    is PsiDirectory -> virtualFile.toNioPathOrNull()
    else -> containingFile.getOriginalFilePathOrNull()
}

fun PsiElement.getOriginalFilePath(): Path = getOriginalFilePathOrNull() ?: error(NO_VIRTUAL_FILE_ERROR)

private const val NO_VIRTUAL_FILE_ERROR = "PSI element doesn't have real backing file"
