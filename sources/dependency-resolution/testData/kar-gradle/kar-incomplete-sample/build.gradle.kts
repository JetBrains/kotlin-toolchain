/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

plugins {
    kotlin("multiplatform")
    `maven-publish`
}

// Publishes an incomplete Kotlin Archive: the `iosArm64` target can't be built on a non-Apple host
// because of its cinterop, so an archive published from such a host has no klibs of `iosArm64`,
// while the root module still declares its variants. Publishing must run on a non-Apple host.
//
// The published version is the major version shared by every publication of this build, see the
// root `gradle.properties`, followed by the identity of this project: `1.1.0`.
version = "${property("majorVersion")}.1.0"

kotlin {
    listOf(linuxX64(), iosArm64()).forEach { target ->
        target.compilations.getByName("main").cinterops.create("answer") {
            definitionFile.set(project.file("src/nativeInterop/cinterop/answer.def"))
        }
    }
}
