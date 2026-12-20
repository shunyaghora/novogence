package com.novogence.novobot.ui.chat

import android.content.Intent
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.novogence.novobot.data.models.MessageStats
import java.util.Locale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.novogence.novobot.data.models.AttachmentKind
import com.novogence.novobot.data.models.ChatAttachment
import com.novogence.novobot.data.models.ChatMessage
import com.novogence.novobot.data.models.MessageRole
import com.novogence.novobot.ui.components.AppBrandIcon
import com.novogence.novobot.ui.components.MarkdownContentView
import com.novogence.novobot.ui.components.ToolCallCard
import kotlinx.coroutines.delay

@Composable
fun MessageBubble(
    message: ChatMessage,
    isLastAssistant: Boolean,
    isSpeaking: Boolean = false,
    onSpeak: (String) -> Unit = {},
    onStopSpeaking: () -> Unit = {},
    canSaveAutomation: Boolean = false,
    onSaveAutomation: () -> Unit = {},
    onRegenerate: () -> Unit,
    onPreviewAttachment: (ChatAttachment) -> Unit
) {
    when (message.role) {
        MessageRole.user -> UserMessageRow(message, onPreviewAttachment)
        MessageRole.assistant -> AssistantMessageRow(
            message = message,
            isLastAssistant = isLastAssistant,
            isSpeaking = isSpeaking,
            onSpeak = onSpeak,
            onStopSpeaking = onStopSpeaking,
            canSaveAutomation = canSaveAutomation,
            onSaveAutomation = onSaveAutomation,
            onRegenerate = onRegenerate
        )
        else -> Unit
    }
}

@Composable
private fun UserMessageRow(
    message: ChatMessage,
    onPreviewAttachment: (ChatAttachment) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End
    ) {
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.widthIn(max = 310.dp)
        ) {
            if (message.attachments.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    for (att in message.attachments) {
                        AttachmentChip(att = att, onClick = { onPreviewAttachment(att) })
                    }
                }
            }

            if (message.content.isNotEmpty()) {
                SelectionContainer {
                    Text(
                        text = message.content,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.25f),
                                RoundedCornerShape(16.dp)
                            )
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun AssistantMessageRow(
    message: ChatMessage,
    isLastAssistant: Boolean,
    isSpeaking: Boolean,
    onSpeak: (String) -> Unit,
    onStopSpeaking: () -> Unit,
    canSaveAutomation: Boolean,
    onSaveAutomation: () -> Unit,
    onRegenerate: () -> Unit
) {
    var showReasoning by remember(message.id) { mutableStateOf(false) }
    var copied by remember(message.id) { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        AppBrandIcon(size = 28.dp, cornerRadius = 7.dp, modifier = Modifier.padding(top = 2.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Model name + streaming spinner
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = message.modelID ?: "Assistant",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (message.isStreaming) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(12.dp)
                    )
                }
            }

            // Collapsible Reasoning / Thought Process block
            val trimmedReasoning = message.reasoning.trim()
            if (trimmedReasoning.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.tertiary.copy(alpha = 0.08f))
                        .border(
                            1.dp,
                            MaterialTheme.colorScheme.tertiary.copy(alpha = 0.2f),
                            RoundedCornerShape(10.dp)
                        )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showReasoning = !showReasoning }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Psychology,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (message.isStreaming && message.content.isEmpty()) "Thinking..." else "Thought Process",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = if (showReasoning) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    AnimatedVisibility(visible = showReasoning) {
                        SelectionContainer {
                            Text(
                                text = trimmedReasoning,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 10.dp, end = 10.dp, bottom = 10.dp)
                            )
                        }
                    }
                }
            }

            // Tool call cards
            if (message.toolCalls.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (tc in message.toolCalls) {
                        ToolCallCard(record = tc)
                    }
                }
            }

            // Main Markdown Response
            if (message.content.isNotEmpty()) {
                MarkdownContentView(text = message.content)
            } else if (message.isStreaming && message.toolCalls.isEmpty() && trimmedReasoning.isEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                    Text(
                        text = "Generating response...",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Token & speed telemetry (when reported or computable from stream response)
            if (!message.isStreaming) {
                val statsLine = message.stats?.let { formatMessageStatsLine(it) }.orEmpty()
                if (statsLine.isNotEmpty()) {
                    Text(
                        text = statsLine,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 8.5.sp,
                            lineHeight = 11.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            // Action Bar (Speak / Save Auto / Regenerate / Copy / Share)
            if (!message.isStreaming && message.content.isNotEmpty()) {
                val context = LocalContext.current
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (message.content.isNotBlank()) {
                        TextButton(
                            onClick = {
                                if (isSpeaking) onStopSpeaking() else onSpeak(message.content)
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(30.dp)
                        ) {
                            Icon(
                                imageVector = if (isSpeaking) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = if (isSpeaking) "Stop reading" else "Read aloud",
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                if (isSpeaking) "Stop" else "Speak",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }

                    if (canSaveAutomation) {
                        TextButton(
                            onClick = onSaveAutomation,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(30.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Bolt,
                                contentDescription = "Save Automation",
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Save Auto", style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    if (isLastAssistant) {
                        TextButton(
                            onClick = onRegenerate,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(30.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Regenerate",
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Regenerate", style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    TextButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(message.content))
                            copied = true
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Icon(
                            imageVector = if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                            contentDescription = if (copied) "Copied" else "Copy",
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            if (copied) "Copied" else "Copy",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }

                    TextButton(
                        onClick = {
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, message.content)
                            }
                            runCatching {
                                context.startActivity(Intent.createChooser(shareIntent, "Share response"))
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = "Share",
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Share", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
fun AttachmentChip(
    att: ChatAttachment,
    onClick: () -> Unit,
    trailingAction: (@Composable () -> Unit)? = null
) {
    val thumbBitmap = remember(att.thumbnailBase64) {
        att.thumbnailBase64?.let { b64 ->
            runCatching {
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
    }

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (att.kind == AttachmentKind.image && thumbBitmap != null) {
            Image(
                bitmap = thumbBitmap,
                contentDescription = att.filename,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(6.dp))
            )
        } else {
            Icon(
                imageVector = if (att.kind == AttachmentKind.image) Icons.Default.Image else Icons.Default.Description,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
        }
        Column(modifier = Modifier.widthIn(max = 140.dp)) {
            Text(
                text = att.filename,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val meta = buildString {
                append(att.formattedSize)
                att.pageCount?.let { append(" · ${it}p") }
                append(" · ~${att.estimatedTokens} tok")
                if (att.truncated) append(" · trunc")
            }
            Text(
                text = meta,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        trailingAction?.invoke()
    }
}

internal fun formatMessageStatsLine(stats: MessageStats): String {
    val parts = mutableListOf<String>()
    val prefix = if (stats.tokensEstimated) "~" else ""
    val rTok = stats.reasoningTokens
    val oTok = stats.outputTokens
    if (rTok != null && rTok > 0) {
        parts.add("Reasoning: $prefix$rTok tok")
    }
    if (oTok != null && oTok > 0) {
        parts.add("Output: $prefix$oTok tok")
    } else if (rTok == null && stats.completionTokens != null && stats.completionTokens > 0) {
        parts.add("Output: ${stats.completionTokens} tok")
    }
    stats.prefillTokensPerSec?.takeIf { it.isFinite() && it > 0.0 }?.let {
        parts.add(String.format(Locale.US, "Prefill: %.1f tok/s", it))
    }
    stats.decodeTokensPerSec?.takeIf { it.isFinite() && it > 0.0 }?.let {
        parts.add(String.format(Locale.US, "Decode: %.1f tok/s", it))
    }
    return parts.joinToString(" · ")
}
