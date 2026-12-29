package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.model.AppSettings
import com.example.domain.model.BotCommand
import com.example.ui.components.SectionCard
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun CommandsScreen(
    settings: AppSettings,
    onAddCommand: (label: String, text: String) -> Unit,
    onUpdateCommand: (id: String, label: String, text: String) -> Unit,
    onDeleteCommand: (id: String) -> Unit,
    onMoveCommand: (id: String, moveUp: Boolean) -> Unit,
    onSaveSpecialCommands: (search: String, inbox: String, cancel: String, confirm: String) -> Unit,
    modifier: Modifier = Modifier
) {
    var searchCmd by remember { mutableStateOf(settings.searchCommand) }
    var inboxCmd by remember { mutableStateOf(settings.inboxCommand) }
    var cancelCmd by remember { mutableStateOf(settings.cancelCommand) }
    var confirmCmd by remember { mutableStateOf(settings.confirmCommand) }

    var showAddDialog by remember { mutableStateOf(false) }
    var editingCommand by remember { mutableStateOf<BotCommand?>(null) }

    LaunchedEffect(settings.searchCommand, settings.inboxCommand, settings.cancelCommand, settings.confirmCommand) {
        searchCmd = settings.searchCommand
        inboxCmd = settings.inboxCommand
        cancelCmd = settings.cancelCommand
        confirmCmd = settings.confirmCommand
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
                    title = "🤖 Command Sequence",
                    subtitle = "Sent one-by-one immediately after each bot reply (tap ❌ to cancel)",
                    icon = Icons.Default.FormatListNumbered,
                    trailing = {
                        FilledTonalButton(
                            onClick = { showAddDialog = true },
                            modifier = Modifier.testTag("add_command_button")
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Add")
                        }
                    }
                ) {
                    if (settings.botCommands.isEmpty()) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = "No sequence commands yet",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Tap Add to configure the exact commands sent when you tap 🤖 on the floating bubble.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            itemsIndexed(
                items = settings.botCommands,
                key = { _, item -> item.id }
            ) { index, cmd ->
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    tonalElevation = 1.dp,
                    modifier = Modifier.animateItem()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                text = "${index + 1}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = cmd.label,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = cmd.text,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = { onMoveCommand(cmd.id, true) },
                            enabled = index > 0,
                            modifier = Modifier.testTag("move_up_command_$index")
                        ) {
                            Icon(Icons.Default.ArrowUpward, contentDescription = "Move up")
                        }
                        IconButton(
                            onClick = { onMoveCommand(cmd.id, false) },
                            enabled = index < settings.botCommands.lastIndex,
                            modifier = Modifier.testTag("move_down_command_$index")
                        ) {
                            Icon(Icons.Default.ArrowDownward, contentDescription = "Move down")
                        }
                        IconButton(
                            onClick = { editingCommand = cmd },
                            modifier = Modifier.testTag("edit_command_$index")
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = "Edit command")
                        }
                        IconButton(
                            onClick = { onDeleteCommand(cmd.id) },
                            modifier = Modifier.testTag("delete_command_$index")
                        ) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = "Delete command",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }

            item {
                SectionCard(
                    title = "Bubble Action Commands",
                    subtitle = "All actions share one strict FIFO queue — never sent concurrently",
                    icon = Icons.Default.TouchApp
                ) {
                    OutlinedTextField(
                        value = searchCmd,
                        onValueChange = { searchCmd = it },
                        label = { Text("🔍 Search Command") },
                        placeholder = { Text("/find") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("search_command_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = inboxCmd,
                        onValueChange = { inboxCmd = it },
                        label = { Text("📬 Inbox Command") },
                        placeholder = { Text("/inbox") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("inbox_command_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = cancelCmd,
                        onValueChange = { cancelCmd = it },
                        label = { Text("❌ Cancel Command") },
                        placeholder = { Text("/cancel") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cancel_command_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = confirmCmd,
                        onValueChange = { confirmCmd = it },
                        label = { Text("✅ Confirm & Save Command") },
                        placeholder = { Text("/confirm") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("confirm_command_input")
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Button(
                        onClick = { onSaveSpecialCommands(searchCmd, inboxCmd, cancelCmd, confirmCmd) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("save_special_commands_button")
                    ) {
                        Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Save Action Commands")
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }

    if (showAddDialog) {
        CommandEditorDialog(
            title = "Add Command",
            initialLabel = "",
            initialText = "",
            onDismiss = { showAddDialog = false },
            onConfirm = { label, text ->
                onAddCommand(label, text)
                showAddDialog = false
            }
        )
    }

    editingCommand?.let { cmd ->
        CommandEditorDialog(
            title = "Edit Command",
            initialLabel = cmd.label,
            initialText = cmd.text,
            onDismiss = { editingCommand = null },
            onConfirm = { label, text ->
                onUpdateCommand(cmd.id, label, text)
                editingCommand = null
            }
        )
    }
}

@Composable
private fun CommandEditorDialog(
    title: String,
    initialLabel: String,
    initialText: String,
    onDismiss: () -> Unit,
    onConfirm: (label: String, text: String) -> Unit
) {
    var label by remember { mutableStateOf(initialLabel) }
    var text by remember { mutableStateOf(initialText) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Label (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Exact text sent to bot") },
                    singleLine = false,
                    maxLines = 3,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("dialog_command_text_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(label, text) },
                enabled = text.isNotBlank(),
                modifier = Modifier.testTag("dialog_save_command_button")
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
