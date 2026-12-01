/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

plugins {
    kotlin("multiplatform") version "2.5.0-RC"
    `maven-publish`
}

group = "org.jetbrains.amper.test"
version = "1.0"

kotlin {
    jvm()
    js { nodejs() }
    // iosArm64 can't be built on a non-Apple host because of its cinterop,
    // so it's left out of the archive published from such a host
    listOf(linuxX64(), iosArm64()).forEach { target ->
        target.compilations.getByName("main").cinterops.create("answer") {
            definitionFile.set(project.file("src/nativeInterop/cinterop/answer.def"))
        }
    }
}

// The tests publish this project into the repository they generate their fixture in, given with the
// `fixtureRepositoryUrl` property. A run without the property publishes into build/repo for a look.
// The test that generates the fixture also removes the `iosArm64` klibs from the published archive
// afterwards, so the incomplete fixture is the same on every host.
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
