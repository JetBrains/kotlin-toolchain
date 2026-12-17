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
            expected = """
                @file:OptIn(org.jetbrains.compose.resources.InternalResourceApi::class)

                package com.example.gen

                import kotlin.OptIn
                import kotlin.String
                import kotlin.collections.MutableMap
                import org.jetbrains.compose.resources.InternalResourceApi
                import org.jetbrains.compose.resources.StringResource

                private object CommonMainString0 {
                  public val app_name: StringResource by
                      lazy { init_app_name() }

                  public val hello: StringResource by
                      lazy { init_hello() }
                }

                @InternalResourceApi
                internal fun _collectCommonMainString0Resources(map: MutableMap<String, StringResource>) {
                  map.put("app_name", CommonMainString0.app_name)
                  map.put("hello", CommonMainString0.hello)
                }

                internal val Res.string.app_name: StringResource
                  get() = CommonMainString0.app_name

                private fun init_app_name(): StringResource = org.jetbrains.compose.resources.StringResource(
                  "string:app_name", "app_name",
                    setOf(
                      org.jetbrains.compose.resources.ResourceItem(setOf(), "composeResources/com.example.gen/values/strings.commonMain.cvr", 10, 24),
                    )
                )

                internal val Res.string.hello: StringResource
                  get() = CommonMainString0.hello

                private fun init_hello(): StringResource = org.jetbrains.compose.resources.StringResource(
                  "string:hello", "hello",
                    setOf(
                      org.jetbrains.compose.resources.ResourceItem(setOf(org.jetbrains.compose.resources.LanguageQualifier("fr"), ), "composeResources/com.example.gen/values-fr/strings.commonMain.cvr", 10, 25),
                      org.jetbrains.compose.resources.ResourceItem(setOf(), "composeResources/com.example.gen/values/strings.commonMain.cvr", 35, 21),
                    )
                )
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
            expected = """
                @file:OptIn(org.jetbrains.compose.resources.InternalResourceApi::class)

                package com.example.gen

                import kotlin.OptIn
                import kotlin.String
                import kotlin.collections.MutableMap
                import org.jetbrains.compose.resources.DrawableResource
                import org.jetbrains.compose.resources.InternalResourceApi

                private object CommonMainDrawable0 {
                  public val icon: DrawableResource by
                      lazy { init_icon() }
                }

                @InternalResourceApi
                internal fun _collectCommonMainDrawable0Resources(map: MutableMap<String, DrawableResource>) {
                  map.put("icon", CommonMainDrawable0.icon)
                }

                internal val Res.drawable.icon: DrawableResource
                  get() = CommonMainDrawable0.icon

                private fun init_icon(): DrawableResource = org.jetbrains.compose.resources.DrawableResource(
                  "drawable:icon",
                    setOf(
                      org.jetbrains.compose.resources.ResourceItem(setOf(org.jetbrains.compose.resources.ThemeQualifier.DARK, org.jetbrains.compose.resources.DensityQualifier.XHDPI, ), "composeResources/com.example.gen/drawable-dark-xhdpi/icon.png", -1, -1),
                      org.jetbrains.compose.resources.ResourceItem(setOf(org.jetbrains.compose.resources.DensityQualifier.MDPI, org.jetbrains.compose.resources.LanguageQualifier("en"), org.jetbrains.compose.resources.RegionQualifier("US"), ), "composeResources/com.example.gen/drawable-en-rUS-mdpi/icon.png", -1, -1),
                      org.jetbrains.compose.resources.ResourceItem(setOf(), "composeResources/com.example.gen/drawable/icon.png", -1, -1),
                    )
                )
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
