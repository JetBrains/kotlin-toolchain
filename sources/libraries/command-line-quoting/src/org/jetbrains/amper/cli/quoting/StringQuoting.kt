/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 *
 * Ported from the IntelliJ platform (com.intellij.openapi.util.text.StringUtilRt, util-rt-261.26222.65).
 */

package org.jetbrains.amper.cli.quoting

/**
 * Whether the string starts and ends with a quote (`"`) or an apostrophe (`'`).
 */
fun String.isQuotedString(): Boolean {
    if (length <= 1) return false
    val firstChar = this[0]
    if (firstChar != '\'' && firstChar != '"') return false
    return firstChar == this[length - 1]
}

/**
 * The string with the paired quotation marks (a quote (`"`) or an apostrophe (`'`)) removed.
 */
fun String.unquoteString(): String =
    if (isQuotedString()) substring(1, length - 1) else this

/**
 * The string with the paired [quotationChar] removed.
 */
fun String.unquoteString(quotationChar: Char): String {
    val quoted = length > 1 && this[0] == quotationChar && this[length - 1] == quotationChar
    return if (quoted) substring(1, length - 1) else this
}
