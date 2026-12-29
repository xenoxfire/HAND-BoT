package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.domain.model.FieldMapping
import com.example.domain.parser.MonospaceParser
import com.example.ui.components.SectionCard
import com.example.ui.theme.JetBrainsMonoFontFamily

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MappingScreen(
    mappings: List<FieldMapping>,
    onAddMapping: (botLabel: String, keywords: List<String>) -> Unit,
    onUpdateMapping: (id: String, botLabel: String, keywords: List<String>) -> Unit,
    onDeleteMapping: (id: String) -> Unit,
    onResetDefaults: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showAddDialog by remember { mutableStateOf(false) }
    var editingMapping by remember { mutableStateOf<FieldMapping?>(null) }
    var sampleReply by remember {
        mutableStateOf("First name: `Anjali rajput`\nLogin: `anjaloirajvput3072`\nPassword: `secret123`")
    }

    val previewParsed = remember(sampleReply) {
        MonospaceParser.parseBacktickPreview(sampleReply)
    }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                SectionCard(
                    title = "Field Mapping Table",
                    subtitle = "Matches Telegram bot monospace labels to screen input field words",
                    icon = Icons.Default.SwapHoriz,
                    trailing = {
                        FilledTonalButton(
                            onClick = { showAddDialog = true },
                            modifier = Modifier.testTag("add_mapping_button")
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Add")
                        }
                    }
                ) {
                    Text(
                        text = "Only monospace values (Code, Pre, PreCode) are read from bot replies. Non-monospace text is ignored.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onResetDefaults,
                        modifier = Modifier.testTag("reset_mappings_button")
                    ) {
                        Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Restore Defaults")
                    }
                }
            }

            items(items = mappings, key = { it.id }) { mapping ->
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    tonalElevation = 1.dp,
                    modifier = Modifier.animateItem()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Bot label",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = mapping.botLabel,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            IconButton(
                                onClick = { editingMapping = mapping },
                                modifier = Modifier.testTag("edit_mapping_${mapping.id}")
                            ) {
                                Icon(Icons.Default.Edit, contentDescription = "Edit mapping")
                            }
                            IconButton(
                                onClick = { onDeleteMapping(mapping.id) },
                                modifier = Modifier.testTag("delete_mapping_${mapping.id}")
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "Delete mapping",
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Matches screen field words",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            mapping.screenKeywords.forEach { keyword ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer
                                ) {
                                    Text(
                                        text = keyword,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item {
                SectionCard(
                    title = "Live Parser Tester",
                    subtitle = "Use backticks to simulate TDLib monospace entities",
                    icon = Icons.Default.Science
                ) {
                    OutlinedTextField(
                        value = sampleReply,
                        onValueChange = { sampleReply = it },
                        label = { Text("Sample bot reply") },
                        minLines = 3,
                        maxLines = 5,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("mapping_tester_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    if (previewParsed.isEmpty()) {
                        Text(
                            text = "No monospace spans detected.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            previewParsed.forEach { field ->
                                val matchedRule = MonospaceParser.matchFieldMapping(field.label, mappings)
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = field.label,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Text(
                                                text = field.value,
                                                style = MaterialTheme.typography.bodyMedium.copy(
                                                    fontFamily = JetBrainsMonoFontFamily
                                                ),
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                        Text(
                                            text = matchedRule?.screenKeywords?.firstOrNull()
                                                ?.let { "→ $it" }
                                                ?: if (field.isRollNumber) "→ Roll" else "Unmapped",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (matchedRule != null || field.isRollNumber)
                                                MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }

    if (showAddDialog) {
        MappingEditorDialog(
            title = "Add Mapping",
            initialLabel = "",
            initialKeywords = "",
            onDismiss = { showAddDialog = false },
            onConfirm = { label, keywords ->
                onAddMapping(label, keywords)
                showAddDialog = false
            }
        )
    }

    editingMapping?.let { mapping ->
        MappingEditorDialog(
            title = "Edit Mapping",
            initialLabel = mapping.botLabel,
            initialKeywords = mapping.screenKeywords.joinToString(", "),
            onDismiss = { editingMapping = null },
            onConfirm = { label, keywords ->
                onUpdateMapping(mapping.id, label, keywords)
                editingMapping = null
            }
        )
    }
}

@Composable
private fun MappingEditorDialog(
    title: String,
    initialLabel: String,
    initialKeywords: String,
    onDismiss: () -> Unit,
    onConfirm: (botLabel: String, keywords: List<String>) -> Unit
) {
    var botLabel by remember { mutableStateOf(initialLabel) }
    var keywordsText by remember { mutableStateOf(initialKeywords) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = botLabel,
                    onValueChange = { botLabel = it },
                    label = { Text("Bot label (e.g. Login)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = keywordsText,
                    onValueChange = { keywordsText = it },
                    label = { Text("Screen field words (comma-separated)") },
                    placeholder = { Text("Username, User name") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val list = keywordsText.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    onConfirm(botLabel, list)
                },
                enabled = botLabel.isNotBlank() && keywordsText.isNotBlank()
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
