/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.test

import kotlinx.coroutines.runBlocking
import org.jetbrains.amper.buildinfo.AmperBuild
import org.jetbrains.amper.concurrency.FileMutexGroup
import org.jetbrains.amper.concurrency.withDoubleLock
import org.jetbrains.amper.processes.output.ProcessOutputMode
import org.jetbrains.amper.processes.runProcess
import org.jetbrains.amper.system.info.OsFamily
import org.jetbrains.amper.test.processes.checkExitCodeIsZero
import org.junit.jupiter.api.Assertions.assertTrue
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.io.path.absolutePathString
import kotlin.io.path.copyTo
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * Helpers to run the locally published Amper CLI distribution.
 *
 * Publishes the test prerequisites to Maven local once per test JVM and checks the distribution.
 * Be sure to call [ensurePublished] before any other usage.
 */
object LocalAmperPublication {
    private val rootPublicationDir = Dirs.m2repository.resolve("org/jetbrains/kotlin/kotlin-cli/${AmperBuild.mavenVersion}")

    val distTgz: Path = rootPublicationDir.resolve("kotlin-cli-${AmperBuild.mavenVersion}-dist.tgz")
    val wrapperBat: Path = rootPublicationDir.resolve("kotlin-cli-${AmperBuild.mavenVersion}-wrapper.bat")
    val wrapperSh: Path = rootPublicationDir.resolve("kotlin-cli-${AmperBuild.mavenVersion}-wrapper")

    val installerPs1: Path = rootPublicationDir.resolve("kotlin-cli-${AmperBuild.mavenVersion}-installer.ps1")
    val installerSh: Path = rootPublicationDir.resolve("kotlin-cli-${AmperBuild.mavenVersion}-installer.sh")

    private val publishDistributionLazy by lazy {
        runBlocking {
            val lockFile = Dirs.m2repository.createDirectories().resolve(".kotlin-toolchain-test-publication.lock")
            FileMutexGroup.Default.withDoubleLock(lockFile) {
                publishWithCheckoutWrapper(
                    monikerString = "publish distribution",
                    args = ["do", "-m", "amper-cli", "uploadAmperDistributionLocal"],
                )
                publishWithCheckoutWrapper(
                    monikerString = "publish extensibility-api",
                    args = ["publish", "-m", "amper-extensibility-api", "mavenLocal"],
                )
            }
        }
    }

    @Suppress("ReplacePrintlnWithLogging")  // It's okay for tests.
    private suspend fun publishWithCheckoutWrapper(monikerString: String, args: List<String>) {
        val wrapper = Dirs.amperCheckoutRoot.resolve(if (OsFamily.current.isWindows) "kotlin.bat" else "kotlin")
        val result = runProcess(
            command = buildList {
                add(wrapper.absolutePathString())
                addAll(args)
            },
            workingDir = Dirs.amperCheckoutRoot,
            outputMode = ProcessOutputMode.capture(),
        )

        val (stdout, stderr) = result
        // We capture and print the output here to ensure that it is attributed to the calling thread.
        // This is important for JUnit event reporting so that output is not lost.
        if (stdout.isNotBlank()) for (line in stdout.lines()) if (line.isNotBlank())
            println("$TAG [$monikerString] $line")
        if (stderr.isNotBlank()) for (line in stderr.lines()) if (line.isNotBlank())
            println("$TAG [$monikerString] [err] $line")

        result.checkExitCodeIsZero()
    }

    /**
     * Publishes the test prerequisites to Maven local once per test JVM and checks the distribution.
     */
    internal fun ensurePublished() {
        // Evaluating this triggers the publishing lazily.
        publishDistributionLazy

        for (artifact in [distTgz, wrapperBat, wrapperSh, installerPs1, installerSh]) {
            check(artifact.exists()) { "Kotlin Toolchain publication is missing $artifact after publishing to Maven local" }
        }

        assertTrue(wrapperBat.readText().count { it == '\r' } > 10,
            "Windows wrapper must have \\r in line separators: $wrapperBat")

        assertTrue(wrapperSh.readText().count { it == '\r' } == 0,
            "Unix wrapper must not have \\r in line separators: $wrapperSh")
    }

    /**
     * Copies the locally-published CLI scripts (`kotlin` / `kotlin.bat`) to the given [targetDir].
     */
    fun setupWrappersIn(targetDir: Path) {
        check(targetDir.exists()) { "Cannot setup wrapper scripts in non-existing directory: $targetDir" }

        wrapperBat.copyTo(targetDir.resolve("kotlin.bat"), REPLACE_EXISTING)

        val targetSh = targetDir.resolve("kotlin")
        wrapperSh.copyTo(targetSh, REPLACE_EXISTING)
        targetSh.toFile().setExecutable(true)
    }

    private const val TAG = "[LocalAmperPublication]"
}
