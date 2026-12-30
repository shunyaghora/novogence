package com.novogence.novobot.data.models

import kotlinx.serialization.Serializable
import java.util.Locale
import java.util.UUID

@Serializable
data class SavedAutomationStep(
    val toolName: String,
    val displayName: String,
    val argumentsJSON: String,
    val source: String = "Phone-Use",
    val mcpServerID: String? = null,
    val a2aAgentID: String? = null
) {
    val isA2aTool: Boolean
        get() = a2aAgentID != null ||
            toolName.startsWith("a2a_") ||
            source.startsWith("A2A", ignoreCase = true)

    val isMcpTool: Boolean
        get() = !isA2aTool && (
            mcpServerID != null ||
                toolName.startsWith("mcp_") ||
                (source.isNotBlank() &&
                    source != "Phone-Use" &&
                    source != "Automation" &&
                    source != "Local Files" &&
                    source != "DuckDuckGo" &&
                    source != "Tool")
            )
}

@Serializable
data class SavedAutomation(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val prompt: String = "",
    val steps: List<SavedAutomationStep> = emptyList(),
    val scheduleEnabled: Boolean = false,
    val scheduleHour: Int = 9,
    val scheduleMinute: Int = 0,
    val scheduleRepeatDaily: Boolean = true,
    val nextRunEpochMs: Long? = null,
    val skillIDs: List<String> = emptyList(),
    val webSearchEnabled: Boolean = false,
    val activeMCPServerIDs: List<String> = emptyList(),
    val mcpToolNames: List<String> = emptyList(),
    val activeA2AAgentIDs: List<String> = emptyList(),
    val a2aToolNames: List<String> = emptyList(),
    val hasSavedRunContext: Boolean = false,
    val lastRunEpochMs: Long? = null,
    val lastRunStatus: String? = null,
    val lastRunConversationId: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = System.currentTimeMillis()
) {
    val formattedScheduleTime: String
        get() = String.format(Locale.US, "%02d:%02d", scheduleHour.coerceIn(0, 23), scheduleMinute.coerceIn(0, 59))

    val scheduleLabel: String?
        get() = if (scheduleEnabled) {
            val cadence = if (scheduleRepeatDaily) "Daily" else "Once"
            "$cadence at $formattedScheduleTime"
        } else {
            null
        }

    val phoneStepCount: Int
        get() = steps.count { !it.isMcpTool && !it.isA2aTool }

    val mcpStepCount: Int
        get() = steps.count { it.isMcpTool }

    val a2aStepCount: Int
        get() = steps.count { it.isA2aTool }

    val hasPhoneUseSteps: Boolean
        get() = steps.any { !it.isMcpTool && !it.isA2aTool }
}

/**
 * Resolved temporary MCP configuration for running a SavedAutomation, independent of
 * whether those MCP servers/tools are currently enabled in the active chat window.
 */
data class EffectiveAutomationMcpContext(
    val activeServerIDs: Set<String>,
    val effectiveServerConfigs: List<MCPServerConfig>,
    val requiredToolQualifiedNames: Set<String>
)

/**
 * Resolved temporary A2A configuration for running a SavedAutomation, independent of
 * whether those A2A agents are currently enabled in the active chat window.
 */
data class EffectiveAutomationA2AContext(
    val activeAgentIDs: Set<String>,
    val effectiveAgentConfigs: List<A2AAgentConfig>,
    val requiredToolQualifiedNames: Set<String>
)

object AutomationMcpHelper {
    private val nonMcpSources = setOf("Phone-Use", "Automation", "Local Files", "DuckDuckGo", "Tool")

    fun resolveServerIdForToolCall(
        call: ToolCallRecord,
        mcpServers: List<MCPServerConfig>,
        mcpSnapshots: Map<String, MCPServerSnapshot>
    ): String? {
        if (call.toolName.startsWith("a2a_") || call.source.startsWith("A2A", ignoreCase = true)) {
            return null
        }
        for ((serverId, snap) in mcpSnapshots) {
            if (snap.tools.any { it.qualifiedName == call.toolName }) {
                return serverId
            }
        }
        for (server in mcpServers) {
            val prefix = "mcp_${server.sanitizedKey}__"
            if (call.toolName.startsWith(prefix)) {
                return server.id
            }
        }
        if (call.source.isNotBlank() && call.source !in nonMcpSources) {
            mcpServers.firstOrNull { it.name.equals(call.source, ignoreCase = true) }?.let {
                return it.id
            }
        }
        return null
    }

    fun isMcpToolCall(
        call: ToolCallRecord,
        isPhoneUseTool: (String) -> Boolean,
        mcpServers: List<MCPServerConfig>,
        mcpSnapshots: Map<String, MCPServerSnapshot>
    ): Boolean {
        if (isPhoneUseTool(call.toolName)) return false
        if (call.toolName.startsWith("a2a_") || call.source.startsWith("A2A", ignoreCase = true)) return false
        if (call.source in nonMcpSources) return false
        if (call.toolName.startsWith("mcp_")) return true
        return resolveServerIdForToolCall(call, mcpServers, mcpSnapshots) != null
    }

    fun extractRawMcpToolName(qualifiedOrRawName: String): String {
        val idx = qualifiedOrRawName.indexOf("__")
        return if (qualifiedOrRawName.startsWith("mcp_") && idx > 0 && idx + 2 < qualifiedOrRawName.length) {
            qualifiedOrRawName.substring(idx + 2)
        } else {
            qualifiedOrRawName
        }
    }

    /**
     * Resolves the MCP servers and temporary per-run server configs needed by [automation],
     * ensuring saved MCP servers and tools remain usable even if turned off in the current chat.
     */
    fun resolveEffectiveMcpContext(
        automation: SavedAutomation,
        configuredServers: List<MCPServerConfig>,
        currentChatActiveServerIDs: Set<String>
    ): EffectiveAutomationMcpContext {
        val requiredQualifiedTools = (
            automation.mcpToolNames +
                automation.steps.filter { it.isMcpTool }.map { it.toolName }
            ).toSet()

        val stepServerIds = automation.steps.mapNotNull { it.mcpServerID }.toSet()
        val inferredServerIds = configuredServers
            .filter { server ->
                val prefix = "mcp_${server.sanitizedKey}__"
                requiredQualifiedTools.any { it.startsWith(prefix) } ||
                    automation.steps.any { it.isMcpTool && it.source.equals(server.name, ignoreCase = true) }
            }
            .map { it.id }
            .toSet()

        val configuredIdSet = configuredServers.map { it.id }.toSet()
        val baseIds = if (automation.hasSavedRunContext) {
            automation.activeMCPServerIDs.toSet()
        } else {
            currentChatActiveServerIDs
        }
        val activeIds = (baseIds + stepServerIds + inferredServerIds).intersect(configuredIdSet)

        // Build per-run effective configs without mutating AppConfig:
        // temporarily enable required servers and un-disable saved MCP tools for this run only.
        val effectiveConfigs = configuredServers.map { server ->
            if (server.id !in activeIds) {
                server
            } else {
                val prefix = "mcp_${server.sanitizedKey}__"
                val toolsForThisServer = buildSet {
                    requiredQualifiedTools
                        .filter { it.startsWith(prefix) }
                        .forEach { add(extractRawMcpToolName(it)) }
                    automation.steps
                        .filter {
                            it.isMcpTool &&
                                (it.mcpServerID == server.id ||
                                    it.toolName.startsWith(prefix) ||
                                    it.source.equals(server.name, ignoreCase = true))
                        }
                        .forEach { step ->
                            add(extractRawMcpToolName(step.toolName))
                            if (step.displayName.isNotBlank()) add(step.displayName)
                        }
                }
                val adjustedDisabled = if (toolsForThisServer.isNotEmpty()) {
                    server.disabledTools.filterNot { disabled ->
                        toolsForThisServer.any { it.equals(disabled, ignoreCase = true) }
                    }.toSet()
                } else {
                    server.disabledTools
                }
                server.copy(enabled = true, disabledTools = adjustedDisabled)
            }
        }

        return EffectiveAutomationMcpContext(
            activeServerIDs = activeIds,
            effectiveServerConfigs = effectiveConfigs,
            requiredToolQualifiedNames = requiredQualifiedTools
        )
    }
}

object AutomationA2AHelper {
    fun resolveAgentIdForToolCall(
        call: ToolCallRecord,
        a2aAgents: List<A2AAgentConfig>
    ): String? {
        a2aAgents.firstOrNull { it.qualifiedToolName.equals(call.toolName, ignoreCase = true) }?.let {
            return it.id
        }
        val normalizedSource = call.source.removePrefix("A2A:").trim()
        if (normalizedSource.isNotEmpty()) {
            a2aAgents.firstOrNull { it.name.equals(normalizedSource, ignoreCase = true) }?.let {
                return it.id
            }
        }
        if (call.displayName.isNotBlank()) {
            a2aAgents.firstOrNull { it.name.equals(call.displayName, ignoreCase = true) }?.let {
                return it.id
            }
        }
        return null
    }

    fun isA2aToolCall(
        call: ToolCallRecord,
        isPhoneUseTool: (String) -> Boolean,
        a2aAgents: List<A2AAgentConfig>
    ): Boolean {
        if (isPhoneUseTool(call.toolName)) return false
        if (call.toolName.startsWith("a2a_")) return true
        if (call.source.startsWith("A2A", ignoreCase = true)) return true
        return resolveAgentIdForToolCall(call, a2aAgents) != null
    }

    /**
     * Resolves the A2A agents and temporary per-run agent configs needed by [automation],
     * ensuring saved A2A agents remain usable even if turned off in the current chat window
     * or disabled in Settings.
     */
    fun resolveEffectiveA2AContext(
        automation: SavedAutomation,
        configuredAgents: List<A2AAgentConfig>,
        currentChatActiveAgentIDs: Set<String>
    ): EffectiveAutomationA2AContext {
        val requiredQualifiedTools = (
            automation.a2aToolNames +
                automation.steps.filter { it.isA2aTool }.map { it.toolName }
            ).toSet()

        val stepAgentIds = automation.steps.mapNotNull { it.a2aAgentID }.toSet()
        val inferredAgentIds = configuredAgents
            .filter { agent ->
                requiredQualifiedTools.any { it.equals(agent.qualifiedToolName, ignoreCase = true) } ||
                    automation.steps.any {
                        it.isA2aTool &&
                            (it.toolName.equals(agent.qualifiedToolName, ignoreCase = true) ||
                                it.source.removePrefix("A2A:").trim().equals(agent.name, ignoreCase = true) ||
                                it.displayName.equals(agent.name, ignoreCase = true))
                    }
            }
            .map { it.id }
            .toSet()

        val configuredIdSet = configuredAgents.map { it.id }.toSet()
        val baseIds = if (automation.hasSavedRunContext) {
            automation.activeA2AAgentIDs.toSet()
        } else {
            currentChatActiveAgentIDs
        }
        val activeIds = (baseIds + stepAgentIds + inferredAgentIds).intersect(configuredIdSet)

        // Build per-run effective configs without mutating AppConfig:
        // temporarily enable required agents for this run only.
        val effectiveConfigs = configuredAgents.map { agent ->
            if (agent.id !in activeIds) {
                agent
            } else {
                agent.copy(enabled = true)
            }
        }

        return EffectiveAutomationA2AContext(
            activeAgentIDs = activeIds,
            effectiveAgentConfigs = effectiveConfigs,
            requiredToolQualifiedNames = requiredQualifiedTools
        )
    }
}
