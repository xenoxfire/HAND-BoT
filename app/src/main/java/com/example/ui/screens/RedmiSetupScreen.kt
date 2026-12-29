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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Accessibility
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.core.permissions.PermissionHelper
import com.example.domain.model.PermissionStatus
import com.example.ui.components.SectionCard
import com.example.ui.components.StatusPill
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.EmeraldSuccess

@Composable
fun RedmiSetupScreen(
    permissions: PermissionStatus,
    onBack: () -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    fun launchWithFallback(
        label: String,
        action: () -> Boolean
    ) {
        val openedDedicated = action()
        if (!openedDedicated) {
            onShowMessage("$label screen not found on this ROM — opened App info instead.")
        }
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("redmi_setup_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Redmi / MIUI Setup",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Keep Accessibility & floating bubble running without MIUI killing them",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            item {
                val ready = permissions.accessibilityReady
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = if (ready) EmeraldSuccess.copy(alpha = 0.14f)
                    else AmberWarning.copy(alpha = 0.16f)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = if (ready) Icons.Default.CheckCircle else Icons.Default.WarningAmber,
                            contentDescription = null,
                            tint = if (ready) EmeraldSuccess else AmberWarning,
                            modifier = Modifier.size(24.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when {
                                    ready -> "Accessibility is enabled and connected"
                                    permissions.accessibilityEnabled -> "Enabled, but MIUI disconnected the service"
                                    else -> "Accessibility auto-paste is turned off"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = when {
                                    ready -> "Auto-paste is ready to fill matching fields across pages."
                                    permissions.accessibilityEnabled -> "Toggle Hand Bot off & back on in Accessibility, then enable Autostart + No restrictions below."
                                    else -> "Enable Hand Bot inside Accessibility settings to auto-paste bot replies."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item {
                SectionCard(
                    title = "MIUI / HyperOS Checklist",
                    subtitle = "Open each setting below once on Xiaomi, Redmi, or POCO phones",
                    icon = Icons.Default.Info
                ) {
                    RedmiSetupItem(
                        icon = Icons.Default.PlayArrow,
                        title = "1. Autostart",
                        description = "Allows MIUI to keep and restart Hand Bot automatically.",
                        statusLabel = null,
                        isHealthy = null,
                        buttonText = "Open Autostart",
                        buttonTag = "redmi_autostart_button",
                        isPrimary = false,
                        onClick = {
                            launchWithFallback("Autostart") {
                                PermissionHelper.openAutostartSettings(context)
                            }
                        }
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    RedmiSetupItem(
                        icon = Icons.Default.BatteryChargingFull,
                        title = "2. Battery saver (No restrictions)",
                        description = "Stops MIUI from sleeping the Accessibility service or bubble after a few minutes.",
                        statusLabel = null,
                        isHealthy = null,
                        buttonText = "Open Battery",
                        buttonTag = "redmi_battery_button",
                        isPrimary = false,
                        onClick = {
                            launchWithFallback("Battery saver") {
                                PermissionHelper.openBatteryNoRestrictions(context)
                            }
                        }
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    RedmiSetupItem(
                        icon = Icons.Default.Accessibility,
                        title = "3. Accessibility",
                        description = if (permissions.accessibilityEnabled && !permissions.accessibilityConnected) {
                            "Enabled in Settings, but not connected. Turn it OFF and ON once."
                        } else {
                            "Enables instant auto-paste across apps and multi-page forms."
                        },
                        statusLabel = when {
                            permissions.accessibilityReady -> "Connected"
                            permissions.accessibilityEnabled -> "Disconnected"
                            else -> "Off"
                        },
                        isHealthy = permissions.accessibilityReady,
                        buttonText = if (permissions.accessibilityReady) "Open" else "Fix",
                        buttonTag = "redmi_accessibility_button",
                        isPrimary = !permissions.accessibilityReady,
                        onClick = {
                            launchWithFallback("Accessibility") {
                                PermissionHelper.openAccessibilitySettings(context)
                            }
                        }
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    RedmiSetupItem(
                        icon = Icons.Default.Layers,
                        title = "4. Overlay (Display over other apps)",
                        description = "Required to draw the draggable floating bubble column over other apps.",
                        statusLabel = if (permissions.overlayGranted) "On" else "Off",
                        isHealthy = permissions.overlayGranted,
                        buttonText = "Open Overlay",
                        buttonTag = "redmi_overlay_button",
                        isPrimary = !permissions.overlayGranted,
                        onClick = {
                            launchWithFallback("Overlay") {
                                PermissionHelper.openOverlaySettings(context)
                            }
                        }
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    RedmiSetupItem(
                        icon = Icons.Default.PictureInPictureAlt,
                        title = "5. Display pop-up windows while running in background",
                        description = "In Other permissions, set both Pop-up windows options to Always allow.",
                        statusLabel = null,
                        isHealthy = null,
                        buttonText = "Open Permissions",
                        buttonTag = "redmi_popup_button",
                        isPrimary = false,
                        onClick = {
                            launchWithFallback("Other permissions") {
                                PermissionHelper.openBackgroundPopupSettings(context)
                            }
                        }
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    RedmiSetupItem(
                        icon = Icons.Default.Info,
                        title = "6. App info",
                        description = "If Android 13+/HyperOS blocks Accessibility toggle, tap ⋮ → Allow restricted settings here first.",
                        statusLabel = null,
                        isHealthy = null,
                        buttonText = "Open App info",
                        buttonTag = "redmi_app_info_button",
                        isPrimary = false,
                        onClick = {
                            PermissionHelper.openAppDetailsSettings(context)
                        }
                    )
                }
            }

            item {
                SectionCard(
                    title = "Extra Redmi Tip",
                    subtitle = "Lock the app in Recents so \"Clear all\" won't stop it",
                    icon = Icons.Default.CheckCircle
                ) {
                    Text(
                        text = "Open Recents (swipe up & hold), long-press Hand Bot, and tap the Lock icon. " +
                            "Also disable \"Pause app activity if unused\" inside App info.",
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
private fun RedmiSetupItem(
    icon: ImageVector,
    title: String,
    description: String,
    statusLabel: String?,
    isHealthy: Boolean?,
    buttonText: String,
    buttonTag: String,
    isPrimary: Boolean,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = when (isHealthy) {
                        true -> EmeraldSuccess
                        false -> AmberWarning
                        null -> MaterialTheme.colorScheme.primary
                    },
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                if (statusLabel != null && isHealthy != null) {
                    StatusPill(
                        label = statusLabel,
                        color = if (isHealthy) EmeraldSuccess else AmberWarning
                    )
                }
            }
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (isPrimary) {
                Button(
                    onClick = onClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(buttonTag)
                ) {
                    Text(buttonText)
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(Icons.Default.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                }
            } else {
                OutlinedButton(
                    onClick = onClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(buttonTag)
                ) {
                    Text(buttonText)
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(Icons.Default.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}
