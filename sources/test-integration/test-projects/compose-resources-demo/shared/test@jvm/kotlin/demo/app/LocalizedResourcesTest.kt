/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package demo.app

import com.example.gen.Res
import com.example.gen.hello
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The qualifiers of the resource directories decide which resource is used for the locale of the user. A script can
 * only be declared with a BCP 47 qualifier (`values-b+sr+Latn`).
 */
class LocalizedResourcesTest {
    private val initialLocale = Locale.getDefault()

    @AfterTest
    fun restoreLocale() {
        Locale.setDefault(initialLocale)
    }

    @Test
    fun `strings are localized by language and script`() {
        assertEquals("Zdravo svete!", helloIn("sr-Latn-RS"))
        assertEquals("Здраво свете!", helloIn("sr-RS"))
        assertEquals("😊 Hello world!", helloIn("en-US"))
    }

    private fun helloIn(languageTag: String): String {
        Locale.setDefault(Locale.forLanguageTag(languageTag))
        return runBlocking { getString(Res.string.hello) }
    }
}
