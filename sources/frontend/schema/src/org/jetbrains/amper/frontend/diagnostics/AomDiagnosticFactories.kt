/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.diagnostics

val AomModelDiagnosticFactories: List<AomModelDiagnosticFactory> = listOf(
    JvmReleaseLowerThanDependencies,
    LocalSwiftPackageOutsideProjectFactory,
    ModuleDependencyLoopFactory,
    PublishingSettingsMissingInDependencies,
    ComposeHotReloadVersionConflictFactory,
)

val AomSingleModuleDiagnosticFactories: List<AomSingleModuleDiagnosticFactory> = listOf(
    AndroidApplicationIdMissingFactory,
    AndroidSettingsCannotBeNullFactory,
    AndroidVersionShouldBeAtLeastMinSdkFactory,
    ApplePlatformsKotlinSupportFactory,
    ComposeVersionWithDisabledCompose,
    JavaIncrementalCompilationRequiresJava21Factory,
    JdkDistributionRequiresLicenseFactory,
    KotlinIncrementalCompilationMayBehaveIncorrectlyFactory,
    KotlinVersionDoesNotSupportJvmTargetFactory,
    KtorOpenApiSupportDiagnosticFactory,
    KtorOpenApiWithDisabledKtorFactory,
    LocalSwiftPackageInRemotePublicationFactory,
    SerializationVersionWithDisabledSerialization,
    SigningEnabledWithoutPropertiesFileFactory,
    KeystorePropertiesDoesNotContainKeyFactory,
    KlibsIoNotificationCheckingFactory,
    MandatoryFieldInPropertiesFileMustBePresentFactory,
    MavenCentralRequirementsCheckingFactory,
    KeystoreMustExistFactory,
    ModuleDependencyDoesntHaveNeededPlatformsFactory,
    SwiftPMDependencyInNonApplePlatformFactory,
)
