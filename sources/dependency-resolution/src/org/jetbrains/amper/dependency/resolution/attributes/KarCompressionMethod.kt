/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.dependency.resolution.attributes

/**
 * The compression method of a Kotlin Archive publication.
 */
sealed class KarCompressionMethod(override val value: String) : AttributeValue {
    companion object : Attribute<KarCompressionMethod> {
        override val name: String = "org.jetbrains.kotlin.kar.compression.method"

        override fun fromString(value: String): KarCompressionMethod =
            when (value) {
                XZ.value -> XZ
                else -> Unknown(value)
            }
    }

    object XZ : KarCompressionMethod("xz")
    class Unknown(value: String) : KarCompressionMethod(value)
}
