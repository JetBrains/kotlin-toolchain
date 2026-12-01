/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.kotlin.archive.fixtures

import java.nio.file.Path
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.Properties
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.inputStream
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * The directories the generated fixtures live in.
 *
 * On a developer machine, both are in the shared test caches of the checkout, so every test run reuses them.
 * On a TeamCity agent, the fixtures live in the weekly directory of the agent's persistent cache, reused
 * between builds; the directories of the other weeks are deleted, since the agent reclaims space only by
 * deleting whole top-level directories of the persistent cache.
 */
object KotlinArchiveFixtureCaches {

    val fixturesRoot: Path by lazy {
        if (isUnderTeamCity) weeklyCacheDir()
        else checkoutRoot / "build" / "shared test caches" / "kotlin archive test fixtures"
    }

    /**
     * The Gradle user home of the fixture builds. On a developer machine, it is the shared Gradle home of
     * the other tests of the checkout, so the fixture builds share their dependencies with them.
     */
    val gradleUserHome: Path by lazy {
        if (isUnderTeamCity) fixturesRoot / "gradle-home"
        else checkoutRoot / "build" / "shared test caches" / "gradle-home"
    }
}

private val isUnderTeamCity = System.getenv("TEAMCITY_VERSION") != null

private val checkoutRoot: Path by lazy {
    val start = Path(System.getProperty("user.dir"))
    generateSequence(start) { it.parent }
        .find { (it / ".github").exists() && (it / "CONTRIBUTING.md").exists() }
        ?: error("Unable to find the checkout root upwards from '$start'")
}

private const val WEEKLY_CACHE_DIR_PREFIX = "kotlin archive test fixtures "

private fun weeklyCacheDir(): Path {
    val persistentCacheDirectory = persistentCacheDirectoryOfTeamCity()
    val weeklyDirName = "$WEEKLY_CACHE_DIR_PREFIX${dateOfLastTuesday()}"
    for (directory in persistentCacheDirectory.listDirectoryEntries("$WEEKLY_CACHE_DIR_PREFIX*")) {
        if (directory.name != weeklyDirName && directory.isDirectory()) {
            directory.deleteRecursively()
        }
    }
    return (persistentCacheDirectory / weeklyDirName).createDirectories()
}

/**
 * The date of the last Tuesday, or of today if it is a Tuesday: the week marker of the cache directory.
 */
private fun dateOfLastTuesday(): String {
    val today = LocalDate.now()
    val daysSinceLastTuesday = (today.dayOfWeek.ordinal - DayOfWeek.TUESDAY.ordinal + 7) % 7
    return today.minusDays(daysSinceLastTuesday.toLong()).toString()
}

private fun persistentCacheDirectoryOfTeamCity(): Path {
    val propertiesFileName = System.getenv("TEAMCITY_BUILD_PROPERTIES_FILE")
        ?: error("The 'TEAMCITY_BUILD_PROPERTIES_FILE' environment variable is not set under TeamCity")
    val propertiesFile = Path(propertiesFileName)
    if (!propertiesFile.exists()) {
        error("The TeamCity build properties file is not found: $propertiesFile")
    }
    val properties = Properties().apply { propertiesFile.inputStream().use { load(it) } }
    val persistentCache = properties.getProperty("agent.persistent.cache")
        ?: error("The 'agent.persistent.cache' property is not set under TeamCity")
    return Path(persistentCache).createDirectories()
}
