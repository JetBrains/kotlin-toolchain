/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.compose

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ResourceContentHashSupportTest {

    @ParameterizedTest
    @ValueSource(strings = ["1.10.0-alpha01", "1.10.0-beta01", "1.10.0-rc01", "1.10.0", "1.10.1", "1.13.0", "2.0.0"])
    fun `versions of Compose that have the ResourceContentHash annotation support it`(composeVersion: String) {
        assertTrue(isResourceContentHashSupported(composeVersion))
    }

    @ParameterizedTest
    @ValueSource(strings = ["1.6.10", "1.8.2", "1.9.0", "1.9.3"])
    fun `versions of Compose that don't have the ResourceContentHash annotation don't support it`(composeVersion: String) {
        assertFalse(isResourceContentHashSupported(composeVersion))
    }
}
