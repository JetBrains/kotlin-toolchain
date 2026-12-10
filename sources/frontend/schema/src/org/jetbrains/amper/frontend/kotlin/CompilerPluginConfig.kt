/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.kotlin

import org.jetbrains.amper.core.UsedInIdePlugin
import org.jetbrains.amper.frontend.kotlin.CompilerPluginConfig.Option
import org.jetbrains.amper.frontend.schema.KotlinVersion
import java.nio.file.Path
import kotlin.io.path.absolutePathString

private const val KOTLIN_GROUP_ID = "org.jetbrains.kotlin"

/**
 * The configuration for a Kotlin compiler plugin.
 */
@UsedInIdePlugin
sealed interface CompilerPluginConfig {
    /**
     * The plugin ID used to associate options with the corresponding plugin when calling the compiler.
     * It is exposed by each plugin's implementation in their `CommandLineProcessor.pluginId` property, or in
     * `KotlinCompilerPluginSupportPlugin.getCompilerPluginId`.
     */
    val id: String

    /**
     * Options configured for this compiler plugin.
     */
    val options: List<Option>

    /**
     * The maven coordinates to download the plugin from.
     */
    val mavenCoordinates: MavenCoordinates

    data class Option(val name: String, val value: String)

    data class MavenCoordinates(
        val groupId: String,
        val artifactId: String,
        val version: String,
    )
}

data class SerializationCompilerPluginConfig(val kotlinVersion: KotlinVersion) : CompilerPluginConfig {
    // https://github.com/JetBrains/kotlin/blob/cb4652c3452c43aa5060407c0dc26746ca01eabb/libraries/tools/kotlin-serialization/src/common/kotlin/org/jetbrains/kotlinx/serialization/gradle/SerializationSubplugin.kt#L44
    override val id = "org.jetbrains.kotlinx.serialization"
    override val options = emptyList<Option>()
    override val mavenCoordinates = CompilerPluginConfig.MavenCoordinates(
        groupId = KOTLIN_GROUP_ID,
        artifactId = "kotlin-serialization-compiler-plugin-embeddable",
        version = kotlinVersion.notation,
    )
}

data class AllOpenCompilerPluginConfig(
    val kotlinVersion: KotlinVersion,
    val annotations: List<String>,
    val presets: List<String>,
) : CompilerPluginConfig {
    // https://github.com/JetBrains/kotlin/blob/cb4652c3452c43aa5060407c0dc26746ca01eabb/libraries/tools/kotlin-allopen/src/common/kotlin/org/jetbrains/kotlin/allopen/gradle/AllOpenSubplugin.kt#L71
    override val id = "org.jetbrains.kotlin.allopen"
    override val options = buildList {
        addAll(annotations.map { Option(name = "annotation", value = it) })
        addAll(presets.map { Option(name = "preset", value = it) })
    }
    override val mavenCoordinates = CompilerPluginConfig.MavenCoordinates(
        groupId = KOTLIN_GROUP_ID,
        artifactId = "kotlin-allopen-compiler-plugin-embeddable",
        version = kotlinVersion.notation,
    )
}

data class NoArgCompilerPluginConfig(
    val kotlinVersion: KotlinVersion,
    val annotations: List<String>,
    val presets: List<String>,
    val invokeInitializers: Boolean,
) : CompilerPluginConfig {
    // https://github.com/JetBrains/kotlin/blob/cb4652c3452c43aa5060407c0dc26746ca01eabb/libraries/tools/kotlin-noarg/src/common/kotlin/org/jetbrains/kotlin/noarg/gradle/NoArgSubplugin.kt#L75
    override val id = "org.jetbrains.kotlin.noarg"
    override val options = buildList {
        addAll(annotations.map { Option(name = "annotation", value = it) })
        addAll(presets.map { Option(name = "preset", value = it) })
        add(Option(name = "invokeInitializers", value = invokeInitializers.toString()))
    }
    override val mavenCoordinates = CompilerPluginConfig.MavenCoordinates(
        groupId = KOTLIN_GROUP_ID,
        artifactId = "kotlin-noarg-compiler-plugin-embeddable",
        version = kotlinVersion.notation,
    )
}

data class DataFrameCompilerPluginConfig(
    val kotlinVersion: KotlinVersion,
) : CompilerPluginConfig {
    // https://github.com/JetBrains/kotlin/blob/1b436477389b6087581cd6fd8cf95c40c6982519/plugins/kotlin-dataframe/kotlin-dataframe.cli/src/org/jetbrains/kotlinx/dataframe/plugin/FirDataFrameComponentRegistrar.kt#L127
    override val id = "org.jetbrains.kotlin.dataframe"

    // We don't support any option yet:
    // * 'disableTopLevelExtensionProperties' is an obsolete compatibility mode and will likely to be removed.
    // * 'schemasPath' is part of a feature that is not ready yet, and might be renamed.
    // See: https://youtrack.jetbrains.com/issue/AMPER-4881/Support-dataframe-compiler-plugin#focus=Comments-27-14024808.0-0
    override val options: List<Option> = []

    override val mavenCoordinates = CompilerPluginConfig.MavenCoordinates(
        groupId = KOTLIN_GROUP_ID,
        // https://github.com/JetBrains/kotlin/blob/1b436477389b6087581cd6fd8cf95c40c6982519/plugins/kotlin-dataframe/build.gradle.kts#L59
        artifactId = "kotlin-dataframe-compiler-plugin-experimental",
        version = kotlinVersion.notation,
    )
}

data class JsPlainObjectsCompilerPluginConfig(
    val kotlinVersion: KotlinVersion,
) : CompilerPluginConfig {
    // https://github.com/JetBrains/kotlin/blob/cb4652c3452c43aa5060407c0dc26746ca01eabb/libraries/tools/js-plain-objects/src/common/kotlin/org/jetbrains/kotlinx/jso/gradle/JsPlainObjectsKotlinGradleSubplugin.kt#L43
    override val id = "org.jetbrains.kotlinx.js-plain-objects"
    override val options = emptyList<Option>()
    override val mavenCoordinates = CompilerPluginConfig.MavenCoordinates(
        groupId = KOTLIN_GROUP_ID,
        // https://github.com/JetBrains/kotlin/blob/cb4652c3452c43aa5060407c0dc26746ca01eabb/libraries/tools/js-plain-objects/src/common/kotlin/org/jetbrains/kotlinx/jso/gradle/JsPlainObjectsKotlinGradleSubplugin.kt#L25
        artifactId = "kotlinx-js-plain-objects-compiler-plugin-embeddable",
        version = kotlinVersion.notation,
    )
}

data class PowerAssertCompilerPluginConfig(
    val kotlinVersion: KotlinVersion,
    val functions: List<String>,
) : CompilerPluginConfig {
    // https://github.com/JetBrains/kotlin/blob/4788eb845b46d8639afafa1674f7e81028dcbfb8/plugins/power-assert/power-assert.cli/src/org/jetbrains/kotlin/powerassert/PowerAssertCommandLineProcessor.kt#L28
    // https://github.com/JetBrains/kotlin/blob/4788eb845b46d8639afafa1674f7e81028dcbfb8/libraries/tools/kotlin-power-assert/src/common/kotlin/org/jetbrains/kotlin/powerassert/gradle/PowerAssertGradlePlugin.kt#L62
    override val id = "org.jetbrains.kotlin.powerassert"
    override val options = buildList {
        addAll(functions.map { Option(name = "function", value = it) })
    }
    override val mavenCoordinates = CompilerPluginConfig.MavenCoordinates(
        groupId = KOTLIN_GROUP_ID,
        artifactId = "kotlin-power-assert-compiler-plugin-embeddable",
        version = kotlinVersion.notation,
    )
}

data class ParcelizeCompilerPluginConfig(
    val kotlinVersion: KotlinVersion,
    val additionalAnnotations: List<String>,
) : CompilerPluginConfig {
    // https://github.com/JetBrains/kotlin/blob/cb4652c3452c43aa5060407c0dc26746ca01eabb/libraries/tools/kotlin-gradle-plugin/src/common/kotlin/org/jetbrains/kotlin/gradle/targets/android/internal/ParcelizeSubplugin.kt#L44
    override val id = "org.jetbrains.kotlin.parcelize"
    override val options = additionalAnnotations.map {
        Option(name = "additionalAnnotation", value = it)
    }
    override val mavenCoordinates = CompilerPluginConfig.MavenCoordinates(
        groupId = KOTLIN_GROUP_ID,
        artifactId = "kotlin-parcelize-compiler",
        version = kotlinVersion.notation,
    )
}

data class ComposeCompilerPluginConfig(val kotlinVersion: KotlinVersion) : CompilerPluginConfig {
    // https://github.com/JetBrains/kotlin/blob/cb4652c3452c43aa5060407c0dc26746ca01eabb/libraries/tools/kotlin-compose-compiler/src/common/kotlin/org/jetbrains/kotlin/compose/compiler/gradle/ComposeCompilerSubplugin.kt#L146
    override val id = "androidx.compose.compiler.plugins.kotlin"
    override val options = listOf(
        // added for hot reload
        Option(name = "generateFunctionKeyMetaAnnotations", value = "true"),
        Option(name = "sourceInformation", value = "true"),
    )
    override val mavenCoordinates = CompilerPluginConfig.MavenCoordinates(
        groupId = KOTLIN_GROUP_ID,
        artifactId = "kotlin-compose-compiler-plugin-embeddable",
        version = kotlinVersion.notation,
    )
}

data class LombokCompilerPluginConfig(val kotlinVersion: KotlinVersion) : CompilerPluginConfig {
    override val id = "org.jetbrains.kotlin.lombok"
    override val options = emptyList<Option>()
    override val mavenCoordinates = CompilerPluginConfig.MavenCoordinates(
        groupId = KOTLIN_GROUP_ID,
        artifactId = "kotlin-lombok-compiler-plugin-embeddable",
        version = kotlinVersion.notation,
    )
}

internal fun ktorCompilerPlugin(
    ktorVersion: String,
    openApiCodeInference: Boolean,
    openApiOnlyCommented: Boolean,
    openApiDebug: Boolean,
    openApiLogDir: Path?,
): ThirdPartyCompilerPluginConfig = ThirdPartyCompilerPluginConfig(
    // https://github.com/ktorio/ktor-build-plugins/blob/main/plugin/src/main/kotlin/io/ktor/plugin/features/CompilerPlugin.kt
    id = "io.ktor.ktor-compiler-plugin",
    options = buildList {
        // This config is only used when OpenAPI is enabled, so we always pass true
        add(Option(name = "openApiEnabled", value = "true"))
        add(Option(name = "openApiCodeInference", value = openApiCodeInference.toString()))
        add(Option(name = "openApiOnlyCommented", value = openApiOnlyCommented.toString()))
        add(Option(name = "openApiDebug", value = openApiDebug.toString()))
        if (openApiLogDir != null) {
            add(Option(name = "openApiLogDir", value = openApiLogDir.absolutePathString()))
        }
    },
    mavenCoordinates = CompilerPluginConfig.MavenCoordinates(
        groupId = "io.ktor",
        artifactId = "ktor-compiler-plugin",
        version = ktorVersion,
    ),
)

internal fun kotlinxRpcCompilerPlugins(
    kotlinVersion: KotlinVersion,
    kotlinxRpcVersion: String,
    annotationTypeSafetyEnabled: Boolean,
): List<CompilerPluginConfig> = buildList {
    for (subpluginName in setOf("k2", "common", "backend", "cli")) {
        add(
            ThirdPartyCompilerPluginConfig(
                // https://github.com/Kotlin/kotlinx-rpc/blob/2b895329b779d6560363f4fb79eed0e27ea82e07/gradle-plugin/src/main/kotlin/kotlinx/rpc/RpcPluginConst.kt#L14
                id = "org.jetbrains.kotlinx.rpc",
                // We only want to add options in one of the subplugins, so we use cli like in the Gradle plugin
                // https://github.com/Kotlin/kotlinx-rpc/blob/2b895329b779d6560363f4fb79eed0e27ea82e07/gradle-plugin/src/main/kotlin/kotlinx/rpc/compilerPlugins.kt#L25-L39
                options = if (subpluginName == "cli") {
                    listOf(Option(name = "annotation-type-safety", value = annotationTypeSafetyEnabled.toString()))
                } else {
                    emptyList()
                },
                mavenCoordinates = CompilerPluginConfig.MavenCoordinates(
                    groupId = "org.jetbrains.kotlinx",
                    // https://github.com/Kotlin/kotlinx-rpc/blob/2b895329b779d6560363f4fb79eed0e27ea82e07/gradle-plugin/src/main/kotlin/kotlinx/rpc/RpcPluginConst.kt#L15
                    // + the suffix added there: https://github.com/Kotlin/kotlinx-rpc/blob/2b895329b779d6560363f4fb79eed0e27ea82e07/gradle-plugin/src/main/kotlin/kotlinx/rpc/compilerPlugins.kt#L13-L26
                    artifactId = "kotlinx-rpc-compiler-plugin-$subpluginName",
                    // https://github.com/Kotlin/kotlinx-rpc/blob/2b895329b779d6560363f4fb79eed0e27ea82e07/gradle-plugin/src/main/kotlin/kotlinx/rpc/RpcPluginConst.kt#L22
                    version = "${kotlinVersion.notation}-$kotlinxRpcVersion",
                )
            )
        )
    }
}

@Suppress("unused") // currently provided so the IDE can prepare 3rd-party compiler plugin support
data class ThirdPartyCompilerPluginConfig(
    override val id: String,
    override val options: List<Option>,
    override val mavenCoordinates: CompilerPluginConfig.MavenCoordinates,
) : CompilerPluginConfig
