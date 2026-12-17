/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.frontend.catalogs

import org.apache.maven.artifact.versioning.ComparableVersion
import org.jetbrains.amper.frontend.VersionCatalog
import org.jetbrains.amper.frontend.api.TraceableString
import org.jetbrains.amper.frontend.api.TraceableVersion

/**
 * Adds the built-in Ktor catalog entries.
 *
 * New entries are appended to the generated region by `./kotlin do updateKtorCatalog` when new Ktor versions are
 * released. Existing entries can be edited or removed manually, they are never regenerated.
 */
context(catalog: VersionCatalog)
internal fun MutableMap<String, TraceableString>.putKtorLibraries(ktorVersion: TraceableVersion) {
    // @formatter:off
    // BEGIN GENERATED KTOR CATALOG
    put("ktor.callId", library("io.ktor:ktor-call-id", ktorVersion))
    put("ktor.client.android", library("io.ktor:ktor-client-android", ktorVersion))
    put("ktor.client.apache", library("io.ktor:ktor-client-apache", ktorVersion))
    put("ktor.client.apache5", library("io.ktor:ktor-client-apache5", ktorVersion))
    put("ktor.client.auth", library("io.ktor:ktor-client-auth", ktorVersion))
    put("ktor.client.bomRemover", library("io.ktor:ktor-client-bom-remover", ktorVersion))
    put("ktor.client.callId", library("io.ktor:ktor-client-call-id", ktorVersion))
    put("ktor.client.cio", library("io.ktor:ktor-client-cio", ktorVersion))
    put("ktor.client.contentNegotiation", library("io.ktor:ktor-client-content-negotiation", ktorVersion))
    put("ktor.client.core", library("io.ktor:ktor-client-core", ktorVersion))
    put("ktor.client.curl", library("io.ktor:ktor-client-curl", ktorVersion))
    put("ktor.client.darwin", library("io.ktor:ktor-client-darwin", ktorVersion))
    put("ktor.client.darwin.legacy", library("io.ktor:ktor-client-darwin-legacy", ktorVersion))
    put("ktor.client.encoding", library("io.ktor:ktor-client-encoding", ktorVersion))
    put("ktor.client.gson", library("io.ktor:ktor-client-gson", ktorVersion))
    put("ktor.client.ios", library("io.ktor:ktor-client-ios", ktorVersion))
    put("ktor.client.jackson", library("io.ktor:ktor-client-jackson", ktorVersion))
    put("ktor.client.java", library("io.ktor:ktor-client-java", ktorVersion))
    put("ktor.client.jetty", library("io.ktor:ktor-client-jetty-jakarta", ktorVersion))
    put("ktor.client.jetty.legacy", library("io.ktor:ktor-client-jetty", ktorVersion))
    put("ktor.client.js", library("io.ktor:ktor-client-js", ktorVersion))
    put("ktor.client.json", library("io.ktor:ktor-client-json", ktorVersion))
    put("ktor.client.logging", library("io.ktor:ktor-client-logging", ktorVersion))
    put("ktor.client.mock", library("io.ktor:ktor-client-mock", ktorVersion))
    put("ktor.client.okhttp", library("io.ktor:ktor-client-okhttp", ktorVersion))
    put("ktor.client.resources", library("io.ktor:ktor-client-resources", ktorVersion))
    put("ktor.client.serialization", library("io.ktor:ktor-client-serialization", ktorVersion))
    put("ktor.client.websockets", library("io.ktor:ktor-client-websockets", ktorVersion))
    put("ktor.client.winhttp", library("io.ktor:ktor-client-winhttp", ktorVersion))
    put("ktor.network", library("io.ktor:ktor-network", ktorVersion))
    put("ktor.network.tls", library("io.ktor:ktor-network-tls", ktorVersion))
    put("ktor.network.tls.certificates", library("io.ktor:ktor-network-tls-certificates", ktorVersion))
    put("ktor.serialization", library("io.ktor:ktor-serialization", ktorVersion))
    put("ktor.serialization.gson", library("io.ktor:ktor-serialization-gson", ktorVersion))
    put("ktor.serialization.jackson", library("io.ktor:ktor-serialization-jackson", ktorVersion))
    put("ktor.serialization.kotlinx", library("io.ktor:ktor-serialization-kotlinx", ktorVersion))
    put("ktor.serialization.kotlinx.cbor", library("io.ktor:ktor-serialization-kotlinx-cbor", ktorVersion))
    put("ktor.serialization.kotlinx.json", library("io.ktor:ktor-serialization-kotlinx-json", ktorVersion))
    put("ktor.serialization.kotlinx.protobuf", library("io.ktor:ktor-serialization-kotlinx-protobuf", ktorVersion))
    put("ktor.serialization.kotlinx.xml", library("io.ktor:ktor-serialization-kotlinx-xml", ktorVersion))
    put("ktor.server.auth", library("io.ktor:ktor-server-auth", ktorVersion))
    put("ktor.server.auth.jwt", library("io.ktor:ktor-server-auth-jwt", ktorVersion))
    put("ktor.server.auth.ldap", library("io.ktor:ktor-server-auth-ldap", ktorVersion))
    put("ktor.server.autoHeadResponse", library("io.ktor:ktor-server-auto-head-response", ktorVersion))
    put("ktor.server.bodyLimit", library("io.ktor:ktor-server-body-limit", ktorVersion))
    put("ktor.server.cachingHeaders", library("io.ktor:ktor-server-caching-headers", ktorVersion))
    put("ktor.server.callId", library("io.ktor:ktor-server-call-id", ktorVersion))
    put("ktor.server.callLogging", library("io.ktor:ktor-server-call-logging", ktorVersion))
    put("ktor.server.cio", library("io.ktor:ktor-server-cio", ktorVersion))
    put("ktor.server.compression", library("io.ktor:ktor-server-compression", ktorVersion))
    put("ktor.server.conditionalHeaders", library("io.ktor:ktor-server-conditional-headers", ktorVersion))
    put("ktor.server.config.yaml", library("io.ktor:ktor-server-config-yaml", ktorVersion))
    put("ktor.server.contentNegotiation", library("io.ktor:ktor-server-content-negotiation", ktorVersion))
    put("ktor.server.core", library("io.ktor:ktor-server-core", ktorVersion))
    put("ktor.server.cors", library("io.ktor:ktor-server-cors", ktorVersion))
    put("ktor.server.csrf", library("io.ktor:ktor-server-csrf", ktorVersion))
    put("ktor.server.dataConversion", library("io.ktor:ktor-server-data-conversion", ktorVersion))
    put("ktor.server.defaultHeaders", library("io.ktor:ktor-server-default-headers", ktorVersion))
    put("ktor.server.doubleReceive", library("io.ktor:ktor-server-double-receive", ktorVersion))
    put("ktor.server.forwardedHeader", library("io.ktor:ktor-server-forwarded-header", ktorVersion))
    put("ktor.server.freemarker", library("io.ktor:ktor-server-freemarker", ktorVersion))
    put("ktor.server.hsts", library("io.ktor:ktor-server-hsts", ktorVersion))
    put("ktor.server.htmlBuilder", library("io.ktor:ktor-server-html-builder", ktorVersion))
    put("ktor.server.httpRedirect", library("io.ktor:ktor-server-http-redirect", ktorVersion))
    put("ktor.server.i18n", library("io.ktor:ktor-server-i18n", ktorVersion))
    put("ktor.server.jetty", library("io.ktor:ktor-server-jetty-jakarta", ktorVersion))
    put("ktor.server.jetty.legacy", library("io.ktor:ktor-server-jetty", ktorVersion))
    put("ktor.server.jte", library("io.ktor:ktor-server-jte", ktorVersion))
    put("ktor.server.methodOverride", library("io.ktor:ktor-server-method-override", ktorVersion))
    put("ktor.server.metrics", library("io.ktor:ktor-server-metrics", ktorVersion))
    put("ktor.server.metrics.micrometer", library("io.ktor:ktor-server-metrics-micrometer", ktorVersion))
    put("ktor.server.mustache", library("io.ktor:ktor-server-mustache", ktorVersion))
    put("ktor.server.netty", library("io.ktor:ktor-server-netty", ktorVersion))
    put("ktor.server.openapi", library("io.ktor:ktor-server-openapi", ktorVersion))
    put("ktor.server.partialContent", library("io.ktor:ktor-server-partial-content", ktorVersion))
    put("ktor.server.pebble", library("io.ktor:ktor-server-pebble", ktorVersion))
    put("ktor.server.rateLimit", library("io.ktor:ktor-server-rate-limit", ktorVersion))
    put("ktor.server.requestValidation", library("io.ktor:ktor-server-request-validation", ktorVersion))
    put("ktor.server.resources", library("io.ktor:ktor-server-resources", ktorVersion))
    put("ktor.server.servlet", library("io.ktor:ktor-server-servlet-jakarta", ktorVersion))
    put("ktor.server.servlet.legacy", library("io.ktor:ktor-server-servlet", ktorVersion))
    put("ktor.server.sessions", library("io.ktor:ktor-server-sessions", ktorVersion))
    put("ktor.server.sse", library("io.ktor:ktor-server-sse", ktorVersion))
    put("ktor.server.statusPages", library("io.ktor:ktor-server-status-pages", ktorVersion))
    put("ktor.server.swagger", library("io.ktor:ktor-server-swagger", ktorVersion))
    put("ktor.server.testHost", library("io.ktor:ktor-server-test-host", ktorVersion))
    put("ktor.server.thymeleaf", library("io.ktor:ktor-server-thymeleaf", ktorVersion))
    put("ktor.server.tomcat", library("io.ktor:ktor-server-tomcat-jakarta", ktorVersion))
    put("ktor.server.tomcat.legacy", library("io.ktor:ktor-server-tomcat", ktorVersion))
    put("ktor.server.velocity", library("io.ktor:ktor-server-velocity", ktorVersion))
    put("ktor.server.webjars", library("io.ktor:ktor-server-webjars", ktorVersion))
    put("ktor.server.websockets", library("io.ktor:ktor-server-websockets", ktorVersion))
    put("ktor.testDispatcher", library("io.ktor:ktor-test-dispatcher", ktorVersion))
    put("ktor.websockets", library("io.ktor:ktor-websockets", ktorVersion))
    put("ktor.websockets.serialization", library("io.ktor:ktor-websocket-serialization", ktorVersion))
    if (ComparableVersion(ktorVersion.value) >= ComparableVersion("3.2.0")) {
        put("ktor.htmx", library("io.ktor:ktor-htmx", ktorVersion))
        put("ktor.htmx.html", library("io.ktor:ktor-htmx-html", ktorVersion))
        put("ktor.server.di", library("io.ktor:ktor-server-di", ktorVersion))
        put("ktor.server.htmx", library("io.ktor:ktor-server-htmx", ktorVersion))
    }
    if (ComparableVersion(ktorVersion.value) >= ComparableVersion("3.3.0")) {
        put("ktor.client.webrtc", library("io.ktor:ktor-client-webrtc", ktorVersion))
    }
    if (ComparableVersion(ktorVersion.value) >= ComparableVersion("3.4.0")) {
        put("ktor.encodingZstd", library("io.ktor:ktor-encoding-zstd", ktorVersion))
        put("ktor.openapiSchema", library("io.ktor:ktor-openapi-schema", ktorVersion))
        put("ktor.openapiSchema.reflect", library("io.ktor:ktor-openapi-schema-reflect", ktorVersion))
        put("ktor.serialization.jackson3", library("io.ktor:ktor-serialization-jackson3", ktorVersion))
        put("ktor.server.auth.apiKey", library("io.ktor:ktor-server-auth-api-key", ktorVersion))
        put("ktor.server.compression.zstd", library("io.ktor:ktor-server-compression-zstd", ktorVersion))
        put("ktor.server.routingOpenapi", library("io.ktor:ktor-server-routing-openapi", ktorVersion))
    }
    if (ComparableVersion(ktorVersion.value) >= ComparableVersion("3.5.0")) {
        put("ktor.compilerPlugin", library("io.ktor:ktor-compiler-plugin", ktorVersion))
    }
    if (ComparableVersion(ktorVersion.value) >= ComparableVersion("3.6.0")) {
        put("ktor.client.engineDefaults", library("io.ktor:ktor-client-engine-defaults", ktorVersion))
        put("ktor.server.auth.oidc", library("io.ktor:ktor-server-auth-oidc", ktorVersion))
    }
    // END GENERATED KTOR CATALOG
    // @formatter:on
}
