/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.projectwizard

import org.jetbrains.amper.agentdetection.Agent
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class McpConfigsTest {
    @Test
    fun `other agent has no MCP config or gitignore entries`() {
        assertTrue(generateMcpConfigFiles([Agent.Other], hasJvmComposeApp = true).isEmpty())
        assertTrue(mcpConfigGitIgnoreEntries([Agent.Other]).isEmpty())
    }

    @Test
    fun `other agent does not change supported agents configurations`() {
        val supportedAgents = supportedAiAgents.toSet() - Agent.Other

        assertEquals(
            generateMcpConfigFiles(supportedAgents, hasJvmComposeApp = true),
            generateMcpConfigFiles(supportedAgents + Agent.Other, hasJvmComposeApp = true),
        )
        assertEquals(
            mcpConfigGitIgnoreEntries(supportedAgents),
            mcpConfigGitIgnoreEntries(supportedAgents + Agent.Other),
        )
    }

    @Test
    fun `hot reload server runs the POSIX wrapper on non-Windows`() {
        val configs = generateMcpConfigFiles(setOf(Agent.ClaudeCode, Agent.Codex), hasJvmComposeApp = true, windows = false)

        assertContains(configs.getValue(".mcp.json"), "\"command\": \"./kotlin\"")
        assertContains(configs.getValue(".codex/config.toml"), "command = \"./kotlin\"")
    }

    @Test
    fun `hot reload server runs the batch wrapper through cmd on Windows`() {
        val configs = generateMcpConfigFiles(setOf(Agent.ClaudeCode, Agent.Codex), hasJvmComposeApp = true, windows = true)

        assertContains(configs.getValue(".mcp.json"), "\"command\": \"cmd\"")
        assertContains(configs.getValue(".mcp.json"), "\"kotlin.bat\"")
        assertContains(configs.getValue(".codex/config.toml"), "command = \"cmd\"")
        assertFalse("./kotlin" in configs.getValue(".mcp.json"))
    }
}
