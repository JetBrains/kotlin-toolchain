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

publishing {
    repositories {
        maven {
            name = "fixture"
            url = uri(layout.buildDirectory.dir("repo"))
        }
    }
}
