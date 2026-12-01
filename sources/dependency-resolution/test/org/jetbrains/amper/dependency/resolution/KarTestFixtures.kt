/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.dependency.resolution

import org.jetbrains.amper.kotlin.archive.fixtures.KotlinArchiveFixture
import java.nio.file.Path
import kotlin.io.path.Path

/**
 * The repository of the KAR test fixtures: the publications of the fixture Gradle projects in
 * `testData/kar`, generated before the tests run.
 *
 * Every test resolves against its own copy of the generated repository: the download stage of a
 * Kotlin Archive writes its decompression cache next to the archive.
 */
internal object KarTestFixtures {

    suspend fun getRepository(): Path =
        KotlinArchiveFixture(gradleVersion = GRADLE_VERSION).ensureRepository(
            projects = [
                Path("testData/kar/kar-sample-2.0/gradle-project"),
                Path("testData/kar/kar-sample-1.0/gradle-project"),
                Path("testData/kar/kar-sample-3.0/gradle-project"),
                Path("testData/kar/kar-incomplete-sample/gradle-project"),
            ],
            archivesMissingPlatforms = ["org/jetbrains/amper/test/kar-incomplete-sample/1.0" to "iosArm64"].toMap(),
        )

    /**
     * The version of Gradle the fixture is generated with. The cache tracks it as an input,
     * so a new version regenerates the fixture.
     */
    private const val GRADLE_VERSION = "9.8.1"
}
