/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.kotlin.archive.fixtures

import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.div

/**
 * The directories the generated fixtures live in, in the system temp directory. Test runs reuse them
 * for as long as the system keeps them; nothing relies on them surviving a test run. Deleting the
 * directory forces a regeneration.
 */
object KotlinArchiveFixtureCaches {

    private val cachesRoot = Path(System.getProperty("java.io.tmpdir")) / "kotlin archive test fixtures"

    val fixturesRoot: Path = cachesRoot / "repositories"

    /**
     * The Gradle user home of the fixture builds, shared by all of them, so the Gradle distribution and
     * the dependencies are downloaded once per machine.
     */
    val gradleUserHome: Path = cachesRoot / "gradle-home"
}
