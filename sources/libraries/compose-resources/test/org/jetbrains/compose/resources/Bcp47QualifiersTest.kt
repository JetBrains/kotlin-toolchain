/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.compose.resources

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.fail

/**
 * Tests the support for the BCP 47 qualifiers in the names of the resource directories (`values-b+sr+Latn`), which
 * are the only way to qualify resources with a script or with a numeric region.
 */
internal class Bcp47QualifiersTest : ResourcesGenerationTestBase() {

    @ParameterizedTest
    @MethodSource("validDirectories")
    fun `generates the qualifiers of BCP 47 directories`(directoryName: String, expectedQualifiers: List<String>) {
        stringsFile(directoryName, "bcp_test" to "test")

        val accessors = generateAccessors().getValue("String0.commonMain.kt")

        assertEquals(expectedQualifiers, accessors.qualifiersOfItemIn(directoryName))
    }

    @ParameterizedTest
    @MethodSource("invalidDirectories")
    fun `fails on invalid BCP 47 directories`(directoryName: String, expectedError: String) {
        stringsFile(directoryName, "bad" to "test")

        val error = assertFailsWith<IllegalStateException> { generateAccessors() }
        assertContains(error.message!!, expectedError)
    }

    @Test
    fun `generates accessors for resources localized with a script`() {
        stringsFile("values", "hello" to "Hello")
        stringsFile("values-sr", "hello" to "Здраво")
        stringsFile("values-b+sr+Latn", "hello" to "Zdravo")

        val accessors = generateAccessors().getValue("String0.commonMain.kt")

        assertContains(accessors, "import org.jetbrains.compose.resources.ScriptQualifier")
        assertContains(
            accessors,
            $$"""
            internal val Res.string.hello: StringResource by lazy {
                  StringResource("string:hello", "hello", setOf(
                    ResourceItem(setOf(LanguageQualifier("sr"), ScriptQualifier("Latn"), ), "${MD}values-b+sr+Latn/strings.commonMain.cvr", 10, 21),
                    ResourceItem(setOf(LanguageQualifier("sr"), ), "${MD}values-sr/strings.commonMain.cvr", 10, 29),
                    ResourceItem(setOf(), "${MD}values/strings.commonMain.cvr", 10, 21),
                  ))
                }
            """.trimIndent(),
        )
    }

    /**
     * Returns the qualifiers that this accessors code declares for the resource item of the given [directoryName].
     */
    private fun String.qualifiersOfItemIn(directoryName: String): List<String> {
        val item = Regex("""ResourceItem\(setOf\((.*?)\), "\$\{MD}${Regex.escape(directoryName)}/""")
        val match = item.find(this) ?: fail("No resource item for the '$directoryName' directory in:\n$this")
        return match.groupValues[1].split(", ").filter { it.isNotEmpty() }
    }

    companion object {
        @JvmStatic
        fun validDirectories(): List<Arguments> = listOf(
            // language only
            arguments("values-b+zh", listOf("""LanguageQualifier("zh")""")),
            arguments("values-b+sr", listOf("""LanguageQualifier("sr")""")),
            // language + script
            arguments("values-b+sr+Latn", listOf("""LanguageQualifier("sr")""", """ScriptQualifier("Latn")""")),
            arguments("values-b+zh+Hans", listOf("""LanguageQualifier("zh")""", """ScriptQualifier("Hans")""")),
            // language + letter region (no script)
            arguments("values-b+en+US", listOf("""LanguageQualifier("en")""", """RegionQualifier("US")""")),
            // language + numeric (UN M.49) region
            arguments("values-b+es+419", listOf("""LanguageQualifier("es")""", """RegionQualifier("419")""")),
            // language + script + region
            arguments(
                "values-b+zh+Hans+CN",
                listOf("""LanguageQualifier("zh")""", """ScriptQualifier("Hans")""", """RegionQualifier("CN")"""),
            ),
            arguments(
                "values-b+sr+Latn+RS",
                listOf("""LanguageQualifier("sr")""", """ScriptQualifier("Latn")""", """RegionQualifier("RS")"""),
            ),
            // BCP 47 locale combined with trailing theme / density qualifiers
            arguments(
                "values-b+zh+Hant-dark",
                listOf("ThemeQualifier.DARK", """LanguageQualifier("zh")""", """ScriptQualifier("Hant")"""),
            ),
            arguments(
                "values-b+zh+Hant-mdpi",
                listOf("DensityQualifier.MDPI", """LanguageQualifier("zh")""", """ScriptQualifier("Hant")"""),
            ),
            arguments(
                "values-b+zh+Hant-mdpi-dark",
                listOf(
                    "ThemeQualifier.DARK",
                    "DensityQualifier.MDPI",
                    """LanguageQualifier("zh")""",
                    """ScriptQualifier("Hant")""",
                ),
            ),
            // the regions of the usual language and region qualifiers (without b+) may be letters or numeric too
            arguments("values-en-rUS", listOf("""LanguageQualifier("en")""", """RegionQualifier("US")""")),
            arguments("values-es-r419", listOf("""LanguageQualifier("es")""", """RegionQualifier("419")""")),
        )

        @JvmStatic
        fun invalidDirectories(): List<Arguments> = listOf(
            // malformed BCP 47 subtag (numeric where letters expected)
            arguments("values-b+sr+1234", "Malformed BCP 47 subtag '1234'"),
            // junk subtag (not a lang / script / region pattern)
            arguments("values-b+sr+ABCD", "Malformed BCP 47 subtag 'ABCD'"),
            // empty subtags inside a BCP 47 segment
            arguments("values-b+", "Malformed BCP 47 subtag ''"),
            arguments("values-b++Latn", "Malformed BCP 47 subtag ''"),
            arguments("values-b+sr+Latn+", "Malformed BCP 47 subtag ''"),
            arguments("values-b+sr++", "Malformed BCP 47 subtag ''"),
            arguments("values-b+sr++RS", "Malformed BCP 47 subtag ''"),
            arguments("values-b+sr+RS+", "Malformed BCP 47 subtag ''"),
            // BCP 47 segment must start with a language subtag
            arguments("values-b+EN", "BCP 47 segment must start with a language subtag"),
            arguments("values-b+Latn", "BCP 47 segment must start with a language subtag"),
            // BCP 47 segment must be locale-first; theme/density before it is rejected
            arguments("values-dark-b+zh+Hant", "BCP 47 'b+' segment must be the first qualifier"),
            arguments("values-mdpi-b+zh", "BCP 47 'b+' segment must be the first qualifier"),
            // repetitive qualifiers (duplication of same subtag kind or same tag)
            arguments("values-b+sr+US+RS", "BCP 47 subtags must follow language -> script -> region order"),
            arguments("values-b+sr+Latn+RS+US", "BCP 47 subtags must follow language -> script -> region order"),
            arguments("values-b+sr+sr+RS", "BCP 47 subtags must follow language -> script -> region order"),
            arguments("values-b+sr+Latn+Latn", "BCP 47 subtags must follow language -> script -> region order"),
            // BCP 47 segment cannot be combined with trailing locale-shaped qualifiers
            arguments("values-b+sr+Latn-rRS", "Locale qualifier 'rRS' cannot follow a BCP 47"),
            arguments("values-b+sr-rRS", "Locale qualifier 'rRS' cannot follow a BCP 47"),
            arguments("values-b+sr+RS-sr-rRS", "Locale qualifier 'sr' cannot follow a BCP 47"),
            arguments("values-sr-rRS-b+sr+RS", "BCP 47 'b+' segment must be the first qualifier"),
            // BCP 47 subtags must follow language -> script -> region order
            arguments("values-b+sr+RS+Latn", "BCP 47 subtags must follow language -> script -> region order"),
            // Standalone script qualifiers (without b+) are not supported
            arguments("values-sr-Latn", "Script qualifier 'Latn' must be inside a BCP 47"),
            arguments("values-sr-rRS-Latn", "Script qualifier 'Latn' must be inside a BCP 47"),
        )
    }
}
