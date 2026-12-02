/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

@file:OptIn(org.jetbrains.kotlin.gradle.ComposeKotlinGradlePluginApi::class)

import org.jetbrains.kotlin.gradle.plugin.mpp.resources.KotlinTargetResourcesPublication

plugins {
    kotlin("multiplatform")
    `maven-publish`
}

// The published version is the major version shared by every publication of this build, see the
// root `gradle.properties`, followed by the version this project is named after: `1.2.0`.
version = "${property("majorVersion")}.2.0"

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
