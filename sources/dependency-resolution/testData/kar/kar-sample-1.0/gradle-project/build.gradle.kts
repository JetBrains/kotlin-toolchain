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
// `kar-sample-js:1.0` next to the root.
group = "org.jetbrains.amper.test"
version = "1.0"

kotlin {
    js()
}

// The tests publish this project into the repository they generate their fixture in, given with the
// `fixtureRepositoryUrl` property. A run without the property publishes into build/repo for a look.
val fixtureRepositoryUrl = providers.gradleProperty("fixtureRepositoryUrl")
    .orElse(layout.buildDirectory.dir("repo").map { it.asFile.toURI().toString() })
    .get()

publishing {
    repositories {
        maven {
            name = "fixture"
            url = uri(fixtureRepositoryUrl)
        }
    }
}
