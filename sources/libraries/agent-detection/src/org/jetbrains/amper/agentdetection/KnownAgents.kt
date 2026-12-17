/*
 * Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
 */

package org.jetbrains.amper.agentdetection

/**
 * An AI agent that can run command-line tools.
 *
 * @property aiAgentEnvPrefixes the possible prefixes of the `AI_AGENT` variable values that identify this agent.
 * There are several competing standards, see [AI_AGENT standard](https://github.com/vercel/detect-agent#the-ai_agent-standard)
 * or [this proposal](https://github.com/agentsmd/agents.md/issues/136).
 * @property slug a short, stable, lowercase identifier of this agent, suitable for command-line flags.
 * @property displayName a human-readable name of this agent.
 * @property executable the name (without extension) of the executable of this agent, used to detect whether it is
 * installed (see [detectInstalledAgents]), or null if it's not a command-line tool we can look for.
 */
enum class Agent(
    val aiAgentEnvPrefixes: List<String>,
    val slug: String,
    val displayName: String,
    val executable: String? = null,
) {
    Cursor(aiAgentEnvPrefixes = ["cursor"], slug = "cursor", displayName = "Cursor"),
    CursorCli(
        aiAgentEnvPrefixes = ["cursor-cli"],
        slug = "cursor-cli",
        displayName = "Cursor CLI",
        executable = "cursor-agent",
    ),
    Kimi(aiAgentEnvPrefixes = ["kimi"], slug = "kimi", displayName = "Kimi", executable = "kimi"),
    Grok(aiAgentEnvPrefixes = ["grok"], slug = "grok", displayName = "Grok", executable = "grok"),
    GeminiCli(
        aiAgentEnvPrefixes = ["gemini_cli", "gemini-cli"],
        slug = "gemini-cli",
        displayName = "Gemini CLI",
        executable = "gemini",
    ),
    Cline(aiAgentEnvPrefixes = ["cline"], slug = "cline", displayName = "Cline", executable = "cline"),
    Codex(
        aiAgentEnvPrefixes = ["codex", "codex_cli", "codex-cli", "openai/codex"],
        slug = "codex",
        displayName = "Codex",
        executable = "codex",
    ),
    Antigravity(
        aiAgentEnvPrefixes = ["antigravity"],
        slug = "antigravity",
        displayName = "Antigravity",
        executable = "antigravity",
    ),
    AugmentCli(
        aiAgentEnvPrefixes = ["augment-cli"],
        slug = "augment-cli",
        displayName = "Augment CLI",
        executable = "auggie",
    ),
    OpenCode(
        aiAgentEnvPrefixes = ["open_code", "opencode"],
        slug = "opencode",
        displayName = "OpenCode",
        executable = "opencode",
    ),
    Goose(aiAgentEnvPrefixes = ["goose"], slug = "goose", displayName = "Goose", executable = "goose"),
    Junie(aiAgentEnvPrefixes = ["junie"], slug = "junie", displayName = "Junie", executable = "junie"),
    Pi(aiAgentEnvPrefixes = ["pi"], slug = "pi", displayName = "pi", executable = "pi"),
    // AI_AGENT supported since Claude Code v2.1.120 (April 2026)
    ClaudeCode(
        aiAgentEnvPrefixes = ["claude_code", "claude", "claude-code"],
        slug = "claude",
        displayName = "Claude Code",
        executable = "claude",
    ),
    Replit(aiAgentEnvPrefixes = ["replit"], slug = "replit", displayName = "Replit"),
    GitHubCopilot(
        aiAgentEnvPrefixes = ["github-copilot", "github_copilot_vscode_agent"],
        slug = "github-copilot",
        displayName = "GitHub Copilot",
        executable = "copilot",
    ),
    Kiro(aiAgentEnvPrefixes = ["kiro"], slug = "kiro", displayName = "Kiro", executable = "kiro-cli"),
    OpenClaw(aiAgentEnvPrefixes = ["openclaw"], slug = "openclaw", displayName = "OpenClaw", executable = "openclaw"),
    // AI_AGENT=devin_<version>_agent support was added in Devin CLI v3000.11.1
    Devin(aiAgentEnvPrefixes = ["devin"], slug = "devin", displayName = "Devin", executable = "devin"),

    /** An agent that we don't know specifically, but that identified itself via the `AI_AGENT` variable. */
    Other(aiAgentEnvPrefixes = ["other"], slug = "other", displayName = "Other AI agents"),
}

private data class AgentEnvPrefixMapping(val agent: Agent, val aiAgentEnvNamePrefix: String)

private val agentEnvPrefixMappings = Agent.entries
    .flatMap { agent ->
        agent.aiAgentEnvPrefixes.map { AgentEnvPrefixMapping(agent, it) }
    }
    .sortedByDescending { it.aiAgentEnvNamePrefix.length }

/**
 * Returns the agent that declared itself with the given [AI_AGENT][aiAgentEnvValue] value,
 * or [Agent.Other] if unknown. Prefix matching handles version suffixes such as `@1.2.3` and `_2-1-240_agent`.
 */
internal fun agentByDeclaredName(aiAgentEnvValue: String): Agent {
    val sanitizedValue = aiAgentEnvValue.lowercase()
    return agentEnvPrefixMappings.firstOrNull { sanitizedValue.startsWith(it.aiAgentEnvNamePrefix) }?.agent
        ?: Agent.Other
}

/**
 * Returns the known agent whose markers are present in the environment, or null if there are none.
 *
 * Keep in sync with [agents.json](https://github.com/vercel/detect-agent/blob/main/agents.json).
 */
internal fun AgentDetectionEnvironment.detectAgentByMarkers(): Agent? = when {
    // Check the most common agents first.
    isAnySet("CODEX_SANDBOX", "CODEX_CI", "CODEX_THREAD_ID", "CODEX_SANDBOX_NETWORK_DISABLED") -> Agent.Codex
    // Claude Code (and Claude Cowork, which also sets these markers)
    isAnySet("CLAUDECODE", "CLAUDE_CODE", "CLAUDE_CODE_CHILD_SESSION") -> Agent.ClaudeCode
    isAnySet("JUNIE_DATA", "JUNIE_SHIM_PATH", "MATTERHORN_TASK", "MATTERHORN_SESSION_ID") -> Agent.Junie
    isAnySet("COPILOT_MODEL", "COPILOT_ALLOW_ALL", "COPILOT_GITHUB_TOKEN") -> Agent.GitHubCopilot
    isAnySet("CURSOR_TRACE_ID") -> Agent.Cursor
    isAnySet("CURSOR_AGENT") || getEnv("CURSOR_EXTENSION_HOST_ROLE") == "agent-exec" -> Agent.CursorCli
    isAnySet("GEMINI_CLI") -> Agent.GeminiCli
    isAnySet("CLINE_ACTIVE") -> Agent.Cline
    // KIMI_CODE_HOME may be configured outside an active session, so we rely on the plugin-scoped marker
    isAnySet("KIMI_PLUGIN_ROOT") -> Agent.Kimi
    isAnySet("GROK_PLUGIN_ROOT", "GROK_PLUGIN_DATA") -> Agent.Grok
    isAnySet("ANTIGRAVITY_AGENT", "ANTIGRAVITY_CLI_ALIAS") -> Agent.Antigravity
    isAnySet("AUGMENT_AGENT") -> Agent.AugmentCli
    isAnySet("OPENCODE_CLIENT", "OPENCODE") -> Agent.OpenCode
    isAnySet("GOOSE_PROVIDER") -> Agent.Goose
    // https://docs.pi.dev/latest/environment-variables?utm_source=chatgpt.com#process-marker
    isAnySet("PI_CODING_AGENT") -> Agent.Pi
    isAnySet("REPL_ID") -> Agent.Replit
    isAnySet("OPENCLAW_SHELL") -> Agent.OpenClaw
    // TERM_PROGRAM=kiro is set by both the IDE terminal and the CLI agent, so we also require no TTY to avoid
    // detecting a human using the integrated terminal
    "kiro" in getEnv("TERM_PROGRAM").orEmpty() && !isStdoutTerminal() -> Agent.Kiro
    else -> null
}

/** Returns true if any of the environment variables [names] is set and non-empty. */
internal fun AgentDetectionEnvironment.isAnySet(vararg names: String): Boolean =
    names.any { !getEnv(it).isNullOrEmpty() }
