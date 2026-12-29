package com.example.core.permissions

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.content.ContextCompat
import com.example.domain.model.PermissionStatus
import com.example.service.HandBotAccessibilityService

object PermissionHelper {

    fun checkAll(context: Context): PermissionStatus {
        val overlay = Settings.canDrawOverlays(context)
        val accessibility = isAccessibilityServiceEnabled(context)
        val accessibilityConnected = HandBotAccessibilityService.isConnected.value
        val notifications = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return PermissionStatus(
            overlayGranted = overlay,
            accessibilityEnabled = accessibility,
            accessibilityConnected = accessibilityConnected,
            notificationsGranted = notifications
        )
    }

    fun isAccessibilityServiceEnabled(context: Context): Boolean {
        val expectedComponent = "${context.packageName}/${HandBotAccessibilityService::class.java.name}"
        val shortComponent = "${context.packageName}/${HandBotAccessibilityService::class.java.canonicalName}"

        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()

        if (enabledServices.split(':').any {
                it.equals(expectedComponent, ignoreCase = true) ||
                    it.equals(shortComponent, ignoreCase = true)
            }
        ) {
            return true
        }

        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val running = am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .orEmpty()
        return running.any { info ->
            info.resolveInfo.serviceInfo.packageName == context.packageName &&
                info.resolveInfo.serviceInfo.name == HandBotAccessibilityService::class.java.name
        }
    }

    fun isAccessibilityReady(context: Context): Boolean {
        return isAccessibilityServiceEnabled(context) && HandBotAccessibilityService.isConnected.value
    }

    fun overlaySettingsIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun accessibilitySettingsIntent(): Intent {
        return Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun appNotificationSettingsIntent(context: Context): Intent {
        return Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun appDetailsSettingsIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * Safely launches the first resolvable intent in [candidates], falling back to App Info.
     * Returns true if a dedicated screen opened, false if fallback App Info was opened.
     */
    private fun launchFirstAvailable(context: Context, candidates: List<Intent>): Boolean {
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val canResolve = runCatching {
                intent.resolveActivity(context.packageManager) != null
            }.getOrDefault(false)
            if (canResolve) {
                val started = try {
                    context.startActivity(intent)
                    true
                } catch (_: ActivityNotFoundException) {
                    false
                } catch (_: SecurityException) {
                    false
                }
                if (started) return true
            }
        }
        runCatching { context.startActivity(appDetailsSettingsIntent(context)) }
        return false
    }

    fun openOverlaySettings(context: Context): Boolean {
        return launchFirstAvailable(
            context,
            listOf(
                overlaySettingsIntent(context),
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
            )
        )
    }

    fun openAccessibilitySettings(context: Context): Boolean {
        return launchFirstAvailable(context, listOf(accessibilitySettingsIntent()))
    }

    fun openAppDetailsSettings(context: Context): Boolean {
        return launchFirstAvailable(context, listOf(appDetailsSettingsIntent(context)))
    }

    /**
     * Xiaomi Redmi (MIUI / HyperOS) Autostart manager, with safe fallback to App Info.
     */
    fun openAutostartSettings(context: Context): Boolean {
        val candidates = listOf(
            Intent().setComponent(
                ComponentName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity"
                )
            ),
            Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT),
            Intent().setComponent(
                ComponentName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity"
                )
            ).putExtra("package_name", context.packageName),
            Intent().setComponent(
                ComponentName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.MainActivity"
                )
            )
        )
        return launchFirstAvailable(context, candidates)
    }

    /**
     * Xiaomi Redmi (MIUI / HyperOS) Battery saver ("No restrictions") or Android battery optimization list.
     */
    fun openBatteryNoRestrictions(context: Context): Boolean {
        val candidates = listOf(
            Intent().setComponent(
                ComponentName(
                    "com.miui.powerkeeper",
                    "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"
                )
            )
                .putExtra("package_name", context.packageName)
                .putExtra("package_label", "Hand Bot"),
            Intent().setComponent(
                ComponentName(
                    "com.miui.powerkeeper",
                    "com.miui.powerkeeper.ui.HiddenAppsContainerManagementActivity"
                )
            ),
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.parse("package:${context.packageName}")),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        )
        return launchFirstAvailable(context, candidates)
    }

    /**
     * Xiaomi Redmi (MIUI / HyperOS) "Display pop-up windows while running in background" permissions editor.
     */
    fun openBackgroundPopupSettings(context: Context): Boolean {
        val candidates = listOf(
            Intent("miui.intent.action.APP_PERM_EDITOR")
                .setClassName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.permissions.PermissionsEditorActivity"
                )
                .putExtra("extra_pkgname", context.packageName),
            Intent("miui.intent.action.APP_PERM_EDITOR")
                .setPackage("com.miui.securitycenter")
                .putExtra("extra_pkgname", context.packageName),
            Intent("miui.intent.action.APP_PERM_EDITOR")
                .putExtra("extra_pkgname", context.packageName)
        )
        return launchFirstAvailable(context, candidates)
    }
}
