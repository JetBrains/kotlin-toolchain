/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.cli.context

import io.opentelemetry.api.GlobalOpenTelemetry
import io.opentelemetry.api.OpenTelemetry
import org.jetbrains.amper.android.AndroidTerminalLicenseHandler
import org.jetbrains.amper.android.sdk.provisioning.AndroidSdkDetector
import org.jetbrains.amper.android.sdk.provisioning.AndroidSdkProvider
import org.jetbrains.amper.cli.userReadableError
import org.jetbrains.amper.jdk.provisioning.JdkProvider
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.createDirectories

sealed class CliContextBase : CliContext {
    override val openTelemetry: OpenTelemetry by lazy {
        // by the time we get here, GlobalOpenTelemetry should be set
        GlobalOpenTelemetry.get()
    }

    override val androidHomeRoot: AndroidHomeRoot by lazy {
        AndroidHomeRoot(createAndroidSdkDir(AndroidSdkDetector.detectSdkPath()))
    }

    override val androidSdkProvider: AndroidSdkProvider by lazy {
        AndroidSdkProvider(
            userCacheRoot = userCacheRoot,
            incrementalCache = incrementalCache,
            openTelemetry = openTelemetry,
            sdkRoot = androidHomeRoot.path,
            unacceptedLicenseHandler = AndroidTerminalLicenseHandler(terminal),
        )
    }

    override val jdkProvider: JdkProvider by lazy {
        JdkProvider(
            userCacheRoot = userCacheRoot,
            openTelemetry = openTelemetry,
            incrementalCache = incrementalCache,
        )
    }
}

private fun createAndroidSdkDir(sdkPath: Path): Path = try {
    // Might fail with a weird error if a prefix of the path points to a file (KTC-4732)
    sdkPath.createDirectories()
} catch (e: IOException) {
    userReadableError(
        "Could not create the Android SDK directory at '$sdkPath' (${e.message}). " +
            "Make sure the ANDROID_HOME (or ANDROID_SDK_ROOT) environment variable points to a valid, writable " +
            "location, or unset it to use the default location."
    )
}
