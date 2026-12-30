package com.novogence.novobot.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.novogence.novobot.data.models.ChatAttachment
import com.novogence.novobot.data.models.ReasoningLevel
import com.novogence.novobot.viewmodel.AppUiState
import com.novogence.novobot.viewmodel.AppViewModel
import com.novogence.novobot.viewmodel.HandsFreePhase
import com.novogence.novobot.viewmodel.SettingsTab

@Composable
fun ComposerBar(
    viewModel: AppViewModel,
    state: AppUiState,
    onPickFiles: () -> Unit,
    onPickPhotos: () -> Unit,
    onOpenSkillsSheet: () -> Unit,
    onOpenAutomationsSheet: () -> Unit = {},
    onOpenA2ASheet: () -> Unit = {},
    onVoiceInputClick: () -> Unit,
    onHandsFreeClick: () -> Unit,
    onPreviewAttachment: (ChatAttachment) -> Unit,
    focusRequester: FocusRequester = remember { FocusRequester() }
) {
    val slashMatchingSkills = remember(state.composerText, state.availableSkills) {
        val trimmed = state.composerText.trim()
        if (!trimmed.startsWith("/") || trimmed.contains(" ") || trimmed.contains("\n")) {
            emptyList()
        } else {
            val query = trimmed.drop(1).lowercase()
            if (query.isEmpty()) {
                state.availableSkills.take(6)
            } else {
                state.availableSkills.filter {
                    it.slug.lowercase().contains(query) || it.name.lowercase().contains(query)
                }.take(6)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Slash-command `/skill` inline autocomplete strip
        if (slashMatchingSkills.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                    .padding(4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                for (skill in slashMatchingSkills) {
                    val isActive = skill.id in state.activeSkillIDs
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { viewModel.activateSkillForCurrentChat(skill) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "/${skill.slug}",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold
                            )
                        )
                        Text(
                            text = skill.description.ifBlank { skill.name },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (isActive) {
                            Text(
                                text = "Active",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = Color(0xFF16A34A)
                            )
                        }
                    }
                }
            }
        }

        // Active Skills Chips Strip
        if (state.activeSkills.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                for (skill in state.activeSkills) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.secondary.copy(alpha = 0.14f))
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f),
                                CircleShape
                            )
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = skill.name,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium)
                        )
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Remove skill",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .size(13.dp)
                                .clickable { viewModel.toggleSkillForCurrentChat(skill.id) }
                        )
                    }
                }
            }
        }

        // Pending Attachments Strip
        if (state.pendingAttachments.isNotEmpty() || state.isProcessingAttachment) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (state.isProcessingAttachment) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                        Text(
                            text = "Parsing locally...",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                for (att in state.pendingAttachments) {
                    AttachmentChip(
                        att = att,
                        onClick = { onPreviewAttachment(att) },
                        trailingAction = {
                            Icon(
                                imageVector = Icons.Default.Cancel,
                                contentDescription = "Remove attachment",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .size(16.dp)
                                    .clickable { viewModel.removePendingAttachment(att.id) }
                            )
                        }
                    )
                }
            }
        }

        // Main Input Box
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                if (state.composerText.isEmpty()) {
                    Text(
                        text = "Message ${state.selectedModelID.ifBlank { "NovoBot" }}... (or /skill)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = state.composerText,
                    onValueChange = { viewModel.updateComposerText(it) },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    maxLines = 6,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                )
            }

            // Bottom Toolbar Row inside Composer
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Attach Document
                    ComposerPill(
                        icon = Icons.Default.AttachFile,
                        label = "Docs",
                        active = false,
                        activeColor = MaterialTheme.colorScheme.primary,
                        onClick = onPickFiles
                    )

                    // Attach Image
                    ComposerPill(
                        icon = Icons.Default.PhotoLibrary,
                        label = "Photo",
                        active = false,
                        activeColor = MaterialTheme.colorScheme.primary,
                        onClick = onPickPhotos
                    )

                    // DuckDuckGo Web Search Toggle
                    ComposerPill(
                        icon = Icons.Default.Public,
                        label = "Web",
                        active = state.webSearchEnabled,
                        activeColor = MaterialTheme.colorScheme.primary,
                        onClick = { viewModel.toggleWebSearch() }
                    )

                    // Automated Phone-Use Toggle
                    ComposerPill(
                        icon = Icons.Default.Smartphone,
                        label = if (state.accessibilityConnected) "Phone" else "Phone (!)",
                        active = state.phoneUseEnabled,
                        activeColor = if (state.accessibilityConnected) MaterialTheme.colorScheme.primary else Color(0xFFD97706),
                        onClick = { viewModel.togglePhoneUse() }
                    )

                    // Hands-Free Voice Mode Pill
                    val handsFreeOn = state.handsFreePhase != HandsFreePhase.OFF
                    ComposerPill(
                        icon = Icons.Default.GraphicEq,
                        label = "Voice",
                        active = handsFreeOn,
                        activeColor = Color(0xFF0D9488),
                        onClick = onHandsFreeClick
                    )

                    // Saved Automations Sheet Pill
                    val autoCount = state.savedAutomations.size
                    ComposerPill(
                        icon = Icons.Default.Bolt,
                        label = if (autoCount > 0) "Auto ($autoCount)" else "Auto",
                        active = autoCount > 0,
                        activeColor = Color(0xFFD97706),
                        onClick = onOpenAutomationsSheet
                    )

                    // Skills (.md) Sheet Pill
                    val skillCount = state.activeSkills.size
                    ComposerPill(
                        icon = Icons.Default.AutoAwesome,
                        label = if (skillCount > 0) "Skills ($skillCount)" else "Skills",
                        active = skillCount > 0,
                        activeColor = MaterialTheme.colorScheme.secondary,
                        onClick = onOpenSkillsSheet
                    )

                    // MCP Tools Pill
                    val mcpCount = state.activeMCPToolCount
                    ComposerPill(
                        icon = Icons.Default.Extension,
                        label = if (mcpCount > 0) "MCP ($mcpCount)" else "MCP",
                        active = mcpCount > 0,
                        activeColor = MaterialTheme.colorScheme.tertiary,
                        onClick = { viewModel.openSettings(SettingsTab.MCP) }
                    )

                    // A2A Agents Pill (placed immediately after MCP)
                    val a2aCount = state.activeA2AAgentCount
                    ComposerPill(
                        icon = Icons.Default.Hub,
                        label = if (a2aCount > 0) "A2A ($a2aCount)" else "A2A",
                        active = a2aCount > 0,
                        activeColor = Color(0xFF0284C7),
                        onClick = onOpenA2ASheet
                    )

                    // Temporary Session Reasoning Level Selector
                    val effectiveReasoning = state.effectiveReasoningLevel
                    val isSessionOverride = state.sessionReasoningLevel != null &&
                        state.sessionReasoningLevel != state.config.generation.reasoningLevel
                    var showReasoningMenu by remember { mutableStateOf(false) }
                    Box {
                        ComposerPill(
                            icon = Icons.Default.Psychology,
                            label = "Reasoning: ${effectiveReasoning.label}",
                            active = isSessionOverride,
                            activeColor = Color(0xFF7C3AED),
                            onClick = { showReasoningMenu = true }
                        )
                        DropdownMenu(
                            expanded = showReasoningMenu,
                            onDismissRequest = { showReasoningMenu = false }
                        ) {
                            ReasoningLevel.entries.forEach { level ->
                                val isSelected = effectiveReasoning == level
                                val isDefault = state.config.generation.reasoningLevel == level
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (isDefault) "${level.label} (Default)" else level.label,
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                                        )
                                    },
                                    trailingIcon = if (isSelected) {
                                        {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = "Selected",
                                                modifier = Modifier.size(16.dp),
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    } else null,
                                    onClick = {
                                        showReasoningMenu = false
                                        viewModel.setSessionReasoningLevel(level)
                                    }
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.width(6.dp))

                // Quick One-Shot Mic Button
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(
                            if (state.isListeningVoice) Color(0xFFDC2626)
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                        .clickable(onClick = onVoiceInputClick),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Mic,
                        contentDescription = "Voice input",
                        tint = if (state.isListeningVoice) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Spacer(modifier = Modifier.width(6.dp))

                if (state.isGenerating) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color(0xFFDC2626))
                            .clickable { viewModel.stopGeneration() }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Stop,
                            contentDescription = "Stop",
                            tint = Color.White,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Stop",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White
                        )
                    }
                } else {
                    val canSend = state.composerText.trim().isNotEmpty() || state.pendingAttachments.isNotEmpty()
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(
                                if (canSend) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceVariant
                            )
                            .clickable(enabled = canSend) { viewModel.sendMessage() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.ArrowUpward,
                            contentDescription = "Send",
                            tint = if (canSend) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ComposerPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    activeColor: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(
                if (active) activeColor.copy(alpha = 0.14f)
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f)
            )
            .border(
                width = 1.dp,
                color = if (active) activeColor.copy(alpha = 0.35f) else Color.Transparent,
                shape = CircleShape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (active) activeColor else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = if (active) activeColor else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
