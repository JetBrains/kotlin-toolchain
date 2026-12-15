/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.tree.reading

import org.jetbrains.amper.frontend.api.Trace

/**
 * A properly sealed abstraction hierarchy around YAML nodes that abstracts the actual parsing backend
 * away. It alleviates some parser discrepancies:
 * - Correctly associates/fixes type tags with the corresponding constructs in cases that we are interested in
 * - Models [missing][Missing] values explicitly (they may contain a type tag, e.g., incomplete plugin task declaration)
 */
sealed interface YamlValue {
    /**
     * The trace of this node's origin in the source file.
     */
    val trace: Trace

    /**
     * The type tag attached to this node, if any.
     */
    val tag: YamlTag?

    /**
     * The anchor (`&name`) that this node declares, if any.
     * Anchors and aliases are not supported by the Kotlin Toolchain, so they are only reported.
     */
    val anchor: YamlAnchor?

    interface Scalar : YamlValue {
        val textValue: String
        val isLiteral: Boolean

        /**
         * A trace that pinpoints the given [range][rangeInTextValue] in terms of the [textValue] string
         * more precisely than the whole node's [trace].
         *
         * @param rangeInTextValue text offset range in the [textValue] string
         * @return the precise trace, or the whole node's [trace] if precise mapping is not possible/supported.
         */
        fun asPreciseTrace(rangeInTextValue: IntRange): Trace
    }

    interface Sequence : YamlValue {
        val items: List<YamlValue>
    }

    interface Mapping : YamlValue {
        val keyValues: List<YamlKeyValue>
    }

    interface Alias : YamlValue

    interface Missing : YamlValue
}

/**
 * An abstraction around a YAML mapping entry: a key and a value.
 */
interface YamlKeyValue {
    val trace: Trace
    val key: YamlValue
    val value: YamlValue
}

/**
 * A YAML type tag (e.g. `!com.example.myTaskType` or `!!str`) attached to a node.
 */
interface YamlTag {
    /**
     * The tag text as written in the file, including the leading `!`.
     */
    val text: String

    /**
     * The trace of the tag itself, used to report problems at its location.
     */
    val trace: Trace
}

/**
 * A YAML anchor (`&name`) attached to a node.
 * Anchors and aliases are not supported by the Kotlin Toolchain, so they are only reported.
 */
interface YamlAnchor {
    /**
     * The trace of the anchor itself, used to report problems at its location.
     */
    val trace: Trace
}
