package com.example.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Accessibility
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.core.permissions.PermissionHelper
import com.example.domain.model.AppSettings
import com.example.domain.model.BubbleChip
import com.example.domain.model.ConnectionState
import com.example.domain.model.FloatingBubbleState
import com.example.domain.model.PermissionStatus
import com.example.domain.model.TelegramCredentials
import com.example.ui.components.SectionCard
import com.example.ui.components.StatusPill
import com.example.ui.components.TelegramLoginCard
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.JetBrainsMonoFontFamily

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    settings: AppSettings,
    credentials: TelegramCredentials,
    connectionState: ConnectionState,
    floodWaitSeconds: Int,
    bubbleState: FloatingBubbleState,
    permissions: PermissionStatus,
    savedCount: Int,
    onToggleBubble: () -> Unit,
    onRefreshPermissions: () -> Unit,
    onSaveApiKeys: (String, String, String) -> Unit,
    onSubmitPhone: (String) -> Unit,
    onSubmitCode: (String) -> Unit,
    onSubmitPassword: (String) -> Unit,
    onLogout: () -> Unit,
    onCopyChip: (BubbleChip) -> Unit,
    onNavigateToSettings: () -> Unit,
    onOpenRedmiSetup: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { onRefreshPermissions() }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                HeroStatusCard(
                    botUsername = settings.botUsername,
                    connectionState = connectionState,
                    isBubbleRunning = bubbleState.isRunning,
                    isQueueBusy = bubbleState.isBusy,
                    queuedCount = bubbleState.queuedCount,
                    savedCount = savedCount,
                    commandCount = settings.botCommands.size,
                    overlayGranted = permissions.overlayGranted,
                    onToggleBubble = {
                        if (!bubbleState.isRunning && !permissions.overlayGranted) {
                            context.startActivity(PermissionHelper.overlaySettingsIntent(context))
                        } else {
                            onToggleBubble()
                        }
                    },
                    onOpenBotSettings = onNavigateToSettings
                )
            }

            if (!permissions.accessibilityReady) {
                item {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.WarningAmber,
                                contentDescription = "Accessibility warning",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(24.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (permissions.accessibilityEnabled) {
                                        "Accessibility disconnected"
                                    } else {
                                        "Accessibility is off"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = if (permissions.accessibilityEnabled) {
                                        "MIUI paused the service. Auto-paste won't run until reconnected."
                                    } else {
                                        "Turn on Accessibility so bot replies auto-paste automatically."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.88f)
                                )
                            }
                            Button(
                                onClick = onOpenRedmiSetup,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError
                                ),
                                modifier = Modifier.testTag("home_accessibility_fix_button")
                            ) {
                                Text("Fix")
                            }
                        }
                    }
                }
            }

            item {
                AnimatedVisibility(visible = bubbleState.chips.isNotEmpty() || !bubbleState.statusMessage.isNullOrBlank()) {
                    SectionCard(
                        title = "Live Captured Values",
                        subtitle = bubbleState.statusMessage ?: "Tap any chip to copy immediately",
                        icon = Icons.Default.ContentCopy
                    ) {
                        if (bubbleState.chips.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                bubbleState.chips.forEach { chip ->
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = if (chip.isTotp) MaterialTheme.colorScheme.primaryContainer
                                        else if (chip.isRollNumber) MaterialTheme.colorScheme.tertiaryContainer
                                        else MaterialTheme.colorScheme.surfaceContainerLow,
                                        modifier = Modifier.clickable { onCopyChip(chip) }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = chip.label,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Text(
                                                text = chip.value,
                                                style = MaterialTheme.typography.titleSmall.copy(
                                                    fontFamily = JetBrainsMonoFontFamily
                                                ),
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                SectionCard(
                    title = "Permissions Readiness",
                    subtitle = "Required for overlay bubble and field auto-paste",
                    icon = Icons.Default.Layers,
                    trailing = {
                        StatusPill(
                            label = if (permissions.allCoreGranted) "Ready" else "Setup needed",
                            color = if (permissions.allCoreGranted) EmeraldSuccess else AmberWarning
                        )
                    }
                ) {
                    PermissionRow(
                        icon = Icons.Default.Layers,
                        title = "Display over other apps",
                        description = "Shows the draggable floating bubble over any app.",
                        granted = permissions.overlayGranted,
                        buttonTag = "permission_overlay_button",
                        onGrant = { context.startActivity(PermissionHelper.overlaySettingsIntent(context)) }
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    PermissionRow(
                        icon = Icons.Default.Accessibility,
                        title = "Accessibility auto-paste",
                        description = if (permissions.accessibilityEnabled && !permissions.accessibilityConnected) {
                            "Enabled in Settings, but disconnected by MIUI. Tap Fix to open Redmi setup."
                        } else {
                            "Detects empty matching fields and pastes captured values once. Never overwrites typing."
                        },
                        granted = permissions.accessibilityReady,
                        buttonTag = "permission_accessibility_button",
                        actionLabel = if (permissions.accessibilityEnabled && !permissions.accessibilityConnected) "Fix" else "Enable",
                        onGrant = {
                            if (permissions.accessibilityEnabled && !permissions.accessibilityConnected) {
                                onOpenRedmiSetup()
                            } else {
                                context.startActivity(PermissionHelper.accessibilitySettingsIntent())
                            }
                        }
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        Spacer(modifier = Modifier.height(10.dp))
                        PermissionRow(
                            icon = Icons.Default.Notifications,
                            title = "Notifications",
                            description = "Keeps the foreground bubble service active with a quick Stop button.",
                            granted = permissions.notificationsGranted,
                            buttonTag = "permission_notifications_button",
                            onGrant = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                        )
                    }
                }
            }

            item {
                TelegramLoginCard(
                    connectionState = connectionState,
                    credentials = credentials,
                    floodWaitSeconds = floodWaitSeconds,
                    onSaveApiKeys = onSaveApiKeys,
                    onSubmitPhone = onSubmitPhone,
                    onSubmitCode = onSubmitCode,
                    onSubmitPassword = onSubmitPassword,
                    onLogout = onLogout
                )
            }

            item {
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun HeroStatusCard(
    botUsername: String,
    connectionState: ConnectionState,
    isBubbleRunning: Boolean,
    isQueueBusy: Boolean,
    queuedCount: Int,
    savedCount: Int,
    commandCount: Int,
    overlayGranted: Boolean,
    onToggleBubble: () -> Unit,
    onOpenBotSettings: () -> Unit
) {
    val gradient = Brush.linearGradient(
        colors = listOf(
            Color(0xFF312E81),
            Color(0xFF4F46E5),
            Color(0xFF7C3AED)
        )
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(gradient)
    ) {
        // Subtle atmospheric glow circles
        Canvas(modifier = Modifier.matchParentSize()) {
            drawCircle(
                color = Color(0x3322D3EE),
                radius = size.minDimension * 0.65f,
                center = Offset(size.width * 0.92f, size.height * 0.12f)
            )
            drawCircle(
                color = Color(0x26A78BFA),
                radius = size.minDimension * 0.55f,
                center = Offset(size.width * 0.08f, size.height * 0.95f)
            )
        }

        Column(modifier = Modifier.padding(22.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Color.White.copy(alpha = 0.18f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SmartToy,
                            contentDescription = "Hand Bot",
                            tint = Color.White,
                            modifier = Modifier
                                .padding(9.dp)
                                .size(22.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "Hand Bot",
                            style = MaterialTheme.typography.headlineSmall,
                            color = Color.White
                        )
                        Text(
                            text = if (botUsername.isBlank()) "No target bot set"
                            else "@$botUsername",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = JetBrainsMonoFontFamily
                            ),
                            color = Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.clickable { onOpenBotSettings() }
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (isBubbleRunning) EmeraldSuccess.copy(alpha = 0.28f)
                    else Color.White.copy(alpha = 0.16f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isBubbleRunning) Color(0xFF34D399) else Color.White.copy(alpha = 0.65f)
                                )
                        )
                        Text(
                            text = if (isBubbleRunning) "Active" else "Idle",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                HeroStatTile(
                    label = "Telegram",
                    value = when (connectionState) {
                        is ConnectionState.Ready -> "Online"
                        is ConnectionState.WaitCode, is ConnectionState.WaitPassword -> "Verify"
                        is ConnectionState.Error -> "Error"
                        else -> "Offline"
                    },
                    modifier = Modifier.weight(1f)
                )
                HeroStatTile(
                    label = "Commands",
                    value = "$commandCount",
                    modifier = Modifier.weight(1f)
                )
                HeroStatTile(
                    label = "Saved",
                    value = "$savedCount",
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(18.dp))

            Button(
                onClick = onToggleBubble,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("toggle_floating_bubble_button"),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isBubbleRunning) Color(0xFFEF4444) else Color.White,
                    contentColor = if (isBubbleRunning) Color.White else Color(0xFF312E81)
                )
            ) {
                Icon(
                    imageVector = if (isBubbleRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = when {
                        isBubbleRunning -> "Stop Floating Bubble"
                        !overlayGranted -> "Grant Overlay & Start Bubble"
                        else -> "Start Floating Bubble"
                    },
                    style = MaterialTheme.typography.labelLarge
                )
            }

            if (isQueueBusy || queuedCount > 0) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Queue active • $queuedCount action(s) waiting",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.85f)
                )
            }
        }
    }
}

@Composable
private fun HeroStatTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = Color.White.copy(alpha = 0.14f)
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.78f)
            )
        }
    }
}

@Composable
private fun PermissionRow(
    icon: ImageVector,
    title: String,
    description: String,
    granted: Boolean,
    buttonTag: String,
    actionLabel: String = "Enable",
    onGrant: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = if (granted) Icons.Default.CheckCircle else icon,
                contentDescription = null,
                tint = if (granted) EmeraldSuccess else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (granted) {
                StatusPill(label = "On", color = EmeraldSuccess)
            } else {
                OutlinedButton(
                    onClick = onGrant,
                    modifier = Modifier.testTag(buttonTag)
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}
