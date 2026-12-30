package com.novogence.novobot.ui.components

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.novogence.novobot.data.models.ToolCallRecord
import com.novogence.novobot.data.models.ToolCallStatus
import com.novogence.novobot.services.LocalFileService
import kotlinx.serialization.json.Json

private val prettyJson = Json { prettyPrint = true }

@Composable
fun ToolCallCard(
    record: ToolCallRecord,
    modifier: Modifier = Modifier
) {
    var isExpanded by remember(record.id) { mutableStateOf(false) }
    val borderColor = if (record.isError) {
        MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .border(1.dp, borderColor, RoundedCornerShape(10.dp))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { isExpanded = !isExpanded }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            when (record.status) {
                ToolCallStatus.pendingApproval -> Icon(
                    Icons.Default.PanTool,
                    contentDescription = "Pending approval",
                    tint = Color(0xFFF59E0B),
                    modifier = Modifier.size(16.dp)
                )

                ToolCallStatus.running -> CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(14.dp)
                )

                ToolCallStatus.completed -> Icon(
                    Icons.Default.CheckCircle,
                    contentDescription = "Completed",
                    tint = Color(0xFF16A34A),
                    modifier = Modifier.size(16.dp)
                )

                ToolCallStatus.failed, ToolCallStatus.rejected -> Icon(
                    Icons.Default.Cancel,
                    contentDescription = "Failed",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(16.dp)
                )
            }

            Icon(
                imageVector = when {
                    record.source == "DuckDuckGo" -> Icons.Default.Public
                    record.source == "Local Files" -> Icons.Default.FolderOpen
                    record.source == "Phone-Use" || record.source == "Automation" -> Icons.Default.Smartphone
                    record.source.startsWith("A2A") -> Icons.Default.Hub
                    else -> Icons.Default.Extension
                },
                contentDescription = null,
                tint = when {
                    record.source == "DuckDuckGo" || record.source == "Phone-Use" || record.source == "Local Files" -> MaterialTheme.colorScheme.primary
                    record.source == "Automation" -> Color(0xFFD97706)
                    record.source.startsWith("A2A") -> Color(0xFF0284C7)
                    else -> MaterialTheme.colorScheme.tertiary
                },
                modifier = Modifier.size(15.dp)
            )

            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = record.displayName,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )

                Text(
                    text = record.source,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }

            record.durationMs?.let { ms ->
                Text(
                    text = "$ms ms",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false
                )
            }

            Icon(
                imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (isExpanded) "Collapse" else "Expand",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }

        // Always-visible resolved path/URI + one-tap Open confirmation bar for local file operations
        if (!record.isError && (!record.filePath.isNullOrBlank() || !record.fileUri.isNullOrBlank())) {
            val barContext = LocalContext.current
            val isFolder = record.fileMimeType == "resource/folder"
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.65f))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    record.filePath?.takeIf { it.isNotBlank() }?.let { resolvedPath ->
                        Text(
                            text = resolvedPath,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    record.fileUri?.takeIf { it.isNotBlank() }?.let { resolvedUri ->
                        Text(
                            text = resolvedUri,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (!isFolder) {
                    TextButton(
                        onClick = {
                            val opened = LocalFileService.openLocalFile(
                                context = barContext,
                                uriString = record.fileUri,
                                pathString = record.filePath,
                                mimeType = record.fileMimeType
                            )
                            if (!opened) {
                                Toast.makeText(
                                    barContext,
                                    "No app available to open ${record.fileDisplayName ?: "file"}",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = "Open file",
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Open", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        AnimatedVisibility(visible = isExpanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    text = "Arguments",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val context = LocalContext.current
                val linkColor = MaterialTheme.colorScheme.primary
                val prettyArgs = remember(record.argumentsJSON) { formatPrettyJson(record.argumentsJSON) }
                SelectionContainer {
                    Text(
                        text = LinkUtils.buildLinkifiedAnnotatedString(prettyArgs, linkColor) { url ->
                            LinkUtils.openHttpUrl(context, url)
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(8.dp)
                    )
                }

                record.output?.let { output ->
                    Text(
                        text = if (record.isError) "Error Output" else "Result",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (record.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                if (record.isError) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f)
                                else MaterialTheme.colorScheme.surface
                            )
                            .verticalScroll(rememberScrollState())
                            .padding(8.dp)
                    ) {
                        SelectionContainer {
                            Text(
                                text = LinkUtils.buildLinkifiedAnnotatedString(output, linkColor) { url ->
                                    LinkUtils.openHttpUrl(context, url)
                                },
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatPrettyJson(raw: String): String {
    return try {
        val el = prettyJson.parseToJsonElement(raw)
        prettyJson.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), el)
    } catch (_: Exception) {
        raw
    }
}
