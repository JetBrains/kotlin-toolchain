/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.compose.resources

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

internal class ResourceAccessorsGenerationTest : ResourcesGenerationTestBase() {

    @Test
    fun `generates accessors for value resources`() {
        stringsFile("values", "app_name" to "My app", "hello" to "Hello")
        stringsFile("values-fr", "hello" to "Bonjour")

        val accessors = generateAccessors()

        assertEquals(setOf("String0.commonMain.kt"), accessors.keys)
        assertGeneratedCodeEquals(
            expected = $$"""
                @file:OptIn(InternalResourceApi::class)

                package com.example.gen

                import kotlin.OptIn
                import kotlin.String
                import kotlin.collections.MutableMap
                import org.jetbrains.compose.resources.InternalResourceApi
                import org.jetbrains.compose.resources.LanguageQualifier
                import org.jetbrains.compose.resources.ResourceItem
                import org.jetbrains.compose.resources.StringResource

                private const val MD: String = "composeResources/com.example.gen/"

                internal val Res.string.app_name: StringResource by lazy {
                      StringResource("string:app_name", "app_name", setOf(
                        ResourceItem(setOf(), "${MD}values/strings.commonMain.cvr", 10, 24),
                      ))
                    }

                internal val Res.string.hello: StringResource by lazy {
                      StringResource("string:hello", "hello", setOf(
                        ResourceItem(setOf(LanguageQualifier("fr"), ), "${MD}values-fr/strings.commonMain.cvr", 10, 25),
                        ResourceItem(setOf(), "${MD}values/strings.commonMain.cvr", 35, 21),
                      ))
                    }

                @InternalResourceApi
                internal fun _collectCommonMainString0Resources(map: MutableMap<String, StringResource>) {
                  map.put("app_name", Res.string.app_name)
                  map.put("hello", Res.string.hello)
                }
            """.trimIndent(),
            actual = accessors.getValue("String0.commonMain.kt"),
        )
    }

    @Test
    fun `generates accessors for file resources`() {
        resourceFile("drawable/icon.png")
        resourceFile("drawable-dark-xhdpi/icon.png")
        resourceFile("drawable-en-rUS-mdpi/icon.png")
        resourceFile("font/my-font.ttf")
        // raw files have no accessors
        resourceFile("files/raw.txt")

        val accessors = generateAccessors()

        assertEquals(setOf("Drawable0.commonMain.kt", "Font0.commonMain.kt"), accessors.keys)
        assertGeneratedCodeEquals(
            expected = $$"""
                @file:OptIn(InternalResourceApi::class)

                package com.example.gen

                import kotlin.OptIn
                import kotlin.String
                import kotlin.collections.MutableMap
                import org.jetbrains.compose.resources.DensityQualifier
                import org.jetbrains.compose.resources.DrawableResource
                import org.jetbrains.compose.resources.InternalResourceApi
                import org.jetbrains.compose.resources.LanguageQualifier
                import org.jetbrains.compose.resources.RegionQualifier
                import org.jetbrains.compose.resources.ResourceItem
                import org.jetbrains.compose.resources.ThemeQualifier

                private const val MD: String = "composeResources/com.example.gen/"

                internal val Res.drawable.icon: DrawableResource by lazy {
                      DrawableResource("drawable:icon", setOf(
                        ResourceItem(setOf(ThemeQualifier.DARK, DensityQualifier.XHDPI, ), "${MD}drawable-dark-xhdpi/icon.png", -1, -1),
                        ResourceItem(setOf(DensityQualifier.MDPI, LanguageQualifier("en"), RegionQualifier("US"), ), "${MD}drawable-en-rUS-mdpi/icon.png", -1, -1),
                        ResourceItem(setOf(), "${MD}drawable/icon.png", -1, -1),
                      ))
                    }

                @InternalResourceApi
                internal fun _collectCommonMainDrawable0Resources(map: MutableMap<String, DrawableResource>) {
                  map.put("icon", Res.drawable.icon)
                }
            """.trimIndent(),
            actual = accessors.getValue("Drawable0.commonMain.kt"),
        )
        // the names of the files are turned into valid identifiers
        assertContains(accessors.getValue("Font0.commonMain.kt"), "internal val Res.font.my_font: FontResource")
    }

    @Test
    fun `generates accessors for a custom Res class name`() {
        stringsFile("values", "hello" to "Hello")

        val accessors = generateAccessors(resClassName = "MyRes").getValue("String0.commonMain.kt")

        assertContains(accessors, "internal val MyRes.string.hello: StringResource")
        assertContains(accessors, """map.put("hello", MyRes.string.hello)""")
    }

    @Test
    fun `splits accessors into small files`() {
        // big generated files break the code insight in the IDE
        val strings = (1..101).map { "string_%03d".format(it) to "value" }
        stringsFile("values", *strings.toTypedArray())

        val accessors = generateAccessors()

        assertEquals(setOf("String0.commonMain.kt", "String1.commonMain.kt"), accessors.keys)
        assertContains(accessors.getValue("String0.commonMain.kt"), "Res.string.string_100: StringResource")
        assertContains(accessors.getValue("String1.commonMain.kt"), "Res.string.string_101: StringResource")
    }

    @Test
    fun `fails on unknown qualifier`() {
        resourceFile("drawable-rent/icon.png")

        val error = assertFailsWith<IllegalStateException> { generateAccessors() }
        assertContains(error.message!!, "contains unknown qualifier: 'rent'.")
    }

    @Test
    fun `fails on region qualifier declared before language`() {
        resourceFile("drawable-rUS-en/icon.png")

        val error = assertFailsWith<IllegalStateException> { generateAccessors() }
        assertContains(error.message!!, "Region qualifier must be declared after language: 'en-rUS'.")
    }

    @Test
    fun `fails on region qualifier without language`() {
        resourceFile("drawable-rUS/icon.png")

        val error = assertFailsWith<IllegalStateException> { generateAccessors() }
        assertContains(error.message!!, "Region qualifier must be used only with language.")
    }

    @Test
    fun `fails on repetitive qualifiers`() {
        resourceFile("drawable-en-fr/icon.png")

        val error = assertFailsWith<IllegalStateException> { generateAccessors() }
        assertContains(error.message!!, "contains repetitive qualifiers: 'en' and 'fr'.")
    }
}
