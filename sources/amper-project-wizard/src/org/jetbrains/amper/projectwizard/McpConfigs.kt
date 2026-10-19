/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.projectwizard

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.jetbrains.amper.agentdetection.Agent
import org.jetbrains.amper.system.info.OsFamily
import org.jetbrains.amper.system.info.SystemInfo

private sealed interface McpServer {
    val name: String

    data class Stdio(override val name: String, val command: String, val args: List<String>) : McpServer
    data class Remote(override val name: String, val url: String) : McpServer
}

/**
 * The hot-reload server is launched through the Kotlin CLI wrapper. Windows has no executable `kotlin` script, only
 * `kotlin.bat`, which MCP clients can't spawn directly, so it's run through `cmd`.
 */
private fun composeHotReloadServer(windows: Boolean) = if (windows) {
    McpServer.Stdio("compose-hot-reload", command = "cmd", args = ["/c", "kotlin.bat", "compose-hot-reload-mcp-server"])
} else {
    McpServer.Stdio("compose-hot-reload", command = "./kotlin", args = ["compose-hot-reload-mcp-server"])
}

private val mcpFilePaths = mapOf(
    Agent.ClaudeCode to ".mcp.json",
    Agent.Codex to ".codex/config.toml",
    Agent.Antigravity to ".agents/mcp_config.json",
    Agent.Junie to ".junie/mcp/mcp.json",
    Agent.Pi to ".pi/mcp.json",
    Agent.OpenCode to ".opencode/opencode.json",
)

internal val Agent.mcpFilePath: String? get() = mcpFilePaths[this]

/**
 * The AI agents that can be configured in a new project, in the order they are offered to the user.
 * [Agent.Other] stands for agents that don't support an MCP configuration file: it only affects AGENTS.md generation.
 */
val supportedAiAgents: List<Agent> = mcpFilePaths.keys.toList() + Agent.Other

private val KlibsServer = McpServer.Remote("klibs", url = "https://api.klibs.io/mcp")

/**
 * Generates MCP config file contents for the [agents] that were requested.
 *
 * @param hasJvmComposeApp whether the generated project has a JVM Compose app to hot-reload
 * @param windows whether the configs are generated for Windows, where the hot-reload server is launched via `kotlin.bat`
 *
 * [Agent.ClaudeCode], [Agent.Junie], and [Agent.Pi] all share the same JSON schema and receive identical
 * content. The root `.mcp.json` is only written when [Agent.ClaudeCode] is selected; the other two write to
 * their own paths regardless of whether Claude is also selected.
 *
 * We don't use symlinks here because Windows requires a privileged process to create them. To clone the git repo with
 * symlinks git also must be set up with `git config core.symlinks true` which is disabled by default.
 *
 */
fun generateMcpConfigFiles(
    agents: Set<Agent>,
    hasJvmComposeApp: Boolean,
    windows: Boolean = SystemInfo.CurrentHost.family == OsFamily.Windows,
): Map<String, String> {
    if (agents.isEmpty()) return emptyMap()
    val servers = buildList {
        if (hasJvmComposeApp) add(composeHotReloadServer(windows))
        add(KlibsServer)
    }
    val sharedConfig by lazy { servers.claudeConfig() }
    return buildMap {
        for (agent in agents) {
            val path = agent.mcpFilePath ?: continue
            val content = when (agent) {
                Agent.ClaudeCode, Agent.Junie, Agent.Pi -> sharedConfig
                Agent.Codex -> servers.codexConfig()
                Agent.Antigravity -> servers.antigravityConfig()
                Agent.OpenCode -> servers.openCodeConfig()
                else -> error("$agent does not support MCP configuration files")
            }
            put(path, content)
        }
    }
}

/**
 * The `.gitignore` entries for the MCP config files that [generateMcpConfigFiles] writes for the given [agents].
 */
fun mcpConfigGitIgnoreEntries(agents: Set<Agent>): List<String> = agents.mapNotNull { agent ->
    agent.mcpFilePath?.let { "/$it" }
}.distinct()

private fun List<McpServer>.claudeConfig(): String = jsonServers("mcpServers") { server ->
    when (server) {
        is McpServer.Stdio -> {
            put("command", server.command)
            putJsonArray("args") { server.args.forEach { add(it) } }
        }
        is McpServer.Remote -> {
            put("type", "http")
            put("url", server.url)
        }
    }
}

// Antigravity expects `serverUrl` for remote servers; `url` and `httpUrl` are not supported.
private fun List<McpServer>.antigravityConfig(): String = jsonServers("mcpServers") { server ->
    when (server) {
        is McpServer.Stdio -> {
            put("command", server.command)
            putJsonArray("args") { server.args.forEach { add(it) } }
        }
        is McpServer.Remote -> put("serverUrl", server.url)
    }
}

private fun List<McpServer>.openCodeConfig(): String =
    jsonServers("mcp", schema = "https://opencode.ai/config.json") { server ->
        when (server) {
            is McpServer.Stdio -> {
                put("type", "local")
                putJsonArray("command") { add(server.command); server.args.forEach { add(it) } }
                put("enabled", true)
            }
            is McpServer.Remote -> {
                put("type", "remote")
                put("url", server.url)
                put("enabled", true)
            }
        }
    }

private fun List<McpServer>.codexConfig(): String = joinToString("\n") { server ->
    when (server) {
        is McpServer.Stdio -> """
            [mcp_servers.${server.name}]
            command = ${server.command.quoted()}
            args = [${server.args.joinToString(", ") { it.quoted() }}]
        """.trimIndent()
        is McpServer.Remote -> """
            [mcp_servers.${server.name}]
            url = ${server.url.quoted()}
        """.trimIndent()
    } + "\n"
}

private val PrettyJson = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
}

private fun List<McpServer>.jsonServers(
    key: String,
    schema: String? = null,
    render: JsonObjectBuilder.(McpServer) -> Unit,
): String {
    val root = buildJsonObject {
        schema?.let { put("\$schema", it) }
        putJsonObject(key) {
            for (server in this@jsonServers) putJsonObject(server.name) { render(server) }
        }
    }
    return PrettyJson.encodeToString(JsonObject.serializer(), root) + "\n"
}

private fun String.quoted() = "\"$this\""
