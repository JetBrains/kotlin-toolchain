/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

plugins {
    kotlin("multiplatform") version "2.5.0-RC"
    `maven-publish`
}

// An old version of the library the `kar-sample-2.0` project publishes, in the publication format
// of the time before the Kotlin Archive: without the `kotlin.publicationFormat` property the Kotlin
// Gradle plugin publishes every platform as its own module, so this project publishes the JS module
// `kar-sample-js:3.0` next to the root.
group = "org.jetbrains.amper.test"
version = "3.0"

kotlin {
    js { nodejs() }
}

// The project publishes into its own build/repo, and the test that generates the fixture copies the
// publications into the repository it generates.
publishing {
    repositories {
        maven {
            name = "fixture"
            url = layout.buildDirectory.dir("repo").get().asFile.toURI()
        }
    }
}
