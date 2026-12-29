package com.example.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.data.automation.AutomationCoordinator
import com.example.data.prefs.SettingsDataStore
import com.example.domain.parser.FieldMatcher
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Watches screen changes across apps AND observes coordinator.state directly so values paste
 * instantaneously when a matching field appears or when a new bot reply arrives while the field
 * is already on screen. Never overwrites user input and never presses submit buttons.
 */
@AndroidEntryPoint
class HandBotAccessibilityService : AccessibilityService() {

    @Inject
    lateinit var coordinator: AutomationCoordinator

    @Inject
    lateinit var settingsDataStore: SettingsDataStore

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Conflated trigger flow: never drops the latest event while a previous pass is running.
    private val scanTriggers = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private var trackedSessionId: Long = -1L
    private val filledNodeSignatures = mutableSetOf<String>()
    private var lastExternalPackage: String = ""
    private var savedUserClip: ClipData? = null
    private var hasSavedUserClip: Boolean = false
    private var clipboardRestoreJob: Job? = null

    override fun onServiceConnected() {
        super.onServiceConnected()

        // Single serialized collector draining the conflated flow so the latest screen is always processed.
        scope.launch {
            scanTriggers.collect { triggerPkg ->
                processActiveWindow(triggerPkg)
            }
        }

        // Fix #7: observe coordinator.state so newly arrived values paste immediately even when
        // the target field is already visible on screen with no new accessibility event.
        scope.launch {
            coordinator.state
                .map { Triple(it.captureSessionId, it.capturedFields, it.activeRollNumber) }
                .distinctUntilChanged()
                .collect { (_, fields, roll) ->
                    if (fields.isNotEmpty() || roll.isNotBlank()) {
                        val activePkg = rootInActiveWindow?.packageName?.toString().orEmpty()
                        val pkg = if (activePkg.isNotBlank() && activePkg != packageName) activePkg else lastExternalPackage
                        if (pkg.isNotBlank() && pkg != packageName) {
                            scanTriggers.tryEmit(pkg)
                        }
                    }
                }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        // Never auto-paste into Hand Bot's own settings/login inputs.
        if (pkg.isBlank() || pkg == packageName) return
        lastExternalPackage = pkg

        val state = coordinator.state.value
        if (state.capturedFields.isEmpty() && state.activeRollNumber.isBlank()) return

        // Conflated emission: never dropped while another scan is executing.
        scanTriggers.tryEmit(pkg)
    }

    private suspend fun processActiveWindow(fallbackPkg: String) {
        val state = coordinator.state.value
        if (state.capturedFields.isEmpty() && state.activeRollNumber.isBlank()) return

        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString().orEmpty().ifBlank { fallbackPkg }
        if (pkg.isBlank() || pkg == packageName) return

        if (state.captureSessionId != trackedSessionId) {
            trackedSessionId = state.captureSessionId
            filledNodeSignatures.clear()
        }

        val settings = settingsDataStore.settingsFlow.first()
        val editableNodes = mutableListOf<AccessibilityNodeInfo>()
        collectEditableNodes(root, editableNodes)
        if (editableNodes.isEmpty()) return

        // 1. Mapped field auto-paste (First name, Login -> Username, Password, custom rules).
        val nonRollFields = state.capturedFields.filterNot { it.isRollNumber }
        if (nonRollFields.isNotEmpty()) {
            for (node in editableNodes) {
                if (!isFieldEmpty(node)) continue
                val signature = nodeSignature(pkg, node)
                if (filledNodeSignatures.contains(signature)) continue

                val metadata = extractMetadata(node)
                val match = FieldMatcher.findMatch(
                    metadata = metadata,
                    capturedFields = nonRollFields,
                    mappings = settings.fieldMappings
                ) ?: continue

                val sessionKey = "${match.mappingId}|$signature"
                if (state.pastedKeysForSession.contains(match.mappingId) &&
                    state.pastedKeysForSession.contains(sessionKey)
                ) {
                    continue
                }

                if (pasteTextIntoNode(node, match.capturedField.value)) {
                    filledNodeSignatures.add(signature)
                    coordinator.markFieldPasted(match.mappingId)
                    coordinator.markFieldPasted(sessionKey)
                }
            }
        }

        // 2. Roll number auto-paste: ONLY into the focused empty field OR the sole empty field.
        // If there are several unclear empty fields, do NOT guess; the user can tap the chip.
        val roll = state.activeRollNumber
        if (roll.isNotBlank() && !state.rollNumberPastedForSession) {
            val emptyNodes = editableNodes.filter { isFieldEmpty(it) }
            val focusedEmpty = emptyNodes.firstOrNull { it.isFocused || it.isAccessibilityFocused }
            val target = when {
                focusedEmpty != null -> focusedEmpty
                emptyNodes.size == 1 -> emptyNodes.first()
                else -> null
            }
            if (target != null) {
                val signature = nodeSignature(pkg, target)
                if (!filledNodeSignatures.contains(signature) && pasteTextIntoNode(target, roll)) {
                    filledNodeSignatures.add(signature)
                    coordinator.markRollNumberPasted()
                }
            }
        }
    }

    override fun onInterrupt() {
        // Nothing to interrupt.
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun collectEditableNodes(
        node: AccessibilityNodeInfo?,
        output: MutableList<AccessibilityNodeInfo>
    ) {
        if (node == null) return
        if (node.isEditable && node.isVisibleToUser && node.isEnabled) {
            output.add(node)
        }
        val childCount = node.childCount
        for (i in 0 until childCount) {
            collectEditableNodes(node.getChild(i), output)
        }
    }

    private fun isFieldEmpty(node: AccessibilityNodeInfo): Boolean {
        if (node.isShowingHintText) return true
        val text = node.text?.toString().orEmpty().trim()
        if (text.isEmpty()) return true
        // Fix #10: treat a field as empty when its text equals its hint/placeholder (common on web pages).
        val hint = node.hintText?.toString().orEmpty().trim()
        if (hint.isNotEmpty() && text.equals(hint, ignoreCase = true)) return true
        return false
    }

    private fun pasteTextIntoNode(node: AccessibilityNodeInfo, value: String): Boolean {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        val success = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (success) return true

        // Fix #11: preserve the user's real original clipboard even across back-to-back fallback pastes.
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (!hasSavedUserClip) {
            savedUserClip = runCatching { cm?.primaryClip }.getOrNull()
            hasSavedUserClip = true
        }
        coordinator.copyToClipboard("Hand Bot Paste", value)
        val pasted = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        scheduleClipboardRestore(cm)
        return pasted
    }

    private fun scheduleClipboardRestore(cm: ClipboardManager?) {
        if (cm == null) return
        clipboardRestoreJob?.cancel()
        clipboardRestoreJob = scope.launch {
            delay(CLIPBOARD_RESTORE_DELAY_MS)
            val clipToRestore = savedUserClip
            savedUserClip = null
            hasSavedUserClip = false
            runCatching {
                if (clipToRestore != null) {
                    cm.setPrimaryClip(clipToRestore)
                } else {
                    cm.clearPrimaryClip()
                }
            }
        }
    }

    private fun extractMetadata(node: AccessibilityNodeInfo): FieldMatcher.FieldMetadata {
        val hint = node.hintText?.toString().orEmpty()
        val contentDesc = node.contentDescription?.toString().orEmpty()
        val tooltip = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            node.tooltipText?.toString().orEmpty()
        } else {
            ""
        }
        val viewId = node.viewIdResourceName
            ?.substringAfterLast('/')
            ?.replace('_', ' ')
            .orEmpty()
        val labelForText = node.labeledBy?.let { extractCompactLabel(it) }.orEmpty()
        val headingAbove = findNearbyLabelText(node)

        return FieldMatcher.FieldMetadata(
            hint = hint.ifBlank { tooltip },
            label = labelForText,
            headingAbove = headingAbove,
            contentDescription = contentDesc,
            viewIdName = viewId
        )
    }

    /**
     * Walks up to two ancestor levels to read the nearest preceding non-editable label/heading,
     * including labels wrapped inside container ViewGroups (common in WebView and Compose forms).
     */
    private fun findNearbyLabelText(node: AccessibilityNodeInfo): String {
        var current: AccessibilityNodeInfo? = node
        repeat(2) {
            val parent = current?.parent ?: return ""
            val count = parent.childCount
            var selfIndex = -1
            for (i in 0 until count) {
                if (parent.getChild(i) == current) {
                    selfIndex = i
                    break
                }
            }
            if (selfIndex > 0) {
                for (i in selfIndex - 1 downTo 0) {
                    val sibling = parent.getChild(i) ?: continue
                    if (!sibling.isEditable && sibling.isVisibleToUser) {
                        val label = extractCompactLabel(sibling)
                        if (label.isNotEmpty()) return label
                    }
                }
            }
            current = parent
        }
        return ""
    }

    private fun extractCompactLabel(node: AccessibilityNodeInfo, depth: Int = 0): String {
        if (depth > 2 || node.isEditable) return ""
        val direct = node.text?.toString().orEmpty().trim()
        if (direct.isNotEmpty() && direct.length <= 48) return direct
        val desc = node.contentDescription?.toString().orEmpty().trim()
        if (desc.isNotEmpty() && desc.length <= 48) return desc
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (!child.isEditable && child.isVisibleToUser) {
                val found = extractCompactLabel(child, depth + 1)
                if (found.isNotEmpty()) return found
            }
        }
        return ""
    }

    private fun nodeSignature(pkg: String, node: AccessibilityNodeInfo): String {
        val id = node.viewIdResourceName.orEmpty()
        val hint = node.hintText?.toString().orEmpty()
        val desc = node.contentDescription?.toString().orEmpty()
        // Fix #9: include node bounds/position so two fields without id/hint get distinct signatures.
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        return "$pkg|$id|$hint|$desc|${node.windowId}|${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}"
    }

    private companion object {
        const val CLIPBOARD_RESTORE_DELAY_MS = 180L
    }
}
