package com.example.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Accessibility
import androidx.compose.material.icons.filled.AlternateEmail
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.BubbleChart
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.permissions.PermissionHelper
import com.example.domain.model.AppSettings
import com.example.domain.model.ConnectionState
import com.example.domain.model.PermissionStatus
import com.example.domain.model.TelegramCredentials
import com.example.domain.model.ThemeMode
import com.example.ui.components.SectionCard
import com.example.ui.components.TelegramLoginCard
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    settings: AppSettings,
    credentials: TelegramCredentials,
    connectionState: ConnectionState,
    floodWaitSeconds: Int,
    isBubbleRunning: Boolean,
    permissions: PermissionStatus,
    onUpdateBotUsername: (String) -> Unit,
    onUpdateThemeMode: (ThemeMode) -> Unit,
    onUpdateBubbleSize: (Int) -> Unit,
    onToggleBubble: () -> Unit,
    onRefreshPermissions: () -> Unit,
    onSaveApiKeys: (String, String, String) -> Unit,
    onSubmitPhone: (String) -> Unit,
    onSubmitCode: (String) -> Unit,
    onSubmitPassword: (String) -> Unit,
    onLogout: () -> Unit,
    onOpenRedmiSetup: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var botUsername by remember { mutableStateOf(settings.botUsername) }
    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { onRefreshPermissions() }

    LaunchedEffect(settings.botUsername) {
        botUsername = settings.botUsername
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
                    title = "Target Bot",
                    subtitle = "All commands go strictly to this bot; only its replies are read",
                    icon = Icons.Default.AlternateEmail
                ) {
                    OutlinedTextField(
                        value = botUsername,
                        onValueChange = { botUsername = it.removePrefix("@") },
                        label = { Text("Bot username") },
                        placeholder = { Text("my_personal_bot") },
                        prefix = { Text("@") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("bot_username_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = { onUpdateBotUsername(botUsername) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("save_bot_username_button")
                    ) {
                        Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Save Bot Username")
                    }
                }
            }

            item {
                SectionCard(
                    title = "Floating Bubble & Permissions",
                    subtitle = "Start or stop the overlay and enable required Android permissions",
                    icon = Icons.Default.BubbleChart
                ) {
                    Button(
                        onClick = onToggleBubble,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isBubbleRunning) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_toggle_bubble_button")
                    ) {
                        Icon(
                            imageVector = if (isBubbleRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (isBubbleRunning) "Stop Floating Bubble" else "Start Floating Bubble")
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = { context.startActivity(PermissionHelper.overlaySettingsIntent(context)) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (permissions.overlayGranted) "Overlay Permission: Granted" else "Allow Display Over Other Apps")
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { context.startActivity(PermissionHelper.accessibilitySettingsIntent()) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Accessibility, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            when {
                                permissions.accessibilityReady -> "Accessibility: Enabled & Connected"
                                permissions.accessibilityEnabled -> "Accessibility: Disconnected (Fix)"
                                else -> "Open Accessibility Settings"
                            }
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onOpenRedmiSetup,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_redmi_setup_button")
                    ) {
                        Icon(Icons.Default.PhoneAndroid, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Redmi / MIUI Setup")
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Notifications, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(if (permissions.notificationsGranted) "Notifications: Granted" else "Allow Notifications")
                        }
                    }
                }
            }

            item {
                BubbleSizeCard(
                    bubbleSizeDp = settings.bubbleSizeDp,
                    onSizeChange = onUpdateBubbleSize
                )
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
                SectionCard(
                    title = "Appearance",
                    subtitle = "Choose light, dark, or match your phone",
                    icon = Icons.Default.DarkMode
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            ThemeMode.SYSTEM to "System",
                            ThemeMode.LIGHT to "Light",
                            ThemeMode.DARK to "Dark"
                        ).forEach { (mode, label) ->
                            FilterChip(
                                selected = settings.themeMode == mode,
                                onClick = { onUpdateThemeMode(mode) },
                                label = { Text(label) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            item {
                SectionCard(
                    title = "On-Device Privacy",
                    subtitle = "Zero analytics, zero cloud backup, zero uploads",
                    icon = Icons.Default.Shield
                ) {
                    Text(
                        text = "• Telegram API credentials and TDLib database encryption key are protected with Android Keystore AES-256-GCM.\n" +
                            "• All saved records are encrypted before writing to the local database.\n" +
                            "• Android auto-backup and device transfer are disabled for this app.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun BubbleSizeCard(
    bubbleSizeDp: Int,
    onSizeChange: (Int) -> Unit
) {
    var sliderValue by remember { mutableFloatStateOf(bubbleSizeDp.toFloat()) }
    LaunchedEffect(bubbleSizeDp) {
        if (sliderValue.roundToInt() != bubbleSizeDp) {
            sliderValue = bubbleSizeDp.toFloat()
        }
    }
    val previewSize = sliderValue.roundToInt()
        .coerceIn(AppSettings.MIN_BUBBLE_SIZE_DP, AppSettings.MAX_BUBBLE_SIZE_DP)
    val previewGap = (previewSize * 0.24f).dp
    val previewStroke = (previewSize * 0.036f).coerceIn(1.3f, 2.6f).dp
    val previewIconSize = (previewSize * 0.48f).dp
    val previewCardPadH = (previewSize * 0.25f).coerceIn(8f, 16f).dp
    val previewCardPadV = (previewSize * 0.14f).coerceIn(5f, 10f).dp
    val previewLabelSp = (previewSize * 0.21f).coerceIn(8.5f, 12.5f).sp
    val previewValueSp = (previewSize * 0.29f).coerceIn(11f, 17f).sp
    val previewCardRadius = (previewSize * 0.26f).coerceIn(9f, 16f).dp

    val tealRing = Color(0xFF14B8A6)
    val purpleRing = Color(0xFFA855F7)
    val cyanRing = Color(0xFF06B6D4)
    val bubbleFill = Color(0xC20C0E14)

    SectionCard(
        title = "Bubble Size",
        subtitle = "Adjust floating bubble, icon, ring, gap, and value card scale",
        icon = Icons.Default.AspectRatio,
        trailing = {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Text(
                    text = "${previewSize}dp",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = JetBrainsMonoFontFamily
                    ),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }
    ) {
        // Live dark preview showing stacked round bubbles and a matching teal-bordered value card.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF1C202B))
                .padding(horizontal = 16.dp, vertical = 14.dp),
            contentAlignment = Alignment.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(previewGap)
                ) {
                    Box(
                        modifier = Modifier
                            .size(previewSize.dp)
                            .clip(CircleShape)
                            .background(bubbleFill)
                            .border(previewStroke, purpleRing, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.SmartToy,
                            contentDescription = "Preview bot bubble",
                            tint = purpleRing,
                            modifier = Modifier.size(previewIconSize)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(previewSize.dp)
                            .clip(CircleShape)
                            .background(bubbleFill)
                            .border(previewStroke, cyanRing, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(modifier = Modifier.size(previewSize.dp)) {
                            drawArc(
                                color = cyanRing,
                                startAngle = -90f,
                                sweepAngle = 80f,
                                useCenter = false,
                                style = Stroke(width = previewStroke.toPx() * 1.3f, cap = StrokeCap.Round)
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = "Preview search bubble",
                            tint = cyanRing,
                            modifier = Modifier.size(previewIconSize)
                        )
                    }
                }

                // Sample stacked value card matching the overlay design.
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(previewCardRadius))
                        .background(bubbleFill)
                        .border(1.dp, tealRing.copy(alpha = 0.7f), RoundedCornerShape(previewCardRadius))
                        .padding(horizontal = previewCardPadH, vertical = previewCardPadV)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Login",
                            fontSize = previewLabelSp,
                            color = Color(0xFF94A3B8),
                            lineHeight = previewLabelSp * 1.15f
                        )
                        Text(
                            text = "c0b32r.v4mp",
                            fontSize = previewValueSp,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFFF8FAFC),
                            lineHeight = previewValueSp * 1.15f
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Slider(
            value = sliderValue,
            onValueChange = { raw ->
                sliderValue = raw
                val rounded = raw.roundToInt()
                    .coerceIn(AppSettings.MIN_BUBBLE_SIZE_DP, AppSettings.MAX_BUBBLE_SIZE_DP)
                if (rounded != bubbleSizeDp) {
                    onSizeChange(rounded)
                }
            },
            valueRange = AppSettings.MIN_BUBBLE_SIZE_DP.toFloat()..AppSettings.MAX_BUBBLE_SIZE_DP.toFloat(),
            steps = (AppSettings.MAX_BUBBLE_SIZE_DP - AppSettings.MIN_BUBBLE_SIZE_DP) - 1,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("bubble_size_slider")
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "${AppSettings.MIN_BUBBLE_SIZE_DP}dp – ${AppSettings.MAX_BUBBLE_SIZE_DP}dp (default ${AppSettings.DEFAULT_BUBBLE_SIZE_DP}dp)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(
                onClick = {
                    sliderValue = AppSettings.DEFAULT_BUBBLE_SIZE_DP.toFloat()
                    onSizeChange(AppSettings.DEFAULT_BUBBLE_SIZE_DP)
                },
                enabled = previewSize != AppSettings.DEFAULT_BUBBLE_SIZE_DP,
                modifier = Modifier.testTag("bubble_size_reset_button")
            ) {
                Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Reset")
            }
        }
    }
}

