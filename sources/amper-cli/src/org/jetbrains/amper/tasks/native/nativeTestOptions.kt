/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.native

import org.jetbrains.amper.tasks.AllRunSettings
import org.jetbrains.amper.tasks.NativeTestRunSettings
import org.jetbrains.amper.test.FilterMode
import org.jetbrains.amper.test.TestFilter

/**
 * Converts these [AllRunSettings] to a list of arguments that will be passed to the Kotlin Native test executable.
 */
// see CLI args by running the test executable help, or check there:
// https://code.jetbrains.team/p/kt/repositories/kotlin/files/df027063420af0abd48c64ef598b1c5b0b5d7b1b/kotlin-native/runtime/src/main/kotlin/kotlin/native/internal/test/TestRunner.kt?tab=source&line=188&lines-count=34
internal fun NativeTestRunSettings.toNativeTestExecutableArgs(): List<String> = buildList {
    // The CLI translates TeamCity service messages into Amper test events, then renders those events in the requested
    // output format. Keep the runner protocol independent of the user-facing format.
    add("--ktest_logger=teamcity")

    val testFilterArg = testFilters.toTestFilterArg()
    if (testFilterArg != null) {
        add(testFilterArg)
    }
}

private fun List<TestFilter>.toTestFilterArg(): String? {
    val nativeFilters = mapNotNull { it.toKNativeTestFilter() }
    if (nativeFilters.isEmpty()) {
        return null
    }
    // An empty positive part matches nothing in the Kotlin/Native test runner, so we include everything by default
    val includeFilters = nativeFilters.filter { it.mode == FilterMode.Include }
        .joinToString(":") { it.pattern }
        .ifEmpty { "*" }
    val excludeFilters = nativeFilters.filter { it.mode == FilterMode.Exclude }.joinToString(":") { it.pattern }

    val filterArgValue = when {
        excludeFilters.isEmpty() -> includeFilters
        else -> "$includeFilters-$excludeFilters"
    }
    return "--ktest_filter=$filterArgValue"
}

private data class KNativeTestFilter(val pattern: String, val mode: FilterMode)

/**
 * Converts this [TestFilter] to a Kotlin/Native test filter, or returns null if it cannot be expressed as one.
 */
private fun TestFilter.toKNativeTestFilter(): KNativeTestFilter? = when (this) {
    is TestFilter.SpecificTestInclude -> KNativeTestFilter(
        pattern = toKotlinNativeFormat(),
        mode = FilterMode.Include,
    )
    is TestFilter.SpecificSuiteInclude -> KNativeTestFilter(
        pattern = "${fullyQualifiedName.replace('/', '.')}.*",
        mode = FilterMode.Include,
    )
    is TestFilter.SuitePattern -> KNativeTestFilter(
        pattern = "${pattern.replace('/', '.')}.*",
        mode = mode,
    )
    // Kotlin/Native tests have no notion of tags, so tag filters cannot be expressed as native test filters.
    // They are instead taken into account as a whole to decide whether to run the test executable at all,
    // see shouldRunNativeTests().
    is TestFilter.TagExpression -> null
}

private fun TestFilter.SpecificTestInclude.toKotlinNativeFormat(): String {
    val nestedClassSuffix = if (nestedClassName != null) ".$nestedClassName" else ""
    return "$suiteFqn$nestedClassSuffix.$testName"
}
