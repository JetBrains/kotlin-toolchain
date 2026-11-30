/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

@file:OptIn(org.jetbrains.kotlin.gradle.ComposeKotlinGradlePluginApi::class)

import org.jetbrains.kotlin.gradle.plugin.mpp.resources.KotlinTargetResourcesPublication

plugins {
    kotlin("multiplatform") version "2.5.0-RC"
    `maven-publish`
}

group = "org.jetbrains.amper.test"
version = "2.0"

kotlin {
    jvm()
    js { nodejs() }
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs { nodejs() }
    // Has no cinterop, so its klib is cross-compiled on any host
    iosArm64()
    listOf(linuxX64(), mingwX64()).forEach { target ->
        target.compilations.getByName("main").cinterops.create("answer") {
            definitionFile.set(project.file("src/nativeInterop/cinterop/answer.def"))
        }
    }
    // The source set shared by the targets with the cinterop
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)
    applyDefaultHierarchyTemplate {
        common {
            group("native") {
                group("desktop") {
                    withLinuxX64()
                    withMingwX64()
                }
            }
        }
    }
}

// Publishes the resources of every source set from src/<sourceSet>/multiplatformResources,
// as the Compose Multiplatform plugin does for its resources
val resourcesPublication =
    extra.get(KotlinTargetResourcesPublication.EXTENSION_NAME) as KotlinTargetResourcesPublication
kotlin.targets.matching { resourcesPublication.canPublishResources(it) }.configureEach {
    resourcesPublication.publishResourcesAsKotlinComponent(
        target = this,
        resourcePathForSourceSet = { sourceSet ->
            KotlinTargetResourcesPublication.ResourceRoot(
                resourcesBaseDirectory = provider { file("src/${sourceSet.name}/multiplatformResources") },
                includes = emptyList(),
                excludes = emptyList(),
            )
        },
        relativeResourcePlacement = provider { File("embed/kar-sample") },
    )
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
        include("**/*.pom", "**/*.module", "**/*.jar", "**/*.kar.xz")
    }
    into(rootProject.file("../../repository/org/jetbrains/amper/test"))
}

val installIntoKotlinArchiveTests = tasks.register<Copy>("installIntoKotlinArchiveTests") {
    dependsOn("publishAllPublicationsToFixtureRepository")
    from(layout.buildDirectory.dir("repo/org/jetbrains/amper/test/kar-sample/2.0")) {
        include("kar-sample-2.0.kar.xz")
    }
    into(rootProject.file("../../../../../libraries/kotlin-archive/testResources/kar-sample"))
}

// Regenerates every fixture of the publication at once.
tasks.register("generateExpectedKarXzArchiveForKotlinToolchainTests") {
    dependsOn(installIntoDependencyResolutionTests, installIntoKotlinArchiveTests)
}
