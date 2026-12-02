/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

plugins {
    kotlin("multiplatform") version "2.5.0-RC" apply false
}

// The coordinates of every publication of the subprojects.
allprojects {
    group = "org.jetbrains.amper.test"
}

// The subprojects publish into the Amper Maven repository; `publishToMavenLocal` publishes into the local
// Maven repository instead and doesn't need credentials. See README.md for how the publishing works.
subprojects {
    plugins.withId("maven-publish") {
        extensions.configure<PublishingExtension> {
            repositories {
                maven("https://packages.jetbrains.team/maven/p/amper/amper") {
                    name = "space"
                    credentials {
                        username = "Alexey.Barsov"
                        password = "define-actual-token-here"
                    }
                }
            }
        }
    }
}
