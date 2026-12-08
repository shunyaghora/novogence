package com.novogence.novochat.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.novogence.novochat.data.models.SkillDefinition
import com.novogence.novochat.viewmodel.AppUiState
import com.novogence.novochat.viewmodel.AppViewModel

@Composable
fun SkillsSettingsTab(
    viewModel: AppViewModel,
    state: AppUiState
) {
    var selectedSkillID by remember { mutableStateOf<String?>(state.availableSkills.firstOrNull()?.id) }
    var isCreatingNew by remember { mutableStateOf(false) }

    val selectedSkill: SkillDefinition? = if (isCreatingNew) null
    else state.availableSkills.firstOrNull { it.id == selectedSkillID }

    var draftName by remember(selectedSkill?.id, isCreatingNew) {
        mutableStateOf(selectedSkill?.name.orEmpty())
    }
    var draftDescription by remember(selectedSkill?.id, isCreatingNew) {
        mutableStateOf(selectedSkill?.description.orEmpty())
    }
    var draftInstructions by remember(selectedSkill?.id, isCreatingNew) {
        mutableStateOf(
            selectedSkill?.instructions ?: if (isCreatingNew) {
                "# Instructions\n\nDescribe the role, constraints, formatting rules, or workflow the model should follow when this skill is active."
            } else ""
        )
    }

    val importSkillsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.importSkillUris(uris)
    }

    val pickFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) viewModel.addSkillTreeUri(uri)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header + Actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "Markdown Skills (.md)",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { viewModel.reloadSkills() }) {
                Icon(Icons.Default.Refresh, contentDescription = "Rescan skills")
            }
            IconButton(onClick = { importSkillsLauncher.launch(arrayOf("text/markdown", "text/plain", "*/*")) }) {
                Icon(Icons.Default.FileDownload, contentDescription = "Import .md skill files")
            }
            Button(
                onClick = {
                    isCreatingNew = true
                    selectedSkillID = null
                    draftName = ""
                    draftDescription = ""
                    draftInstructions = "# Instructions\n\nDescribe the role, constraints, formatting rules, or workflow the model should follow when this skill is active."
                }
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("New")
            }
        }

        // Skill List
        if (state.availableSkills.isEmpty() && !isCreatingNew) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "No .md Skills Found",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                )
                Text(
                    text = "Skills are reusable Markdown instruction files (with optional YAML frontmatter like SKILL.md). Enable them per chat, set defaults, or invoke inline via /skill-name.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { isCreatingNew = true }) {
                        Text("Create New Skill")
                    }
                    OutlinedButton(onClick = { importSkillsLauncher.launch(arrayOf("*/*")) }) {
                        Text("Import .md")
                    }
                }
            }
        } else if (state.availableSkills.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (skill in state.availableSkills) {
                    val isSelected = !isCreatingNew && selectedSkill?.id == skill.id
                    val isDefault = skill.id in state.config.defaultEnabledSkillIDs
                    val isActive = skill.id in state.activeSkillIDs

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            )
                            .border(
                                1.dp,
                                if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
                                else Color.Transparent,
                                RoundedCornerShape(10.dp)
                            )
                            .clickable {
                                isCreatingNew = false
                                selectedSkillID = skill.id
                            }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        isActive -> Color(0xFF22C55E)
                                        isDefault -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
                                    }
                                )
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = skill.name,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (isDefault) {
                                    Icon(
                                        Icons.Default.Star,
                                        contentDescription = "Default",
                                        tint = Color(0xFFEAB308),
                                        modifier = Modifier.size(13.dp)
                                    )
                                }
                            }
                            Text(
                                text = "/${skill.slug} · ~${skill.estimatedTokens} tok" + if (!skill.isManaged) " · External" else "",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Skill Editor
        if (isCreatingNew || selectedSkill != null) {
            HorizontalDivider()
            val isEditable = isCreatingNew || selectedSkill?.isManaged == true

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isCreatingNew) "New Markdown Skill" else selectedSkill!!.name,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                    )
                    selectedSkill?.let { sk ->
                        Text(
                            text = "Invoke via /${sk.slug} or toggle in chat",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (selectedSkill != null && selectedSkill.isManaged) {
                    IconButton(
                        onClick = {
                            viewModel.deleteSkill(selectedSkill)
                            selectedSkillID = state.availableSkills.firstOrNull { it.id != selectedSkill.id }?.id
                        }
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete skill", tint = MaterialTheme.colorScheme.error)
                    }
                }
            }

            selectedSkill?.let { sk ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Active in current chat", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Switch(
                            checked = sk.id in state.activeSkillIDs,
                            onCheckedChange = { viewModel.toggleSkillForCurrentChat(sk.id) }
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Always on by default", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Switch(
                            checked = sk.id in state.config.defaultEnabledSkillIDs,
                            onCheckedChange = { viewModel.toggleDefaultSkill(sk.id) }
                        )
                    }
                }
            }

            OutlinedTextField(
                value = draftName,
                onValueChange = { draftName = it },
                label = { Text("Name") },
                placeholder = { Text("e.g. Code Reviewer") },
                enabled = isEditable,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = draftDescription,
                onValueChange = { draftDescription = it },
                label = { Text("Description") },
                placeholder = { Text("Short summary of when/how to use this skill") },
                enabled = isEditable,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Instructions (Markdown)",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "~${maxOf(1, draftInstructions.length / 4)} tokens",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedTextField(
                    value = draftInstructions,
                    onValueChange = { draftInstructions = it },
                    enabled = isEditable,
                    minLines = 6,
                    maxLines = 12,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (isEditable) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    if (isCreatingNew) {
                        OutlinedButton(onClick = { isCreatingNew = false }) {
                            Text("Cancel")
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Button(
                        onClick = {
                            viewModel.saveManagedSkill(
                                existingFilePath = selectedSkill?.filePath,
                                name = draftName,
                                description = draftDescription,
                                instructions = draftInstructions,
                                onSaved = { saved ->
                                    isCreatingNew = false
                                    selectedSkillID = saved.id
                                }
                            )
                        },
                        enabled = draftName.trim().isNotEmpty()
                    ) {
                        Text(if (isCreatingNew) "Create Skill (.md)" else "Save Changes")
                    }
                }
            }
        }

        HorizontalDivider()

        // Additional External Skill Folders (Android SAF)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Additional Local Skill Folders",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                )
                Text(
                    text = "Scans <folder>/*.md and <folder>/<name>/SKILL.md",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedButton(onClick = { pickFolderLauncher.launch(null) }) {
                Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Add Folder")
            }
        }

        if (state.config.additionalSkillTreeUris.isEmpty()) {
            Text(
                text = "Only scanning NovoChat's internal skills folder.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            for (uriStr in state.config.additionalSkillTreeUris) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(
                        text = Uri.decode(uriStr).substringAfterLast(':'),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { viewModel.removeSkillTreeUri(uriStr) }) {
                        Icon(Icons.Default.RemoveCircleOutline, contentDescription = "Remove", tint = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))
    }
}
