/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.kotlin.archive

import org.jetbrains.amper.kotlin.archive.fixtures.KotlinArchiveFixture
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.div

/**
 * The Maven repository with the test fixtures of this library, generated before the tests run.
 * It holds the Kotlin Archive of `kar-sample-2.0` and the incomplete archive of `kar-incomplete-sample-1.0`
 * with its module metadata.
 */
internal object KarSampleFixture {

    /**
     * The group of the fixture publications converted to a path inside the generated repository.
     */
    private val groupDirectory = "org.jetbrains.amper.test".replace(".", "/")

    suspend fun getRepository(): Path =
        KotlinArchiveFixture(gradleVersion = GRADLE_VERSION).ensureRepository(
            projects = [
                Path("testData/kar-sample-2.0/gradle-project"),
                Path("testData/kar-incomplete-sample/gradle-project"),
            ],
            archivesMissingPlatforms = ["$groupDirectory/kar-incomplete-sample/1.0" to "iosArm64"].toMap(),
        )

    /**
     * The [relativePath] of the publications in [repository], e.g. `kar-sample/2.0/kar-sample-2.0.kar.xz`.
     */
    fun file(repository: Path, relativePath: String): Path = repository / groupDirectory / relativePath

    /**
     * The version of Gradle the fixture is generated with. The cache tracks it as an input,
     * so a new version regenerates the fixture.
     */
    private const val GRADLE_VERSION = "9.8.1"
}
