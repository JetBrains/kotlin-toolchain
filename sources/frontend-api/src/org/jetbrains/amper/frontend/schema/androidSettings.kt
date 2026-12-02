/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.schema

import org.jetbrains.amper.frontend.AmperModule
import org.jetbrains.amper.frontend.api.CanBeReferenced
import org.jetbrains.amper.frontend.api.DeprecatedSchema
import org.jetbrains.amper.frontend.api.KnownIntValues
import org.jetbrains.amper.frontend.api.KnownStringValues
import org.jetbrains.amper.frontend.api.Misnomers
import org.jetbrains.amper.frontend.api.NotBlank
import org.jetbrains.amper.frontend.api.ProductTypeSpecific
import org.jetbrains.amper.frontend.api.SchemaDoc
import org.jetbrains.amper.frontend.api.SchemaNode
import org.jetbrains.amper.frontend.api.Shorthand
import org.jetbrains.amper.frontend.api.TraceableString
import org.jetbrains.amper.frontend.api.isDefault
import org.jetbrains.amper.frontend.publishingSettings
import org.jetbrains.amper.frontend.tree.ReferenceNode
import org.jetbrains.amper.frontend.tree.RefinedTreeNode
import java.util.*
import kotlin.io.path.Path
import kotlin.math.absoluteValue

@JvmInline
value class AndroidVersion(val versionNumber: Int): Comparable<AndroidVersion> {
    override fun compareTo(other: AndroidVersion): Int = versionNumber.compareTo(other.versionNumber)

    override fun toString(): String = versionNumber.toString()
}

class AndroidSettings : SchemaNode() {
    @Misnomers("minApiLevel")
    @SchemaDoc("Minimum API level needed to run the application. " +
            "[Read more](https://developer.android.com/guide/topics/manifest/uses-sdk-element.html)")
    @KnownIntValues(37, 36, 35, 34, 33, 32, 31, 30, 29, 28, 27, 26, 25, 24, 23, 22, 21)
    val minSdk by value(AndroidVersion(DefaultVersions.androidMinApiLevel))

    @Misnomers("maxApiLevel")
    @SchemaDoc("Maximum API level on which the application can run. " +
            "[Read more](https://developer.android.com/guide/topics/manifest/uses-sdk-element.html)")
    @DeprecatedSchema("android.max.sdk.deprecated", isError = true)
    @Deprecated("maxSdk isn't recommended to be used in the applications. See https://developer.android.com/guide/topics/manifest/uses-sdk-element.html#maxsdk.")
    val maxSdk by nullableValue<AndroidVersion>()

    @Misnomers("targetApiLevel")
    @SchemaDoc("The target API level for the application. " +
            "[Read more](https://developer.android.com/guide/topics/manifest/uses-sdk-element.html)")
    @KnownIntValues(37, 36, 35, 34, 33, 32, 31, 30, 29, 28, 27, 26, 25, 24, 23, 22, 21)
    val targetSdk by referenceValue(::compileSdk, AndroidCompileSdkVersion::apiLevel)

    @CanBeReferenced // by targetSdk
    @Misnomers("compileApiLevel")
    @SchemaDoc("The API level to compile the code. The code can use only the Android APIs up to that API level. " +
            "[Read more](https://developer.android.com/reference/tools/gradle-api/com/android/build/api/dsl/CommonExtension#compileSdk())")
    val compileSdk: AndroidCompileSdkVersion by nested()

    @CanBeReferenced // by namespace
    @SchemaDoc("The ID for the application on a device and in the Google Play Store. " +
            "It must not change across publications of the same application, choose wisely. " +
            "If you need to change the package name for the generated `R` and `BuildConfig` " +
            "classes, leave the `applicationId` untouched, and set the `namespace` explicitly. " +
            "[Read more](https://developer.android.com/build/configure-app-module#set-application-id)")
    @ProductTypeSpecific(ProductType.ANDROID_APP)
    @NotBlank
    val applicationId by nullableValue<String>()

    /**
     * NB: in cases where the non-null namespace is expected, use [effectiveNamespace]
     * (as long as the model doesn't have any errors reported).
     */
    @Misnomers("packageName")
    @SchemaDoc("A Kotlin or Java package name for the generated `R` and `BuildConfig` classes. " +
            "For applications, defaults to the `applicationId`. " +
            "[Read more](https://developer.android.com/build/configure-app-module#set-namespace)")
    @NotBlank
    val namespace by referenceValue(::applicationId)

    @SchemaDoc("Application signing settings. " +
    "[Read more](https://developer.android.com/studio/publish/app-signing)")
    @ProductTypeSpecific(ProductType.ANDROID_APP)
    val signing: AndroidSigningSettings by nested()

    @SchemaDoc("Version code. " +
            "[Read more](https://developer.android.com/studio/publish/versioning#versioningsettings)")
    @ProductTypeSpecific(ProductType.ANDROID_APP)
    val versionCode by value(1)

    @SchemaDoc("Version name. " +
            "[Read more](https://developer.android.com/studio/publish/versioning#versioningsettings)")
    @ProductTypeSpecific(ProductType.ANDROID_APP)
    @NotBlank
    val versionName by value("unspecified")

    @Misnomers("packagingOptions")
    @SchemaDoc("Packaging options for java resource files.")
    @ProductTypeSpecific(ProductType.ANDROID_APP)
    val resourcePackaging: AndroidJavaResourcesPackagingSettings by nested()

    @Misnomers("abis", "supportedAbis", "ndkAbiFilters")
    @SchemaDoc("The set of Android ABIs to package native libraries for. " +
            "Only the ABI directories listed here are packaged in the APK or bundle.<br>" +
            "When empty (the default), every ABI found in the native libraries of this module and its dependencies " +
            "is packaged.<br>" +
            "Example: 'arm64-v8a', 'x86_64', etc. " +
            "[Read more](https://developer.android.com/ndk/guides/abis)")
    @ProductTypeSpecific(ProductType.ANDROID_APP)
    @KnownStringValues("arm64-v8a", "armeabi-v7a", "x86_64", "x86", "riscv64")
    val abiFilters by value<List<TraceableString>>(default = [])

    @SchemaDoc("Configure [Kotlin Parcelize](https://developer.android.com/kotlin/parcelize) to automatically " +
            "implement the `Parcelable` interface for classes annotated with `@Parcelize`.")
    val parcelize: ParcelizeSettings by nested()

    @SchemaDoc("Configure [core library desugaring](https://developer.android.com/studio/write/java8-support) " +
            "to use Java 8+ APIs, such as `java.time`, on older Android versions. " +
            "For libraries, enabling it declares the desugaring requirement for the applications that consume them.")
    val desugaring: DesugaringSettings by nested()

    // The default should be at least as high as the minimal version supported by the AGP we use:
    // https://developer.android.com/build/releases/gradle-plugin (see SDK Build Tools Minimum version field)
    @SchemaDoc("Version of [SDK Build Tools](https://developer.android.com/tools/releases/build-tools) to use.")
    @NotBlank
    val buildToolsVersion by value(DefaultVersions.androidBuildTools)
}

class AndroidCompileSdkVersion : SchemaNode() {

    class AndroidCompileSdkMinorDefaultTransform : ReferenceNode.TransformFunction<Int> {
        override fun transform(node: RefinedTreeNode): Int =
            if (node.trace.isDefault) DefaultVersions.androidCompileApiLevelMinor else 0
    }

    @Shorthand
    @SchemaDoc("The Android API level to compile the project against.")
    @KnownIntValues(37, 36, 35, 34, 33, 32, 31, 30, 29, 28, 27, 26, 25, 24, 23, 22, 21)
    val apiLevel by value(AndroidVersion(DefaultVersions.androidCompileApiLevelMajor))

    @SchemaDoc("Minor API level of the Android API.")
    val minorApiLevel by referenceValue(
        property = ::apiLevel,
        description = "default minor version (${DefaultVersions.androidCompileApiLevelMinor}) if the major is also the default, or 0 if the major is set explicitly",
        transformValue = AndroidCompileSdkMinorDefaultTransform(),
    )

    @SchemaDoc("The Android SDK extension level to compile the project against. " +
            "[Read more](https://developer.android.com/guide/sdk-extensions)")
    val sdkExtension by nullableValue<Int>()
}

class AndroidSigningSettings : SchemaNode() {
    @Shorthand
    @SchemaDoc("Enables signing with keystore")
    val enabled by value(default = false)

    @Misnomers("keystoreFile")
    @SchemaDoc("Properties file where the keystore data is stored.")
    val propertiesFile by value(Path("keystore.properties"))
}

enum class KeystoreProperty(val key: String) {
    StoreFile("storeFile"),
    StorePassword("storePassword"),
    KeyAlias("keyAlias"),
    KeyPassword("keyPassword")
}

val Properties.storeFile: String? get() = getProperty(KeystoreProperty.StoreFile.key)
val Properties.storePassword: String? get() = getProperty(KeystoreProperty.StorePassword.key)
val Properties.keyAlias: String? get() = getProperty(KeystoreProperty.KeyAlias.key)
val Properties.keyPassword: String? get() = getProperty(KeystoreProperty.KeyPassword.key)

class ParcelizeSettings : SchemaNode() {

    @Shorthand
    @SchemaDoc("Enables [Parcelize](https://developer.android.com/kotlin/parcelize). When enabled, an " +
            "implementation of the `Parcelable` interface is automatically generated for classes annotated with " +
            "`@Parcelize`.")
    val enabled by value(default = false)

    @SchemaDoc("The full-qualified name of additional annotations that should be considered as `@Parcelize`. " +
            "This is useful if you need to annotate classes in common code shared between different platforms, where " +
            "the real `@Parcelize` annotation is not available. In that case, create your own common annotation and " +
            "add its fully-qualified name here so that Parcelize recognizes it.")
    val additionalAnnotations: List<TraceableString> by value(default = emptyList())
}

class DesugaringSettings : SchemaNode() {

    @Shorthand
    @SchemaDoc("Enables core library desugaring. When enabled, Java 8+ APIs, such as `java.time`, " +
            "can be used on Android versions that don't support them natively.")
    val enabled by value(default = false)

    @SchemaDoc("The [desugar_jdk_libs](https://github.com/google/desugar_jdk_libs) library that provides " +
            "implementations of the desugared APIs, in the `groupId:artifactId[:version]` Maven coordinates, " +
            "or a catalog reference. The set of the desugared APIs is selected by the artifact: " +
            "`desugar_jdk_libs`, `desugar_jdk_libs_minimal`, or `desugar_jdk_libs_nio`. " +
            "An omitted version or library defaults to `com.android.tools:desugar_jdk_libs` " +
            "with the default version of the toolchain. " +
            "[Read more](https://d.android.com/r/tools/api-desugaring-flavors)")
    val library by nullableValue<UnscopedExternalDependency>()
}

/**
 * The Maven coordinates of the desugaring library recorded in the AAR metadata of desugared libraries.
 */
val DesugaringSettings.desugarJdkLibsCoordinates: String
    get() = when (val library = library) {
        is UnscopedExternalMavenDependency -> library.coordinates
        // The library and its version are defaulted by the frontend, so both branches below are not reachable
        // for a normally processed module.
        is UnscopedCatalogDependency -> error("Catalog dependencies should be substituted earlier")
        null -> error("The desugaring library should have been defaulted by the frontend")
    }

class AndroidJavaResourcesPackagingSettings : SchemaNode() {
    @SchemaDoc("The set of excluded patterns. " +
            "Java resources matching any of these patterns do not get packaged in the APK.<br>" +
            "Example: '**/*.md', 'META-INF/LICENSE.txt', etc.")
    val excludes by value<List<TraceableString>>(default = emptyList())

    @SchemaDoc("The set of patterns for which matching java resources are merged. " +
            "For each java resource APK entry path matching one of these patterns, " +
            "all java resources with that path are concatenated and packaged as a single entry in the APK.<br>" +
            "Example: '**/*.properties', 'META-INF/NOTICE.md', etc.")
    val merges by value<List<TraceableString>>(default = emptyList())

    @SchemaDoc("The set of patterns for which the first occurrence is packaged in the APK. " +
            "For each java resource APK entry path matching one of these patterns, " +
            "only the first java resource found with that path gets packaged in the APK.<br>" +
            "Example: '**/*.version', 'META-INF/*.kotlin_module', etc.")
    val pickFirsts by value<List<TraceableString>>(default = emptyList())
}
/**
 * The namespace that will be used for the Android part of the module.
 *
 * Should be used only if there were no errors reported regarding the namespace.
 */
fun AndroidSettings.effectiveNamespace(module: AmperModule): String {
    // namespace already falls back to applicationId from the schema, which will always hit for 
    // android/app modules because it's required via diagnostics.
    return namespace 
        // Then, we fall back to using publishing settings if the module is published.
        // It seems like a reasonable good default when the user doesn't use Android resources but still want to
        // publish their KMP library. This provides better uniqueness guarantees for applications consuming multiple
        // libraries.
        ?: module.publishingSettings.toAndroidNamespace(module)
        // Finally, we fall back to a generated namespace simplify the restriction in case when the
        // Android library is used solely for sharing the code and is not intended to be published
        // or expose any Android resources.
        // The main purpose is to be unique for the module in the project and respect Android package name rules.
        ?: "org.jetbrains.ktc.mangled.p${module.userReadableName.hashCode().absoluteValue}"
}

private fun PublishingSettings.toAndroidNamespace(module: AmperModule): String? {
    // Publishing group should already satisfy the Java's package name rules
    // according to https://maven.apache.org/guides/mini/guide-naming-conventions.html.
    val publishingGroupId = group ?: return null
    val publishingArtifactId = effectiveArtifactId(module).sanitizeToJavaIdentifier()
    return "$publishingGroupId.$publishingArtifactId"
}

/**
 * Sanitizes artifact ID to follow Java identifier rules.
 *
 * According to https://maven.apache.org/guides/mini/guide-naming-conventions.html,
 * the identifiers should only consist of lowercase letters, digits, and hyphens.
 *
 * Java identifiers are not allowed to start with digits and can't contain hyphens.
 */
private fun String.sanitizeToJavaIdentifier(): String =
    replace("-", "_").let {
        if (!it[0].isJavaIdentifierStart()) "_$it" else it
    }