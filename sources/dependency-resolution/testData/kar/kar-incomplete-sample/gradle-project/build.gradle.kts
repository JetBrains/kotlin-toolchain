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

// The task 'generateExpectedKarXzArchiveForKotlinToolchainTests' publishes
// the kar.xz archive and its metadata (the pom.xml and *.module files)
// to the places where the Kotlin Toolchain tests expect to find them.
// Simply run it to renew the etalon test files.
//
// Note: jvm/android module of the publication and sources are not packaged to KAR archive, they are not used in
// Kotlin Toolchain tests
val publishedFiles = layout.buildDirectory.dir("repo/org/jetbrains/amper/test")

val installIntoDependencyResolutionTests = tasks.register<Copy>("installIntoDependencyResolutionTests") {
    dependsOn("publishAllPublicationsToFixtureRepository")
    from(publishedFiles) {
        include("kar-incomplete-sample/1.0/*.pom", "kar-incomplete-sample/1.0/*.module", "kar-incomplete-sample/1.0/*.kar.xz")
    }
    into(rootProject.file("../../repository/org/jetbrains/amper/test"))
}

val installIntoKotlinArchiveTests = tasks.register<Copy>("installIntoKotlinArchiveTests") {
    dependsOn("publishAllPublicationsToFixtureRepository")
    from(layout.buildDirectory.dir("repo/org/jetbrains/amper/test/kar-incomplete-sample/1.0")) {
        include("kar-incomplete-sample-1.0.kar.xz", "kar-incomplete-sample-1.0.module")
    }
    into(rootProject.file("../../../../../libraries/kotlin-archive/testResources/kar-incomplete-sample"))
}

// Regenerates every fixture of the publication at once.
tasks.register("generateExpectedKarXzArchiveForKotlinToolchainTests") {
    dependsOn(installIntoDependencyResolutionTests, installIntoKotlinArchiveTests)
}
