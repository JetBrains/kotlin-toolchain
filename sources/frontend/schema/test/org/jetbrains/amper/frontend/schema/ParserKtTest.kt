/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.schema

import org.jetbrains.amper.frontend.helpers.FrontendTestCaseBase
import org.jetbrains.amper.frontend.helpers.TestSystemInfo
import org.jetbrains.amper.frontend.helpers.aomTest
import org.jetbrains.amper.system.info.Arch
import org.jetbrains.amper.system.info.OsFamily
import org.junit.jupiter.api.Tag
import kotlin.io.path.Path
import kotlin.io.path.div
import kotlin.test.Ignore
import kotlin.test.Test

@Tag("gold-file")
internal class ParserKtTest : FrontendTestCaseBase(Path("testResources") / "parser") {

    @Test
    fun `single platform`() {
        aomTest("0-single-platform")
    }

    @Test
    fun `multiplatform lib`() {
        aomTest("1-multiplatform-lib")
    }

    @Test
    fun `multiplatform native settings`() {
        aomTest("multiplatform-native-settings")
    }

    @Test
    fun `jvm run`() {
        aomTest("4-jvm-run")
    }

    // TODO Fix
    @Test
    @Ignore
    fun `common folder bug`() {
        aomTest("5-common-folder-bug")
//            {
//                directory("common") {
//                    directory("src")
//                }
//            }
    }

    // TODO Support the case.
    // TODO Add warning to report.
    @Test
    fun `empty key`() {
        aomTest(
            "6-empty-list-key",
            expectedError = "Expected a value: `sequence [Dependency] | null`"
        )
    }

    @Test
    fun `test-dependencies is the same as dependencies@test`() {
        aomTest("9-test-dependencies")
    }

    @Test
    fun `android properties should be passed in lib`() {
        aomTest("10-android-lib")
    }

    @Test
    fun `plain frontend dogfooding`() {
        aomTest(
            "11-frontend-plain",
            // TODO: Rewrite this test to properly reflect the project structure
            // FIXME: We should probably forbid referencing modules outside the project root.
            expectedError = "Cannot find module file in `//../frontend-api`"
        )
    }

    @Test
    fun `multiplatform library`() {
        aomTest("12-multiplatform-lib")
    }

    @Test
    fun `jvmTarget adds to artifacts in android and jvm platforms`() {
        aomTest("13-multiplatform-jvmrelease")
    }

    @Test
    fun `compose full form`() {
        aomTest("compose-full-form")
    }

    @Test
    fun `compose inline form`() {
        aomTest("compose-inline-form")
    }

    @Test
    fun `common library replacement`() {
        aomTest(
            "17-compose-desktop-replacement",
            TestSystemInfo(OsFamily.MacOs, Arch.X64)
        )
    }

    @Test
    fun `jvm library replacement`() {
        aomTest(
            "18-compose-desktop-jvm-replacement",
            TestSystemInfo(OsFamily.Linux, Arch.Arm64)
        )
    }

    @Test
    fun `add kotlin-test automatically`() {
        aomTest("19-compose-android-without-tests")
    }

    @Test
    fun `check kotlin serialization settings`() {
        aomTest("20-kotlin-serialization")
    }

    @Test
    fun `check kotlin serialization settings with custom version`() {
        aomTest("kotlin-serialization-custom-version")
    }

    @Test
    fun `check kotlin serialization settings with 'enabled' short form`() {
        aomTest("kotlin-serialization-enabled")
    }

    @Test
    fun `check lombok settings with default version`() {
        aomTest("lombok-default-version")
    }

    @Test
    fun `check lombok settings with custom version`() {
        aomTest("lombok-custom-version")
    }

    @Test
    fun `check ktor openApi settings`() {
        aomTest("ktor-openapi")
    }

    @Test
    fun `check ktor openApi settings with custom version`() {
        aomTest("ktor-openapi-custom-version")
    }

    @Test
    fun `check android sdk version`() {
        aomTest("21-android-sdk-version")
    }

    @Test
    fun `check android sdk version 37 is accepted`() {
        aomTest("android-sdk-37-shorthand")
    }

    @Test
    fun `minor api level is 0 when the major api level is explicitly set to the default value`() {
        aomTest("android-sdk-explicit-major-same-as-default")
    }

    @Test
    fun `minor api level is 0 when the major api level is explicitly set to a non-default value`() {
        aomTest("android-sdk-36-explicit")
    }

    @Test
    fun `android namespace set`() {
        aomTest("android-application-id-setting")
    }

    @Test
    fun `no NPE when leaf platform is accessed`() {
        aomTest(
            "24-no-npe-for-leaf-platform",
            // TODO: Rewrite this test to properly reflect the project structure
            expectedError = "Cannot find module file in `//subModule`"
        )
    }

    @Test
    fun `module task dependencies are no longer supported`() {
        aomTest("tasks", expectedError = "Unknown property `tasks`")
    }

    @Test
    fun ksp() {
        aomTest("ksp")
    }

    @Test
    fun `parcelize enabled`() {
        aomTest("parcelize-enabled")
    }

    @Test
    fun `parcelize options`() {
        aomTest("parcelize-options")
    }

    @Test
    fun `desugaring enabled`() {
        aomTest("desugaring-enabled")
    }

    @Test
    fun `desugaring options`() {
        aomTest("desugaring-options")
    }

    @Test
    fun `desugaring library without version`() {
        aomTest("desugaring-library-no-version")
    }

    @Test
    fun `desugaring in android fragment settings`() {
        aomTest("desugaring-android-fragment")
    }

    @Test
    fun `desugaring library in android fragment settings`() {
        aomTest("desugaring-fragment-library")
    }

    @Test
    fun `test with android version override`() {
        aomTest("overriding-android-sdk-compile-version", expectedError = "Version for `compileSdk` (27) should be at least `minSdk` version (30)")
    }

    @Test
    fun `null overrides`() {
        aomTest("override-value-with-null")
    }
}
