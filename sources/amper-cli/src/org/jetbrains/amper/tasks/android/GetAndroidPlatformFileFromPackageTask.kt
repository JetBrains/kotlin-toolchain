/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.android

import org.jetbrains.amper.android.sdk.provisioning.AndroidLicenseId
import org.jetbrains.amper.android.sdk.provisioning.AndroidSdkPackageRequest
import org.jetbrains.amper.android.sdk.provisioning.AndroidSdkProvider
import org.jetbrains.amper.android.sdk.provisioning.AndroidSdkProvisioningBundle
import org.jetbrains.amper.android.sdk.provisioning.AndroidSdkResult
import org.jetbrains.amper.android.sdk.provisioning.PackagePath
import org.jetbrains.amper.cli.SoftTaskFailureAggregator
import org.jetbrains.amper.cli.SoftTaskFailureException
import org.jetbrains.amper.cli.UserReadableError
import org.jetbrains.amper.cli.userReadableError
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.ProjectTaskName
import org.jetbrains.amper.engine.Task
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.TaskName
import org.jetbrains.amper.tasks.TaskResult
import java.nio.file.Path

class GetAndroidPlatformFileFromPackageTask(
    private val packageRequest: AndroidSdkPackageRequest,
    private val androidSdkProvider: AndroidSdkProvider,
    override val taskName: TaskName<Result>,
) : Task<GetAndroidPlatformFileFromPackageTask.Result> {
    override val executionPool: ExecutionPool
        get() = ExecutionPool.IoIntensive

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): Result =
        Result(provisionAndroidPackage(packageRequest, androidSdkProvider))

    data class Result(
        val outputs: List<Path>
    ) : TaskResult

    object InstallCmdlineToolsTaskName : ProjectTaskName<Result>(
        internalName = "installCmdlineTools",
        operationMoniker = "Installing `cmdline-tools` for Android",
    )

    object InstallEmulatorTaskName : ProjectTaskName<Result>(
        internalName = "installEmulator",
        operationMoniker = "Installing Android Emulator",
    )

    object InstallPlatformToolsTaskName : ProjectTaskName<Result>(
        internalName = "installPlatformTools",
        operationMoniker = "Installing `platform-tools` for Android",
    )

    // TODO: Make a ProjectTaskName, this should be reused and not needed per compilation.
    class InstallBuildToolsTaskName(compilation: Compilation) : CompilationTaskName<Result>(
        compilation = compilation,
        internalName = "installBuildTools",
        operationMoniker = "installing `build-tools` for Android",
    )

    class InstallSystemImageTaskName(compilation: Compilation) : CompilationTaskName<Result>(
        compilation = compilation,
        internalName = "installSystemImage",
        operationMoniker = "installing Android System Image",
    )
}

context(executionContext: TaskGraphExecutionContext)
internal suspend fun provisionAndroidPackage(
    packageRequest: AndroidSdkPackageRequest,
    androidSdkProvider: AndroidSdkProvider,
): List<Path> {
    val provisionResult = context(executionContext.eventSink) {
        androidSdkProvider.provision(packageRequest)
    }
    when (provisionResult) {
        // TODO: Add traces to the request? E.g., where the version of Android Platform was defined
        is AndroidSdkResult.Error -> userReadableError(provisionResult.message)
        is AndroidSdkResult.Success -> {
            val androidPackage = provisionResult.androidPackage
            if (!androidPackage.license.isAccepted()) {
                // TODO: Support license acceptance in the interactive mode?
                throw LicenseCheckException(
                    licenseId = androidPackage.license.licenseId,
                    packagePath = androidPackage.packagePath,
                )
            }

            return [androidPackage.location]
        }
    }
}

private class LicenseCheckException(
    val licenseId: AndroidLicenseId,
    val packagePath: PackagePath
) : SoftTaskFailureException() {
    override val aggregator: SoftTaskFailureAggregator = LicenseCheckException

    companion object : SoftTaskFailureAggregator {
        override fun aggregate(exceptions: List<SoftTaskFailureException>): UserReadableError {
            val licenseCheckExceptions = exceptions.filterIsInstance<LicenseCheckException>()
            val groupedByLicenseId = licenseCheckExceptions.groupBy { it.licenseId }

            return UserReadableError(
                AndroidSdkProvisioningBundle.message(
                    "android.sdk.licenses.unaccepted",
                    groupedByLicenseId.entries.joinToString("\n") { [licenseId, exceptions] ->
                        AndroidSdkProvisioningBundle.message("android.sdk.missing.license.entry", licenseId, exceptions.map { it.packagePath }.distinct().sortedBy { it.path })
                    },
                ),
                exitCode = 1,
                isMarkdown = true,
            )
        }
    }
}