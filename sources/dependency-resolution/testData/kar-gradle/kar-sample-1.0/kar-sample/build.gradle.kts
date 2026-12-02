/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

plugins {
    kotlin("multiplatform")
    `maven-publish`
}

// An old version of the library the `kar-sample-2.0` project publishes, in the publication format
// of the time before the Kotlin Archive: without the `kotlin.publicationFormat` property the Kotlin
// Gradle plugin publishes every platform as its own module, so this project publishes the JS module
// `kar-sample-js` next to the root.
//
// The published version is the major version shared by every publication of this build, see the
// root `gradle.properties`, followed by the version this project is named after: `1.1.0`.
version = "${property("majorVersion")}.1.0"

kotlin {
    js { nodejs() }
}
