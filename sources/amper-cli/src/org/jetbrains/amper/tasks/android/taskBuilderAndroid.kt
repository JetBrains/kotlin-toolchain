/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.android

import com.android.prefs.AndroidLocationsSingleton
import org.jetbrains.amper.android.sdk.provisioning.AndroidSdkPackageRequest
import org.jetbrains.amper.android.sdk.provisioning.AndroidSdkProvider
import org.jetbrains.amper.compilation.singleLeafFragment
import org.jetbrains.amper.dependency.resolution.ResolutionScope
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.TaskGraphBuilder
import org.jetbrains.amper.engine.TaskName
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.LeafFragment
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.dr.resolver.ModuleDependencies
import org.jetbrains.amper.frontend.jdkSettings
import org.jetbrains.amper.frontend.schema.ProductType
import org.jetbrains.amper.frontend.schema.enabled
import org.jetbrains.amper.frontend.testJdkSettings
import org.jetbrains.amper.system.info.Arch
import org.jetbrains.amper.tasks.ClasspathProvider
import org.jetbrains.amper.tasks.DownloadCompilerPluginsTask
import org.jetbrains.amper.tasks.ModuleSequenceCtx
import org.jetbrains.amper.tasks.ProjectTasksBuilder
import org.jetbrains.amper.tasks.ProjectTasksBuilder.Companion.getTaskOutputPath
import org.jetbrains.amper.tasks.ResolveExternalDependenciesTask
import org.jetbrains.amper.tasks.compose.isComposeEnabledFor
import org.jetbrains.amper.tasks.getModuleDependencies
import org.jetbrains.amper.tasks.java.JavaAnnotationProcessorClasspathTask
import org.jetbrains.amper.tasks.jvm.JvmClassesJarTask
import org.jetbrains.amper.tasks.jvm.JvmCompileTask
import org.jetbrains.amper.tasks.jvm.JvmRuntimeClasspathTask
import org.jetbrains.amper.tasks.jvm.JvmTestTask
import org.jetbrains.amper.tasks.jvm.ProvideJdkTask
import org.jetbrains.amper.tasks.jvm.ProvideKotlinToolchainsTask
import org.jetbrains.amper.tasks.ksp.KspTask
import org.jetbrains.amper.util.BuildType

fun ProjectTasksBuilder.setupAndroidTasks(moduleDependenciesMap: Map<AmperModule, ModuleDependencies>) {
    // Accessing the Android SDK can fail (e.g. because ANDROID_HOME points to a broken location),
    // so projects without Android modules must not pay for it. We can also save a little bit of time with this.
    val hasAndroidModules = allModules().alsoPlatforms(Platform.ANDROID).any()
    if (!hasAndroidModules) {
        return
    }

    val needDefaultSystemImage = runSettings.deviceId == null

    tasks.registerTask {
        InstallGradleDistributionTask(context.userCacheRoot)
    }
    tasks.registerTask {
        GetAndroidPlatformFileFromPackageTask(
            AndroidSdkPackageRequest.CommandLineTools("latest"),
            androidSdkProvider = context.androidSdkProvider,
            taskName = GetAndroidPlatformFileFromPackageTask.InstallCmdlineToolsTaskName,
        )
    }
    tasks.registerTask {
        GetAndroidPlatformFileFromPackageTask(
            packageRequest = AndroidSdkPackageRequest.Emulator,
            androidSdkProvider = context.androidSdkProvider,
            taskName = GetAndroidPlatformFileFromPackageTask.InstallEmulatorTaskName,
        )
    }
    tasks.registerTask {
        GetAndroidPlatformFileFromPackageTask(
            packageRequest = AndroidSdkPackageRequest.PlatformTools,
            androidSdkProvider = context.androidSdkProvider,
            taskName = GetAndroidPlatformFileFromPackageTask.InstallPlatformToolsTaskName,
        )
    }

    allModules().alsoPlatforms(Platform.ANDROID)
        .alsoTests()
        .withEach {
            tasks.setupAndroidPlatformTask(module, context.androidSdkProvider, isTest)
        }

    allModules().alsoPlatforms(Platform.ANDROID)
        .filterModuleType { it != ProductType.KMP_LIB }
        .alsoTests()
        .withEach {
            tasks.setupDownloadBuildToolsTask(module, context.androidSdkProvider, isTest)
            if (needDefaultSystemImage) {
                tasks.setupDownloadSystemImageTask(module, context.androidSdkProvider, isTest)
            }
        }

    allModules().alsoPlatforms(Platform.ANDROID)
        .filterModuleType { it != ProductType.KMP_LIB }
        // No `alsoTests()` here - Android doesn't support unitTest-specific android res.
        .alsoBuildTypes()
        .withEach {
            val fragments = module.fragments.filter { it.isTest == isTest && it.platforms.contains(platform) }

            val prepareTaskName = AndroidPrepareTask.Name(Compilation(module, platform, isTest, buildType))
            tasks.registerTask {
                val _ = dependOn(GetAndroidPlatformFileFromPackageTask.InstallBuildToolsTaskName(Compilation(module, platform, isTest)))
                val _ = dependOn(GetAndroidPlatformFileFromPackageTask.InstallCmdlineToolsTaskName)
                val _ = dependOn(GetAndroidPlatformFileFromPackageTask.InstallPlatformToolsTaskName)
                AndroidPrepareTask(
                    taskName = prepareTaskName,
                    module = module,
                    buildType = buildType,
                    incrementalCache = context.incrementalCache,
                    androidSdkPath = context.androidHomeRoot.path,
                    fragments = fragments,
                    projectRoot = context.projectRoot,
                    userCacheRoot = context.userCacheRoot,
                    taskOutputRoot = context.getTaskOutputPath(prepareTaskName),
                    buildLogsRoot = context.currentLogsRoot,
                    classpathElements = [
                        dependOn(GetAndroidPlatformJarTask.Name(Compilation(module, platform, isTest))),
                        dependOn(ResolveExternalDependenciesTask.Name(Compilation(module, platform, isTest))),
                    ],
                    jdkDependency = dependOn(ProvideJdkTask.Name(module.jdkSettings)),
                    gradleDistributionDependency = dependOn(InstallGradleDistributionTask.TaskName),
                )
            }
        }

    allModules().alsoPlatforms(Platform.ANDROID)
        .filterModuleType { it != ProductType.KMP_LIB }
        // no `alsoTests()` here - we do the unit testing ourselves, no need to build anything with Gradle for that.
        .alsoBuildTypes()
        .withEach {
            val taskName = AndroidBuildTask.Name(Compilation(module, platform, isTest, buildType))
            tasks.registerTask {
                AndroidBuildTask(
                    module = module,
                    buildType = buildType,
                    isTest = false,
                    incrementalCache = context.incrementalCache,
                    androidSdkPath = context.androidHomeRoot.path,
                    fragments = module.fragments.filter { !isTest && it.platforms.contains(platform) },
                    projectRoot = context.projectRoot,
                    userCacheRoot = context.userCacheRoot,
                    taskOutputPath = context.getTaskOutputPath(taskName),
                    buildLogsRoot = context.currentLogsRoot,
                    taskName = taskName,
                    runtimeClasspathDependency =
                        dependOn(JvmRuntimeClasspathTask.Name(Compilation(module, platform, isTest, buildType))),
                    jdkDependency = dependOn(ProvideJdkTask.Name(module.jdkSettings)),
                    gradleDistributionDependency =  dependOn(InstallGradleDistributionTask.TaskName),
                )
            }
        }

    allModules().alsoPlatforms(Platform.ANDROID)
        .alsoTests()
        .withEach {
            val fragments = module.fragments.filter { it.isTest == isTest && it.platforms.contains(platform) }

            tasks.registerTask {
                TransformAarExternalDependenciesTask(
                    taskName = TransformAarExternalDependenciesTask.Name(Compilation(module, Platform.ANDROID, isTest)),
                    incrementalCache = context.incrementalCache,
                    externalDependencies =
                        dependOn(ResolveExternalDependenciesTask.Name(Compilation(module, Platform.ANDROID, isTest))),
                )
            }

            if (isTest) {
                val mockablePlatformJarTaskName = AndroidMockablePlatformJarTask.Name(Compilation(module, platform, false))
                tasks.registerTask {
                    AndroidMockablePlatformJarTask(
                        taskName = mockablePlatformJarTaskName,
                        module = module,
                        buildType = buildType,
                        incrementalCache = context.incrementalCache,
                        androidSdkPath = context.androidHomeRoot.path,
                        fragments = fragments,
                        projectRoot = context.projectRoot,
                        userCacheRoot = context.userCacheRoot,
                        taskOutputRoot = context.getTaskOutputPath(mockablePlatformJarTaskName),
                        buildLogsRoot = context.currentLogsRoot,
                        classpathElements = [
                            dependOn(ResolveExternalDependenciesTask.Name(Compilation(module, platform, false))),
                        ],
                        jdkDependency = dependOn(ProvideJdkTask.Name(module.jdkSettings)),
                        gradleDistributionDependency = dependOn(InstallGradleDistributionTask.TaskName),
                    )
                }
            }
        }

    allModules().alsoPlatforms(Platform.ANDROID)
        .alsoTests()
        .alsoBuildTypes()
        .withEach {
            val fragments = module.fragments.filter { it.isTest == isTest && it.platforms.contains(platform) }
            val leafFragment = fragments.singleLeafFragment()

            // compile
            val compileTaskName = JvmCompileTask.Name(Compilation(module, platform, isTest, buildType))

            tasks.registerTask {
                JvmCompileTask(
                    module = module,
                    isTest = isTest,
                    fragments = fragments,
                    projectRoot = context.projectRoot,
                    tempRoot = context.projectTempRoot,
                    taskName = compileTaskName,
                    incrementalCache = context.incrementalCache,
                    buildOutputRoot = context.buildOutputRoot,
                    buildType = buildType,
                    platform = platform,
                    processRunner = context.processRunner,
                    terminal = context.terminal,
                    openTelemetry = context.openTelemetry,
                    jdkDependency = dependOn(ProvideJdkTask.Name(module.jdkSettings)),
                    kotlinToolchainsDependency = dependOn(ProvideKotlinToolchainsTask.Name(leafFragment.settings.kotlin.version)),
                    compilerPluginsDependency = dependOn(DownloadCompilerPluginsTask.Name(leafFragment)),
                    javaAnnotationProcessorClasspath = if (fragments.any { it.settings.java.annotationProcessing.enabled }) {
                        dependOn(JavaAnnotationProcessorClasspathTask.Name(Compilation(module, platform, isTest)))
                    } else null,
                    mavenPhaseResults = [],
                    classpathElements = buildList {
                        add(dependOn(GetAndroidPlatformJarTask.Name(Compilation(module, platform, isTest))))
                        add(dependOn(TransformAarExternalDependenciesTask.Name(Compilation(module, platform, isTest))))
                        add(dependOn(ResolveExternalDependenciesTask.Name(Compilation(module, platform, isTest))))
                        if (module.type != ProductType.KMP_LIB && !isTest) {
                            add(dependOn(AndroidPrepareTask.Name(Compilation(module, platform, isTest = false, buildType))))
                        }
                        if (isTest) {
                            // test compilation depends on main classes
                            add(dependOn(JvmCompileTask.Name(Compilation(module, platform, isTest = false, buildType))))
                        }
                        val moduleDependencies = moduleDependenciesMap[module]!!
                        moduleDependencies.getModuleDependencies(
                            isTest = isTest,
                            platform = platform,
                            dependencyReason = ResolutionScope.COMPILE,
                        ).forEach { dependsOn ->
                            val isAndroidDependency = platform in dependsOn.leafPlatforms
                            if (isAndroidDependency) {
                                add(dependOn(JvmCompileTask.Name(Compilation(dependsOn, platform, isTest = false, buildType))))
                            } else {
                                // Fallback to depend on classes produced by the JVM fragment of the dependency
                                // to allow supporting Android -> JVM dependencies (see AMPER-5502).
                                checkDependencySupportsJvm(dependsOn)
                                add(dependOn(JvmCompileTask.Name(Compilation(dependsOn, Platform.JVM, isTest = false))))
                            }
                        }
                        if (fragments.any { it.settings.kotlin.ksp.enabled }) {
                            add(dependOn(KspTask.Name(Compilation(module, platform, isTest))))
                        }
                    },
                )
            }

            if (!isTest) {
                // Production always deals with JAR -> AAR, even for `ProductType.ANDROID_APP`
                val jarTaskName = JvmClassesJarTask.Name(Compilation(module, platform, isTest = false, buildType))
                tasks.registerTask {
                    JvmClassesJarTask(
                        taskName = jarTaskName,
                        module = module,
                        buildType = buildType,
                        taskOutputRoot = context.getTaskOutputPath(jarTaskName),
                        incrementalCache = context.incrementalCache,
                        platform = Platform.ANDROID,
                        compile = dependOn(compileTaskName),
                    )
                }

                val aarTaskName = AndroidAarTask.Name(Compilation(module, platform, isTest = false, buildType))
                tasks.registerTask {
                    AndroidAarTask(
                        taskName = aarTaskName,
                        incrementalCache = context.incrementalCache,
                        module = module,
                        buildType = buildType,
                        taskOutputRoot = context.getTaskOutputPath(aarTaskName),
                        tempRoot = context.projectTempRoot,
                        jar = dependOn(jarTaskName),
                        additionalAssetsProviders = if (isComposeEnabledFor(module)) {
                            val leafFragment = module.leafFragments.single { it.platform == platform && !it.isTest }
                            [dependOn(AndroidComposeResourcesTask.Name(leafFragment))]
                        } else [],
                    )
                }
            }

            tasks.registerTask {
                JvmRuntimeClasspathTask(
                    module = module,
                    isTest = isTest,
                    taskName = JvmRuntimeClasspathTask.Name(Compilation(module, platform, isTest, buildType)),
                    classpathElements = buildList {
                        if (isTest) {
                            add(dependOn(TransformAarExternalDependenciesTask.Name(Compilation(module, platform, isTest = true))))
                        }
                        // Third-party-dependencies
                        add(dependOn(ResolveExternalDependenciesTask.Name(Compilation(module, platform, isTest))))
                        if (isTest) {
                            add(dependOn(AndroidMockablePlatformJarTask.Name(Compilation(module, platform, isTest = false))))
                        }

                        // Module-dependencies
                        val moduleDependencies = moduleDependenciesMap[module]!!
                        moduleDependencies.getModuleDependencies(
                            isTest = isTest,
                            platform = platform,
                            dependencyReason = ResolutionScope.RUNTIME,
                        ).forEach { dependsOn ->
                            val isAndroidDependency = platform in dependsOn.leafPlatforms
                            if (!isAndroidDependency) checkDependencySupportsJvm(dependsOn)

                            val archiveTask: TaskName<ClasspathProvider> = if (!isTest && isAndroidDependency) {
                                // Production always depends on AAR for Android module dependency
                                AndroidAarTask.Name(Compilation(dependsOn, platform, isTest = false, buildType))
                            } else {
                                // Depend on JAR in case of test dependency or if we depend on a JVM module
                                val jarTaskPlatform = if (isAndroidDependency) platform else Platform.JVM
                                val jarBuildType = if (isAndroidDependency) buildType else null
                                JvmClassesJarTask.Name(Compilation(dependsOn, jarTaskPlatform, isTest = false, jarBuildType))
                            }
                            add(dependOn(archiveTask))
                        }

                        if (isTest) {
                            // Depend on the test classes
                            add(dependOn(JvmCompileTask.Name(Compilation(module, platform, isTest = true, buildType))))
                            // Depend on the production JAR
                            add(dependOn(JvmClassesJarTask.Name(Compilation(module, platform, isTest = false, buildType))))
                        } else {
                            // Production runtime classpath depends on AAR, not JAR
                            add(dependOn(AndroidAarTask.Name(Compilation(module, platform, isTest = false, buildType))))
                        }
                    },
                )
            }
        }

    allModules().alsoPlatforms(Platform.ANDROID).withEach {
        if (isComposeEnabledFor(module)) {
            val fragment = module.leafFragments.single { it.platform == platform && !it.isTest }
            tasks.registerTask(
                task = AndroidComposeResourcesTask(fragment = fragment),
            )
        }
    }

    allModules()
        .alsoPlatforms(Platform.ANDROID)
        .filterModuleType { it != ProductType.KMP_LIB }
        .alsoBuildTypes()
        .withEach {
            // run
            tasks.registerTask {
                AndroidRunTask(
                    taskName = AndroidRunTask.Name(Compilation(module, platform, isTest = false, buildType)),
                    module = module,
                    buildType = buildType,
                    runSettings = runSettings,
                    androidSdkPath = context.androidHomeRoot.path,
                    avdPath = AndroidLocationsSingleton.avdLocation,
                    androidPlatformPackages = buildList {
                        if (needDefaultSystemImage) {
                            add(dependOn(GetAndroidPlatformFileFromPackageTask.InstallSystemImageTaskName(Compilation(module, platform, isTest = false))))
                        }
                        add(dependOn(GetAndroidPlatformFileFromPackageTask.InstallEmulatorTaskName))
                    },
                    androidBuild = dependOn(AndroidBuildTask.Name(Compilation(module, platform, isTest = false, buildType))),
                )
            }
        }

    allModules()
        .alsoPlatforms(Platform.ANDROID)
        .alsoBuildTypes()
        .withEach {
            // test
            val testTaskName = JvmTestTask.Name(Compilation(module, platform, isTest = false, buildType))
            tasks.registerTask {
                JvmTestTask(
                    module = module,
                    userCacheRoot = context.userCacheRoot,
                    tempRoot = context.projectTempRoot,
                    buildOutputRoot = context.buildOutputRoot,
                    taskName = testTaskName,
                    taskOutputRoot = context.getTaskOutputPath(testTaskName),
                    runSettings = runSettings,
                    incrementalCache = context.incrementalCache,
                    platform = Platform.ANDROID,
                    buildType = buildType,
                    processRunner = context.processRunner,
                    compile = dependOn(JvmCompileTask.Name(Compilation(module, platform, true, buildType))),
                    runtimeClasspath = dependOn(JvmRuntimeClasspathTask.Name(Compilation(module, platform, true, buildType))),
                    jdkDependency = dependOn(ProvideJdkTask.Name(module.testJdkSettings)),
                    mavenPhaseResults = [],
                )
            }
        }

    allModules()
        .alsoPlatforms(Platform.ANDROID)
        .withEach {
            val fragments = module.fragments.filter { !it.isTest && it.platforms.contains(Platform.ANDROID) }
            val taskName = AndroidBundleTask.Name(Compilation(module, Platform.ANDROID, isTest = false))
            tasks.registerTask {
                AndroidBundleTask(
                    module = module,
                    buildType = BuildType.Release,
                    incrementalCache = context.incrementalCache,
                    androidSdkPath = context.androidHomeRoot.path,
                    fragments = fragments,
                    projectRoot = context.projectRoot,
                    userCacheRoot = context.userCacheRoot,
                    taskOutputPath = context.getTaskOutputPath(taskName),
                    buildLogsRoot = context.currentLogsRoot,
                    taskName = taskName,
                    runtimeClasspathDependency = dependOn(
                        JvmRuntimeClasspathTask.Name(Compilation(module, Platform.ANDROID, false, BuildType.Release))
                    ),
                    jdkDependency = dependOn(ProvideJdkTask.Name(module.jdkSettings)),
                    gradleDistributionDependency = dependOn(InstallGradleDistributionTask.TaskName),
                )
            }
        }
}

private fun TaskGraphBuilder.setupAndroidPlatformTask(
    module: AmperModule,
    androidSdkProvider: AndroidSdkProvider,
    isTest: Boolean,
) {
    val androidFragment = getAndroidFragment(module, isTest)
    val compileSdk = androidFragment?.settings?.android?.compileSdk ?: return
    registerTask(
        task = GetAndroidPlatformJarTask(
            packageRequest = AndroidSdkPackageRequest.Platform(
                compileSdk.apiLevel.versionNumber,
                compileSdk.minorApiLevel,
                compileSdk.sdkExtension
            ),
            androidSdkProvider = androidSdkProvider,
            taskName = GetAndroidPlatformJarTask.Name(Compilation(module, Platform.ANDROID, isTest)),
        ),
    )
}

private fun TaskGraphBuilder.setupDownloadBuildToolsTask(
    module: AmperModule,
    androidSdkProvider: AndroidSdkProvider,
    isTest: Boolean,
) {
    val androidFragment = getAndroidFragment(module, isTest)
    val buildToolsVersion = androidFragment?.settings?.android?.buildToolsVersion ?: return
    registerTask(
        task = GetAndroidPlatformFileFromPackageTask(
            packageRequest = AndroidSdkPackageRequest.BuildTools(buildToolsVersion),
            androidSdkProvider = androidSdkProvider,
            taskName = GetAndroidPlatformFileFromPackageTask.InstallBuildToolsTaskName(
                Compilation(module, Platform.ANDROID, isTest),
            ),
        ),
    )
}

private fun TaskGraphBuilder.setupDownloadSystemImageTask(
    module: AmperModule,
    androidSdkProvider: AndroidSdkProvider,
    isTest: Boolean,
) {
    val androidFragment = getAndroidFragment(module, isTest)
    val targetSdk = androidFragment?.settings?.android?.targetSdk?.versionNumber ?: return
    val abi = if (Arch.current == Arch.X64) {
        AndroidSdkPackageRequest.SystemImage.ImageAbi.X86_64
    } else {
        AndroidSdkPackageRequest.SystemImage.ImageAbi.Arm64V8A
    }
    registerTask(
        GetAndroidPlatformFileFromPackageTask(
            AndroidSdkPackageRequest.SystemImage(
                // By default, anything that is higher than target SDK is good enough to run the app with
                minimalAcceptableApiLevel = targetSdk,
                tag = AndroidSdkPackageRequest.SystemImage.ServicesTag.GoogleApis,
                abi = abi
            ),
            androidSdkProvider,
            GetAndroidPlatformFileFromPackageTask.InstallSystemImageTaskName(Compilation(module, Platform.ANDROID, isTest)),
        ),
    )
}

private fun getAndroidFragment(module: AmperModule, isTest: Boolean): LeafFragment? = module
    .fragments
    .filterIsInstance<LeafFragment>()
    .filter { it.isTest == isTest }.firstOrNull { Platform.ANDROID in it.platforms }

private fun ModuleSequenceCtx.checkDependencySupportsJvm(dependsOn: AmperModule) {
    check(Platform.JVM in dependsOn.leafPlatforms) {
        "Module ${dependsOn.userReadableName} has neither Android nor JVM as supported platforms " +
                "but mentioned as a dependency of ${module.userReadableName}. " +
                "Should've been forbidden on the frontend level."
    }
}
