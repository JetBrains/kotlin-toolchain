/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.tasks.android

import kotlinx.serialization.json.Json
import org.jetbrains.amper.cli.context.AmperProjectTempRoot
import org.jetbrains.amper.engine.BuildTask
import org.jetbrains.amper.engine.Compilation
import org.jetbrains.amper.engine.CompilationTaskName
import org.jetbrains.amper.engine.ExecutionPool
import org.jetbrains.amper.engine.TaskDependency
import org.jetbrains.amper.engine.TaskGraphExecutionContext
import org.jetbrains.amper.engine.result
import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.LeafFragment
import org.jetbrains.amper.frontend.Platform
import org.jetbrains.amper.frontend.schema.ProductType
import org.jetbrains.amper.frontend.schema.desugarJdkLibsCoordinates
import org.jetbrains.amper.frontend.schema.effectiveNamespace
import org.jetbrains.amper.incrementalcache.IncrementalCache
import org.jetbrains.amper.jar.ZipInput
import org.jetbrains.amper.jar.writeZip
import org.jetbrains.amper.tasks.ClasspathElementType
import org.jetbrains.amper.tasks.ClasspathProvider
import org.jetbrains.amper.tasks.TaskOutputRoot
import org.jetbrains.amper.tasks.TaskResult
import org.jetbrains.amper.tasks.jvm.JvmClassesJarTask
import org.jetbrains.amper.util.BuildType
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteIfExists
import kotlin.io.path.deleteRecursively
import kotlin.io.path.div
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.pathString
import kotlin.io.path.writeText
import kotlin.math.absoluteValue

/**
 * Creates an AAR (Android Archive) to be consumed later by the AGP in the Gradle build.
 * Can contain various things from classes, java resources, android assets, android resources, native libraries, etc.
 * See [the AAR spec](https://developer.android.com/studio/projects/android-library#aar-contents) for extensive info.
 *
 * We use AAR only as an implementation detail to supply compiled classes and prepared assets to the AGP for the final
 * application build stage.
 *
 * AAR is generally the way to go for library publishing; however, currently we do not support that.
 *
 * **Inputs**:
 * - [JvmClassesJarTask.Result]
 * - [AdditionalAndroidAssetsProvider]*
 *
 * **Output**: [ClasspathProvider]
 */
internal class AndroidAarTask(
    override val taskName: Name,
    override val module: AmperModule,
    override val buildType: BuildType,
    private val incrementalCache: IncrementalCache,
    private val taskOutputRoot: TaskOutputRoot,
    private val tempRoot: AmperProjectTempRoot,
    private val jar: TaskDependency<JvmClassesJarTask.Result>,
    private val additionalAssetsProviders: List<TaskDependency<AdditionalAndroidAssetsProvider>>,
) : BuildTask<AndroidAarTask.Result> {
    override val executionPool: ExecutionPool
        get() = ExecutionPool.IoIntensive

    override val isTest: Boolean
        get() = false

    override val platform: Platform
        get() = Platform.ANDROID

    context(executionContext: TaskGraphExecutionContext)
    override suspend fun run(dependenciesResult: List<TaskResult>): Result {
        val jarResult = jar.result

        // TODO: Implement picking up actual user-provided assets?
        // Each provider hands over assets that are already merged across the fragments it covers, so refinement is
        // resolved before this point. Providers are independent of each other and cannot override one another.
        val additionalAssets = additionalAssetsProviders.map { it.result }

        val outputAarPath = taskOutputRoot.path / jarResult.jarPath.nameWithoutExtension.plus(".aar")

        val inputFiles = buildList {
            additionalAssets.forEach { result -> result.assetsRoots.forEach { add(it.path) } }
            add(jarResult.jarPath)
        }
        val androidSettings = module.fragments
            .filterIsInstance<LeafFragment>()
            // There should be only single leaf Android main fragment
            .single { !it.isTest && Platform.ANDROID in it.platforms }
            .settings
            .android
        val namespace =  if (module.type == ProductType.ANDROID_APP) {
            // The main manifest for Android application will be passed and merged via AGP, so the AAR built
            // for the application is purely the implementation detail.
            // To be sure that the namespace doesn't clash with the APK manifest, we use the mangled namespace
            // which should guarantee the uniqueness inside the project.
            "${androidSettings.namespace}.ktc.mangled.p${androidSettings.namespace.hashCode().absoluteValue}"
        } else {
            androidSettings.effectiveNamespace(module)
        }
        val desugaring = androidSettings.desugaring
        val inputValues = mapOf(
            "outputPath" to outputAarPath.pathString,
            "requiredPackagingDirs" to Json.encodeToString(
                additionalAssets.map { result -> result.assetsRoots.map { it.path.pathString } }
            ),
            "android.minSdk" to androidSettings.minSdk.toString(),
            "android.targetSdk" to androidSettings.targetSdk.toString(),
            "android.namespace" to namespace,
            "android.desugaring" to "${desugaring.enabled}:${desugaring.desugarJdkLibsCoordinates}",
        )
        incrementalCache.execute(taskName.id.value, inputValues, inputFiles) {
            outputAarPath.deleteIfExists()
            outputAarPath.createParentDirectories()

            val tempDir = createTempDirectory(tempRoot.path)
            try {
                val manifestStubFile = tempDir / "AndroidManifest.xml"
                // TODO: Use a user-provided Manifest if any? Require it? Require `namespace` to be set for libraries?
                manifestStubFile.writeText(
                    //language=xml
                    """
                        <?xml version="1.0" encoding="utf-8"?>
                        <manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$namespace">
                            <uses-sdk android:minSdkVersion="${androidSettings.minSdk}" android:targetSdkVersion="${androidSettings.targetSdk}" />
                        </manifest>
                    """.trimIndent()
                )
                val aarMetadataFile = if (module.type != ProductType.ANDROID_APP && desugaring.enabled) {
                    // The metadata makes AGP enforce the desugaring requirement in the applications that consume
                    // this AAR. The properties mirror the ones AGP writes for its own libraries. The AGP floor is
                    // the oldest version that enforces the desugar_jdk_libs checks (8.3.0); older versions ignore them.
                    (tempDir / "aar-metadata.properties").apply {
                        writeText(
                            """
                                aarFormatVersion=1.0
                                aarMetadataVersion=1.0
                                minCompileSdk=${androidSettings.compileSdk.apiLevel.versionNumber}
                                minCompileSdkExtension=${androidSettings.compileSdk.sdkExtension ?: 0}
                                minAndroidGradlePluginVersion=8.3.0
                                coreLibraryDesugaringEnabled=true
                                desugarJdkLib=${desugaring.desugarJdkLibsCoordinates}
                            """.trimIndent()
                        )
                    }
                } else {
                    null
                }
                val assetsDir = Path("assets")
                outputAarPath.writeZip(
                    inputs = buildList {
                        this += ZipInput(
                            path = jarResult.jarPath,
                            destPathInArchive = Path("libs") / jarResult.jarPath.name,
                        )
                        this += ZipInput(
                            path = manifestStubFile,
                            destPathInArchive = manifestStubFile.fileName,
                        )
                        aarMetadataFile?.let { file ->
                            this += ZipInput(
                                path = file,
                                destPathInArchive = Path("META-INF/com/android/build/gradle/aar-metadata.properties"),
                            )
                        }
                        additionalAssets.forEach { asset ->
                            asset.assetsRoots.forEach { assetsRoot ->
                                this += ZipInput(
                                    path = assetsRoot.path,
                                    destPathInArchive = assetsDir,
                                )
                            }
                        }
                    }
                )
            } finally {
                tempDir.deleteRecursively()
            }
            IncrementalCache.ExecutionResult(
                outputFiles = listOf(outputAarPath),
            )
        }

        return Result(
            aarPath = outputAarPath,
        )
    }

    class Result(
        val aarPath: Path,
    ) : TaskResult, ClasspathProvider {
        override val runtimeClasspath: List<Path> = [ aarPath ]
        override val classpathElementType: ClasspathElementType
            get() = ClasspathElementType.TransformedDependencies
    }

    class Name(compilation: Compilation) : CompilationTaskName<Result>(
        compilation = compilation,
        internalName = "aar",
        operationMoniker = "writing AAR",
    )
}
