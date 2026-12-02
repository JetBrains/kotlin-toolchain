/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

pluginManagement {
    repositories {
        maven("https://cache-redirector.jetbrains.com/repo.maven.apache.org/maven2")
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        maven("https://cache-redirector.jetbrains.com/repo.maven.apache.org/maven2")
    }
}
rootProject.name = "kar-test-projects"

// The three versions of `kar-sample` are three projects with the same project name `kar-sample`: a
// Gradle project name is the last part of its path, so all three publish the way a project named
// `kar-sample` does. The directory above each project names the version the project identifies with,
// which never changes; the first component of the published version is shared by every publication
// of this build and lives in the root `gradle.properties`.
include(":kar-sample-1.0:kar-sample")
include(":kar-sample-2.0:kar-sample")
include(":kar-sample-3.0:kar-sample")
include(":kar-incomplete-sample")
