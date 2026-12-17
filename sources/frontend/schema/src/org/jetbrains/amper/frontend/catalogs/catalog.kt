/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.catalogs

import org.apache.maven.artifact.versioning.ComparableVersion
import org.jetbrains.amper.frontend.InMemoryVersionCatalog
import org.jetbrains.amper.frontend.VersionCatalog
import org.jetbrains.amper.frontend.api.BuiltinCatalogTrace
import org.jetbrains.amper.frontend.api.SchemaValueDelegate
import org.jetbrains.amper.frontend.api.TraceableString
import org.jetbrains.amper.frontend.api.TraceableVersion
import org.jetbrains.amper.frontend.api.TransformedValueTrace
import org.jetbrains.amper.frontend.schema.KotlinVersion
import org.jetbrains.amper.frontend.schema.Settings
import org.jetbrains.amper.frontend.types.generated.*
import org.jetbrains.amper.system.info.SystemInfo

internal fun Settings.builtInCatalog(): VersionCatalog = BuiltInCatalog(
    kotlinVersion = kotlin.versionDelegate.asTraceableVersion(),
    dataframeVersion = kotlin.dataframe.versionDelegate.asTraceableVersion().takeIf { kotlin.dataframe.enabled },
    serializationVersion = kotlin.serialization.versionDelegate.asTraceableVersion()
        .takeIf { kotlin.serialization.enabled },
    rpcVersion = kotlin.rpc.versionDelegate.asTraceableVersion().takeIf { kotlin.rpc.enabled },
    composeVersion = compose.versionDelegate.asTraceableVersion().takeIf { compose.enabled },
    ktorVersion = ktor.versionDelegate.asTraceableVersion().takeIf { ktor.enabled },
    springBootVersion = springBoot.versionDelegate.asTraceableVersion().takeIf { springBoot.enabled },
    composeHotReloadVersion = compose.experimental.hotReload.versionDelegate.asTraceableVersion(),
)

@JvmName("asTraceableKotlinVersion")
private fun SchemaValueDelegate<KotlinVersion>.asTraceableVersion() =
    TraceableVersion(value.notation, trace)

private fun SchemaValueDelegate<String>.asTraceableVersion(): TraceableVersion = TraceableVersion(value, trace)

private class BuiltInCatalog(
    kotlinVersion: TraceableVersion,
    dataframeVersion: TraceableVersion?,
    serializationVersion: TraceableVersion?,
    rpcVersion: TraceableVersion?,
    composeVersion: TraceableVersion?,
    ktorVersion: TraceableVersion?,
    springBootVersion: TraceableVersion?,
    composeHotReloadVersion: TraceableVersion,
    private val systemInfo: SystemInfo = SystemInfo.CurrentHost,
) : InMemoryVersionCatalog {

    override val entries: Map<String, TraceableString> = buildMap {
        // @formatter:off
        put("kotlin.test", library("org.jetbrains.kotlin:kotlin-test", kotlinVersion))
        put("kotlin.test.junit", library("org.jetbrains.kotlin:kotlin-test-junit", kotlinVersion))
        put("kotlin.test.junit5", library("org.jetbrains.kotlin:kotlin-test-junit5", kotlinVersion))
        put("kotlin.reflect", library("org.jetbrains.kotlin:kotlin-reflect", kotlinVersion))

        if (dataframeVersion != null) {
            put("kotlin.dataframe.json", library("org.jetbrains.kotlinx:dataframe-json", dataframeVersion))
            put("kotlin.dataframe.csv", library("org.jetbrains.kotlinx:dataframe-csv", dataframeVersion))
            put("kotlin.dataframe.excel", library("org.jetbrains.kotlinx:dataframe-excel", dataframeVersion))
            put("kotlin.dataframe.jdbc", library("org.jetbrains.kotlinx:dataframe-jdbc", dataframeVersion))
            put("kotlin.dataframe.arrow", library("org.jetbrains.kotlinx:dataframe-arrow", dataframeVersion))
            put("kotlin.dataframe.geo", library("org.jetbrains.kotlinx:dataframe-geo", dataframeVersion))
            put("kotlin.dataframe.openapi", library("org.jetbrains.kotlinx:dataframe-openapi", dataframeVersion))
            put("kotlin.dataframe.openapi-generator", library("org.jetbrains.kotlinx:dataframe-openapi-generator", dataframeVersion))
        }

        if (serializationVersion != null) {
            put("kotlin.serialization.core", library("org.jetbrains.kotlinx:kotlinx-serialization-core", serializationVersion))
            put("kotlin.serialization.cbor", library("org.jetbrains.kotlinx:kotlinx-serialization-cbor", serializationVersion))
            put("kotlin.serialization.hocon", library("org.jetbrains.kotlinx:kotlinx-serialization-hocon", serializationVersion))
            put("kotlin.serialization.json", library("org.jetbrains.kotlinx:kotlinx-serialization-json", serializationVersion))
            put("kotlin.serialization.json-io", library("org.jetbrains.kotlinx:kotlinx-serialization-json-io", serializationVersion))
            put("kotlin.serialization.json-okio", library("org.jetbrains.kotlinx:kotlinx-serialization-json-okio", serializationVersion))
            put("kotlin.serialization.properties", library("org.jetbrains.kotlinx:kotlinx-serialization-properties", serializationVersion))
            put("kotlin.serialization.protobuf", library("org.jetbrains.kotlinx:kotlinx-serialization-protobuf", serializationVersion))
        }

        if (rpcVersion != null) {
            put("kotlin.rpc.bom", library("org.jetbrains.kotlinx:kotlinx-rpc-bom", rpcVersion))
            put("kotlin.rpc.core", library("org.jetbrains.kotlinx:kotlinx-rpc-core", rpcVersion))
            put("kotlin.rpc.krpc.client", library("org.jetbrains.kotlinx:kotlinx-rpc-krpc-client", rpcVersion))
            put("kotlin.rpc.krpc.core", library("org.jetbrains.kotlinx:kotlinx-rpc-krpc-core", rpcVersion))
            put("kotlin.rpc.krpc.ktor.client", library("org.jetbrains.kotlinx:kotlinx-rpc-krpc-ktor-client", rpcVersion))
            put("kotlin.rpc.krpc.ktor.core", library("org.jetbrains.kotlinx:kotlinx-rpc-krpc-ktor-core", rpcVersion))
            put("kotlin.rpc.krpc.ktor.server", library("org.jetbrains.kotlinx:kotlinx-rpc-krpc-ktor-server", rpcVersion))
            put("kotlin.rpc.krpc.serialization.cbor", library("org.jetbrains.kotlinx:kotlinx-rpc-krpc-serialization-cbor", rpcVersion))
            put("kotlin.rpc.krpc.serialization.core", library("org.jetbrains.kotlinx:kotlinx-rpc-krpc-serialization-core", rpcVersion))
            put("kotlin.rpc.krpc.serialization.json", library("org.jetbrains.kotlinx:kotlinx-rpc-krpc-serialization-json", rpcVersion))
            put("kotlin.rpc.krpc.serialization.protobuf", library("org.jetbrains.kotlinx:kotlinx-rpc-krpc-serialization-protobuf", rpcVersion))
            put("kotlin.rpc.krpc.server", library("org.jetbrains.kotlinx:kotlinx-rpc-krpc-server", rpcVersion))
        }

        // Add compose.
        if (composeVersion != null) {
            put("compose.animation", library("org.jetbrains.compose.animation:animation", composeVersion))
            put("compose.animationGraphics", library("org.jetbrains.compose.animation:animation-graphics", composeVersion))
            put("compose.components.resources", library("org.jetbrains.compose.components:components-resources", composeVersion))
            put("compose.desktop.common", library("org.jetbrains.compose.desktop:desktop", composeVersion))
            put("compose.desktop.components.animatedImage", library("org.jetbrains.compose.components:components-animatedimage", composeVersion))
            put("compose.desktop.components.splitPane", library("org.jetbrains.compose.components:components-splitpane", composeVersion))
            put("compose.desktop.currentOs", library("org.jetbrains.compose.desktop:desktop-jvm-${systemInfo.familyArch}", composeVersion))
            put("compose.desktop.linux_arm64", library("org.jetbrains.compose.desktop:desktop-jvm-linux-arm64", composeVersion))
            put("compose.desktop.linux_x64", library("org.jetbrains.compose.desktop:desktop-jvm-linux-x64", composeVersion))
            put("compose.desktop.macos_arm64", library("org.jetbrains.compose.desktop:desktop-jvm-macos-arm64", composeVersion))
            put("compose.desktop.macos_x64", library("org.jetbrains.compose.desktop:desktop-jvm-macos-x64", composeVersion))
            put("compose.desktop.uiTestJUnit4", library("org.jetbrains.compose.ui:ui-test-junit4", composeVersion))
            put("compose.desktop.windows_x64", library("org.jetbrains.compose.desktop:desktop-jvm-windows-x64", composeVersion))
            put("compose.foundation", library("org.jetbrains.compose.foundation:foundation", composeVersion))
            put("compose.html.core", library("org.jetbrains.compose.html:html-core", composeVersion))
            put("compose.html.svg", library("org.jetbrains.compose.html:html-svg", composeVersion))
            put("compose.html.testUtils", library("org.jetbrains.compose.html:html-test-utils", composeVersion))
            put("compose.material", library("org.jetbrains.compose.material:material", composeVersion))
            put("compose.material3", library("org.jetbrains.compose.material3:material3", composeMaterial3VersionForCMPVersion(composeVersion)))
            // material icons is no longer
            if (ComparableVersion(composeVersion.value) < ComparableVersion("1.8.0")) {
                put("compose.materialIconsCore", library("org.jetbrains.compose.material:material-icons-core", composeVersion))
                put("compose.materialIconsExtended", library("org.jetbrains.compose.material:material-icons-extended", composeVersion))
            }
            put("compose.preview", library("org.jetbrains.compose.ui:ui-tooling-preview", composeVersion))
            put("compose.preview", library("org.jetbrains.compose.ui:ui-tooling-preview", composeVersion))
            put("compose.runtime", library("org.jetbrains.compose.runtime:runtime", composeVersion))
            put("compose.runtimeSaveable", library("org.jetbrains.compose.runtime:runtime-saveable", composeVersion))
            put("compose.ui", library("org.jetbrains.compose.ui:ui", composeVersion))
            put("compose.uiBackHandler", library("org.jetbrains.compose.ui:ui-backhandler", composeVersion))
            put("compose.uiTest", library("org.jetbrains.compose.ui:ui-test", composeVersion))
            put("compose.uiTooling", library("org.jetbrains.compose.ui:ui-tooling", composeVersion))

            put("compose.hotReload.runtimeApi", library("org.jetbrains.compose.hot-reload:hot-reload-runtime-api", composeHotReloadVersion))
        }

        // add ktor
        if (ktorVersion != null && ComparableVersion(ktorVersion.value) >= ComparableVersion("3.0.0")) {
            putKtorLibraries(ktorVersion)
        }

        // Spring Boot dependencies
        if (springBootVersion != null) {
            put("spring.boot", library("org.springframework.boot:spring-boot", springBootVersion))
            put("spring.boot.actuator", library("org.springframework.boot:spring-boot-actuator", springBootVersion))
            put("spring.boot.actuator.autoconfigure", library("org.springframework.boot:spring-boot-actuator-autoconfigure", springBootVersion))
            put("spring.boot.autoconfigure", library("org.springframework.boot:spring-boot-autoconfigure", springBootVersion))
            put("spring.boot.autoconfigure.processor", library("org.springframework.boot:spring-boot-autoconfigure-processor", springBootVersion))
            put("spring.boot.buildpack.platform", library("org.springframework.boot:spring-boot-buildpack-platform", springBootVersion))
            put("spring.boot.configuration.metadata", library("org.springframework.boot:spring-boot-configuration-metadata", springBootVersion))
            put("spring.boot.configuration.processor", library("org.springframework.boot:spring-boot-configuration-processor", springBootVersion))
            put("spring.boot.devtools", library("org.springframework.boot:spring-boot-devtools", springBootVersion))
            put("spring.boot.docker.compose", library("org.springframework.boot:spring-boot-docker-compose", springBootVersion))
            put("spring.boot.jarmode.tools", library("org.springframework.boot:spring-boot-jarmode-tools", springBootVersion))
            put("spring.boot.loader", library("org.springframework.boot:spring-boot-loader", springBootVersion))
            put("spring.boot.loader.classic", library("org.springframework.boot:spring-boot-loader-classic", springBootVersion))
            put("spring.boot.loader.tools", library("org.springframework.boot:spring-boot-loader-tools", springBootVersion))
            put("spring.boot.properties.migrator", library("org.springframework.boot:spring-boot-properties-migrator", springBootVersion))
            put("spring.boot.starter", library("org.springframework.boot:spring-boot-starter", springBootVersion))
            put("spring.boot.starter.activemq", library("org.springframework.boot:spring-boot-starter-activemq", springBootVersion))
            put("spring.boot.starter.actuator", library("org.springframework.boot:spring-boot-starter-actuator", springBootVersion))
            put("spring.boot.starter.amqp", library("org.springframework.boot:spring-boot-starter-amqp", springBootVersion))
            put("spring.boot.starter.aop", library("org.springframework.boot:spring-boot-starter-aop", springBootVersion))
            put("spring.boot.starter.artemis", library("org.springframework.boot:spring-boot-starter-artemis", springBootVersion))
            put("spring.boot.starter.batch", library("org.springframework.boot:spring-boot-starter-batch", springBootVersion))
            put("spring.boot.starter.cache", library("org.springframework.boot:spring-boot-starter-cache", springBootVersion))
            put("spring.boot.starter.data.cassandra", library("org.springframework.boot:spring-boot-starter-data-cassandra", springBootVersion))
            put("spring.boot.starter.data.cassandra.reactive", library("org.springframework.boot:spring-boot-starter-data-cassandra-reactive", springBootVersion))
            put("spring.boot.starter.data.couchbase", library("org.springframework.boot:spring-boot-starter-data-couchbase", springBootVersion))
            put("spring.boot.starter.data.couchbase.reactive", library("org.springframework.boot:spring-boot-starter-data-couchbase-reactive", springBootVersion))
            put("spring.boot.starter.data.elasticsearch", library("org.springframework.boot:spring-boot-starter-data-elasticsearch", springBootVersion))
            put("spring.boot.starter.data.jdbc", library("org.springframework.boot:spring-boot-starter-data-jdbc", springBootVersion))
            put("spring.boot.starter.data.jpa", library("org.springframework.boot:spring-boot-starter-data-jpa", springBootVersion))
            put("spring.boot.starter.data.ldap", library("org.springframework.boot:spring-boot-starter-data-ldap", springBootVersion))
            put("spring.boot.starter.data.mongodb", library("org.springframework.boot:spring-boot-starter-data-mongodb", springBootVersion))
            put("spring.boot.starter.data.mongodb.reactive", library("org.springframework.boot:spring-boot-starter-data-mongodb-reactive", springBootVersion))
            put("spring.boot.starter.data.neo4j", library("org.springframework.boot:spring-boot-starter-data-neo4j", springBootVersion))
            put("spring.boot.starter.data.r2dbc", library("org.springframework.boot:spring-boot-starter-data-r2dbc", springBootVersion))
            put("spring.boot.starter.data.redis", library("org.springframework.boot:spring-boot-starter-data-redis", springBootVersion))
            put("spring.boot.starter.data.redis.reactive", library("org.springframework.boot:spring-boot-starter-data-redis-reactive", springBootVersion))
            put("spring.boot.starter.data.rest", library("org.springframework.boot:spring-boot-starter-data-rest", springBootVersion))
            put("spring.boot.starter.freemarker", library("org.springframework.boot:spring-boot-starter-freemarker", springBootVersion))
            put("spring.boot.starter.graphql", library("org.springframework.boot:spring-boot-starter-graphql", springBootVersion))
            put("spring.boot.starter.groovy.templates", library("org.springframework.boot:spring-boot-starter-groovy-templates", springBootVersion))
            put("spring.boot.starter.hateoas", library("org.springframework.boot:spring-boot-starter-hateoas", springBootVersion))
            put("spring.boot.starter.integration", library("org.springframework.boot:spring-boot-starter-integration", springBootVersion))
            put("spring.boot.starter.jdbc", library("org.springframework.boot:spring-boot-starter-jdbc", springBootVersion))
            put("spring.boot.starter.jersey", library("org.springframework.boot:spring-boot-starter-jersey", springBootVersion))
            put("spring.boot.starter.jetty", library("org.springframework.boot:spring-boot-starter-jetty", springBootVersion))
            put("spring.boot.starter.jooq", library("org.springframework.boot:spring-boot-starter-jooq", springBootVersion))
            put("spring.boot.starter.json", library("org.springframework.boot:spring-boot-starter-json", springBootVersion))
            put("spring.boot.starter.log4j2", library("org.springframework.boot:spring-boot-starter-log4j2", springBootVersion))
            put("spring.boot.starter.logging", library("org.springframework.boot:spring-boot-starter-logging", springBootVersion))
            put("spring.boot.starter.mail", library("org.springframework.boot:spring-boot-starter-mail", springBootVersion))
            put("spring.boot.starter.mustache", library("org.springframework.boot:spring-boot-starter-mustache", springBootVersion))
            put("spring.boot.starter.oauth2.authorization.server", library("org.springframework.boot:spring-boot-starter-oauth2-authorization-server", springBootVersion))
            put("spring.boot.starter.oauth2.client", library("org.springframework.boot:spring-boot-starter-oauth2-client", springBootVersion))
            put("spring.boot.starter.oauth2.resource.server", library("org.springframework.boot:spring-boot-starter-oauth2-resource-server", springBootVersion))
            put("spring.boot.starter.pulsar", library("org.springframework.boot:spring-boot-starter-pulsar", springBootVersion))
            put("spring.boot.starter.pulsar.reactive", library("org.springframework.boot:spring-boot-starter-pulsar-reactive", springBootVersion))
            put("spring.boot.starter.quartz", library("org.springframework.boot:spring-boot-starter-quartz", springBootVersion))
            put("spring.boot.starter.reactor.netty", library("org.springframework.boot:spring-boot-starter-reactor-netty", springBootVersion))
            put("spring.boot.starter.rsocket", library("org.springframework.boot:spring-boot-starter-rsocket", springBootVersion))
            put("spring.boot.starter.security", library("org.springframework.boot:spring-boot-starter-security", springBootVersion))
            put("spring.boot.starter.test", library("org.springframework.boot:spring-boot-starter-test", springBootVersion))
            put("spring.boot.starter.test.data.jpa", library("org.springframework.boot:spring-boot-starter-data-jpa-test", springBootVersion))
            put("spring.boot.starter.test.jdbc", library("org.springframework.boot:spring-boot-starter-jdbc-test", springBootVersion))
            put("spring.boot.starter.test.restclient", library("org.springframework.boot:spring-boot-starter-restclient-test", springBootVersion))
            put("spring.boot.starter.test.webmvc", library("org.springframework.boot:spring-boot-starter-webmvc-test", springBootVersion))
            put("spring.boot.starter.thymeleaf", library("org.springframework.boot:spring-boot-starter-thymeleaf", springBootVersion))
            put("spring.boot.starter.tomcat", library("org.springframework.boot:spring-boot-starter-tomcat", springBootVersion))
            put("spring.boot.starter.undertow", library("org.springframework.boot:spring-boot-starter-undertow", springBootVersion))
            put("spring.boot.starter.validation", library("org.springframework.boot:spring-boot-starter-validation", springBootVersion))
            put("spring.boot.starter.web", library("org.springframework.boot:spring-boot-starter-web", springBootVersion))
            put("spring.boot.starter.web.services", library("org.springframework.boot:spring-boot-starter-web-services", springBootVersion))
            put("spring.boot.starter.webflux", library("org.springframework.boot:spring-boot-starter-webflux", springBootVersion))
            put("spring.boot.starter.webmvc", library("org.springframework.boot:spring-boot-starter-webmvc", springBootVersion))
            put("spring.boot.starter.websocket", library("org.springframework.boot:spring-boot-starter-websocket", springBootVersion))
            put("spring.boot.test", library("org.springframework.boot:spring-boot-test", springBootVersion))
            put("spring.boot.test.autoconfigure", library("org.springframework.boot:spring-boot-test-autoconfigure", springBootVersion))
            put("spring.boot.testcontainers", library("org.springframework.boot:spring-boot-testcontainers", springBootVersion))
        }
        // @formatter:on
    }
}

context(catalog: VersionCatalog)
internal fun library(groupAndModule: String, version: TraceableVersion): TraceableString =
    TraceableString(
        value = "$groupAndModule:${version.value}",
        trace = BuiltinCatalogTrace(catalog, version = version),
    )

/**
 * Gets the Compose Material3 version corresponding to a given Compose version.
 *
 * The Compose Material3 version was temporarily not aligned with Compose between 1.9.0 (inclusive) and 1.13.0
 * (exclusive). During that period, Material itself (by Google) wasn't stable, so the Compose Material3 library wasn't
 * published with stable versions, by choice of JetBrains. This means it wasn't using the same versioning as CMP.
 *
 * This is defined the same way the Compose Gradle plugin defines the `compose.material3` alias.
 */
private fun composeMaterial3VersionForCMPVersion(composeVersion: TraceableVersion): TraceableVersion {
    val comparableComposeVersion = ComparableVersion(composeVersion.value)
    return when {
        // Since Compose Multiplatform 1.13.0, the material3 version is aligned again with the Compose version, because
        // Google released a stable version of Material3 itself (1.5.0).
        comparableComposeVersion >= ComparableVersion("1.13.0-beta01") -> alignedWithComposeVersion(composeVersion)
        // Alpha versions were always aligned because the issue about the stability doesn't apply (it was always OK to
        // have alpha versions of Material, because we're not falsely advertising it as stable)
        "alpha" in composeVersion.value -> alignedWithComposeVersion(composeVersion)
        // https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.12.0
        // https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.12.1
        // https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.12.2
        comparableComposeVersion >= ComparableVersion("1.12.0") -> derivedFromComposeVersion("1.12.0-alpha03", composeVersion)
        // https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.11.0
        // https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.11.1
        comparableComposeVersion >= ComparableVersion("1.11.0") -> derivedFromComposeVersion("1.11.0-alpha07", composeVersion)
        // https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.10.0-beta02
        // https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.10.0-rc01
        // https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.10.0-rc02
        // https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.10.0
        // https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.10.1
        // https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.10.2
        // https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.10.3
        comparableComposeVersion >= ComparableVersion("1.10.0-beta02") -> derivedFromComposeVersion("1.10.0-alpha05", composeVersion)
        // https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.10.0-beta01
        composeVersion.value == "1.10.0-beta01" -> derivedFromComposeVersion("1.10.0-alpha04", composeVersion)
        // https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.9.3
        composeVersion.value == "1.9.3" -> derivedFromComposeVersion("1.9.0", composeVersion)
        // https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.9.2
        composeVersion.value == "1.9.2" -> derivedFromComposeVersion("1.9.0", composeVersion)
        // https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.9.1
        composeVersion.value == "1.9.1" -> derivedFromComposeVersion("1.9.0", composeVersion)
        // https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.9.0
        composeVersion.value == "1.9.0" -> derivedFromComposeVersion("1.8.2", composeVersion)
        // Before Compose Multiplatform 1.9.0, the material3 version was aligned with the Compose version.
        // Starting from 1.9.0, the material3 version was decoupled, and only stable versions (at the time of
        // publication) were used.
        // See https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.9.0
        else -> alignedWithComposeVersion(composeVersion)
    }
}

private fun alignedWithComposeVersion(composeVersion: TraceableVersion): TraceableVersion = TraceableVersion(
    value = composeVersion.value,
    trace = TransformedValueTrace("aligned with Compose version", composeVersion),
)

private fun derivedFromComposeVersion(material3Version: String, composeVersion: TraceableVersion): TraceableVersion =
    TraceableVersion(
        value = material3Version,
        trace = TransformedValueTrace("derived from Compose version based on CMP release info", composeVersion),
    )
