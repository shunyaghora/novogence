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
    val mcpServerID: String? = null
) {
    val isMcpTool: Boolean
        get() = mcpServerID != null ||
            toolName.startsWith("mcp_") ||
            (source.isNotBlank() &&
                source != "Phone-Use" &&
                source != "Automation" &&
                source != "Local Files" &&
                source != "DuckDuckGo" &&
                source != "Tool")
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
        get() = steps.count { !it.isMcpTool }

    val mcpStepCount: Int
        get() = steps.count { it.isMcpTool }

    val hasPhoneUseSteps: Boolean
        get() = steps.any { !it.isMcpTool }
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

object AutomationMcpHelper {
    private val nonMcpSources = setOf("Phone-Use", "Automation", "Local Files", "DuckDuckGo", "Tool")

    fun resolveServerIdForToolCall(
        call: ToolCallRecord,
        mcpServers: List<MCPServerConfig>,
        mcpSnapshots: Map<String, MCPServerSnapshot>
    ): String? {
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
