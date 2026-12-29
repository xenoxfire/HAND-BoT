package com.example.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Watches screen changes across apps AND observes coordinator.state directly so values paste
 * instantaneously when a matching field appears or when a new bot reply arrives while the field
 * is already on screen. Scans all interactive windows (not just rootInActiveWindow) so MIUI
 * overlays, IMEs, and SystemUI never hide the real form. Never overwrites user input and never
 * presses submit buttons.
 */
@AndroidEntryPoint
class HandBotAccessibilityService : AccessibilityService() {

    @Inject
    lateinit var coordinator: AutomationCoordinator

    @Inject
    lateinit var settingsDataStore: SettingsDataStore

    // Recreated on every onServiceConnected() and cancelled cleanly on onUnbind()/onDestroy().
    private var serviceScope: CoroutineScope? = null

    // Conflated trigger flow: never drops the latest event while a previous pass is running.
    private val scanTriggers = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    @Volatile
    private var isProcessing: Boolean = false

    @Volatile
    private var hasPendingScan: Boolean = false

    @Volatile
    private var pendingFallbackPkg: String = ""

    private var trackedSessionId: Long = -1L
    private var trackedRunSequenceId: Long = -1L
    private val filledNodeSignatures = mutableSetOf<String>()
    private var lastExternalPackage: String = ""
    private var savedUserClip: ClipData? = null
    private var hasSavedUserClip: Boolean = false
    private var clipboardRestoreJob: Job? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = this
        _isConnected.value = true

        // Recreate coroutine scope cleanly on reconnect (critical on MIUI/HyperOS).
        serviceScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        serviceScope = scope

        isProcessing = false
        hasPendingScan = false
        trackedSessionId = -1L
        trackedRunSequenceId = -1L
        filledNodeSignatures.clear()

        // Single serialized collector draining the conflated flow so the latest screen is always processed.
        scope.launch {
            scanTriggers.collect { triggerPkg ->
                runScanLoop(triggerPkg)
            }
        }

        // Observe coordinator.state so newly arrived values paste immediately even when
        // the target field is already visible on screen with no new accessibility event.
        scope.launch {
            coordinator.state
                .map {
                    Triple(
                        it.runSequenceId to it.captureSessionId,
                        it.capturedFields,
                        it.activeRollNumber
                    )
                }
                .distinctUntilChanged()
                .collect { (ids, fields, roll) ->
                    val (runSeq, sessionId) = ids
                    if (runSeq != trackedRunSequenceId || sessionId != trackedSessionId) {
                        trackedRunSequenceId = runSeq
                        trackedSessionId = sessionId
                        filledNodeSignatures.clear()
                    }
                    if (fields.isNotEmpty() || roll.isNotBlank()) {
                        val pkg = lastExternalPackage.ifBlank {
                            findTopExternalPackage()
                        }
                        scanTriggers.tryEmit(pkg)
                    }
                }
        }

        // If an encrypted session already has pending values waiting, scan right away on connect.
        val currentState = coordinator.state.value
        if (currentState.capturedFields.isNotEmpty() || currentState.activeRollNumber.isNotBlank()) {
            scanTriggers.tryEmit(findTopExternalPackage())
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        // Never treat Hand Bot's own overlay/settings UI as the target form,
        // but still allow scanning interactive windows behind overlays if fields are waiting.
        val effectivePkg = if (pkg.isNotBlank() && pkg != packageName) {
            lastExternalPackage = pkg
            pkg
        } else {
            lastExternalPackage
        }

        val state = coordinator.state.value
        if (state.capturedFields.isEmpty() && state.activeRollNumber.isBlank()) return

        scanTriggers.tryEmit(effectivePkg)
    }

    private suspend fun runScanLoop(initialPkg: String) {
        if (isProcessing) {
            pendingFallbackPkg = initialPkg
            hasPendingScan = true
            return
        }

        var nextPkg = initialPkg
        var keepScanning = true
        while (keepScanning) {
            isProcessing = true
            hasPendingScan = false
            try {
                processInteractiveWindows(nextPkg)
            } catch (_: Throwable) {
                // Swallow unexpected OEM AccessibilityNodeInfo errors so future runs never stall.
            } finally {
                isProcessing = false
            }

            if (hasPendingScan) {
                nextPkg = pendingFallbackPkg
                keepScanning = true
            } else {
                keepScanning = false
            }
        }
    }

    private suspend fun processInteractiveWindows(fallbackPkg: String) {
        val state = coordinator.state.value
        if (state.capturedFields.isEmpty() && state.activeRollNumber.isBlank()) return

        if (state.runSequenceId != trackedRunSequenceId || state.captureSessionId != trackedSessionId) {
            trackedRunSequenceId = state.runSequenceId
            trackedSessionId = state.captureSessionId
            filledNodeSignatures.clear()
        }

        val settings = settingsDataStore.settingsFlow.first()
        val roots = acquireCandidateRoots()
        if (roots.isEmpty()) return

        try {
            for (root in roots) {
                val editableNodes = mutableListOf<AccessibilityNodeInfo>()
                try {
                    val pkg = root.packageName?.toString().orEmpty().ifBlank { fallbackPkg }
                    if (pkg.isBlank() || pkg == packageName) continue

                    collectEditableNodes(root, editableNodes)
                    if (editableNodes.isEmpty()) continue

                    var pastedSomethingInThisWindow = false

                    // 1. Mapped field auto-paste (First name, Login -> Username, Password, custom rules).
                    val nonRollFields = state.capturedFields.filterNot { it.isRollNumber }
                    if (nonRollFields.isNotEmpty()) {
                        for (node in editableNodes) {
                            runCatching { node.refresh() }
                            if (!node.isVisibleToUser || !node.isEnabled || !isFieldEmpty(node)) continue
                            val signature = nodeSignature(pkg, node)
                            if (filledNodeSignatures.contains(signature)) continue

                            val metadata = extractMetadata(node)
                            val match = FieldMatcher.findMatch(
                                metadata = metadata,
                                capturedFields = nonRollFields,
                                mappings = settings.fieldMappings
                            ) ?: continue

                            // Read latest pasted keys so sequential pastes within the same pass stay consistent.
                            val latestPasted = coordinator.state.value.pastedKeysForSession
                            val sessionKey = "${match.mappingId}|$signature"
                            if (latestPasted.contains(match.mappingId) &&
                                latestPasted.contains(sessionKey)
                            ) {
                                continue
                            }

                            if (pasteTextIntoNode(node, match.capturedField.value)) {
                                filledNodeSignatures.add(signature)
                                coordinator.markFieldPasted(match.mappingId)
                                coordinator.markFieldPasted(sessionKey)
                                pastedSomethingInThisWindow = true
                            }
                        }
                    }

                    // 2. Roll number auto-paste: ONLY into the focused empty field OR the sole empty field.
                    // If there are several unclear empty fields, do NOT guess; the user can tap the chip.
                    val latestState = coordinator.state.value
                    val roll = latestState.activeRollNumber
                    if (roll.isNotBlank() && !latestState.rollNumberPastedForSession) {
                        val emptyNodes = editableNodes.filter {
                            runCatching { it.refresh() }
                            it.isVisibleToUser && it.isEnabled && isFieldEmpty(it)
                        }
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
                                pastedSomethingInThisWindow = true
                            }
                        }
                    }

                    if (pastedSomethingInThisWindow) {
                        // Prefer the foreground app window where we matched and filled fields.
                        break
                    }
                } finally {
                    editableNodes.forEach { recycleCompat(it) }
                }
            }
        } finally {
            roots.forEach { recycleCompat(it) }
        }
    }

    /**
     * Collects distinct external app root windows from ALL interactive windows (plus rootInActiveWindow).
     * Critical on MIUI/HyperOS where a floating bubble, dialog, or IME often owns rootInActiveWindow.
     */
    private fun acquireCandidateRoots(): List<AccessibilityNodeInfo> {
        val result = mutableListOf<AccessibilityNodeInfo>()
        val seenWindowIds = HashSet<Int>()

        val activeRoot = runCatching { rootInActiveWindow }.getOrNull()
        if (activeRoot != null) {
            val pkg = activeRoot.packageName?.toString().orEmpty()
            if (pkg.isNotBlank() && pkg != packageName) {
                seenWindowIds.add(activeRoot.windowId)
                result.add(activeRoot)
            } else {
                recycleCompat(activeRoot)
            }
        }

        val interactiveWindows = runCatching { windows }.getOrNull().orEmpty()
        val sortedWindows = interactiveWindows
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION || it.type == AccessibilityWindowInfo.TYPE_SYSTEM }
            .sortedWith(
                compareByDescending<AccessibilityWindowInfo> { it.isFocused }
                    .thenByDescending { it.isActive }
                    .thenByDescending { it.layer }
            )

        for (window in sortedWindows) {
            if (window.id in seenWindowIds) continue
            val root = runCatching { window.root }.getOrNull() ?: continue
            val pkg = root.packageName?.toString().orEmpty()
            if (pkg.isBlank() || pkg == packageName || isSystemOverlayPackage(pkg)) {
                recycleCompat(root)
                continue
            }
            seenWindowIds.add(window.id)
            seenWindowIds.add(root.windowId)
            result.add(root)
        }

        return result
    }

    private fun findTopExternalPackage(): String {
        val roots = acquireCandidateRoots()
        return try {
            roots.firstOrNull()?.packageName?.toString().orEmpty()
        } finally {
            roots.forEach { recycleCompat(it) }
        }
    }

    private fun isSystemOverlayPackage(pkg: String): Boolean {
        return pkg == "com.android.systemui"
    }

    private fun resetLocalPasteState() {
        filledNodeSignatures.clear()
        trackedSessionId = -1L
        trackedRunSequenceId = -1L
        hasPendingScan = false
        isProcessing = false
    }

    override fun onInterrupt() {
        // Nothing to interrupt.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        teardownServiceState()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardownServiceState()
        super.onDestroy()
    }

    private fun teardownServiceState() {
        _isConnected.value = false
        if (activeInstance === this) {
            activeInstance = null
        }
        clipboardRestoreJob?.cancel()
        clipboardRestoreJob = null
        serviceScope?.cancel()
        serviceScope = null
        isProcessing = false
        hasPendingScan = false
        filledNodeSignatures.clear()
    }

    private fun collectEditableNodes(
        node: AccessibilityNodeInfo?,
        output: MutableList<AccessibilityNodeInfo>
    ) {
        if (node == null) return
        val childCount = node.childCount
        for (i in 0 until childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            if (child.isEditable && child.isVisibleToUser && child.isEnabled) {
                // Transfer ownership of editable nodes to output so caller recycles them once.
                output.add(child)
                // Also descend in case of nested editable containers without re-recycling child here.
                collectEditableNodes(child, output)
            } else {
                try {
                    collectEditableNodes(child, output)
                } finally {
                    recycleCompat(child)
                }
            }
        }
    }

    private fun isFieldEmpty(node: AccessibilityNodeInfo): Boolean {
        if (node.isShowingHintText) return true
        val text = node.text?.toString().orEmpty().trim()
        if (text.isEmpty()) return true
        // Treat a field as empty when its text equals its hint/placeholder (common on web pages).
        val hint = node.hintText?.toString().orEmpty().trim()
        if (hint.isNotEmpty() && text.equals(hint, ignoreCase = true)) return true
        return false
    }

    private fun pasteTextIntoNode(node: AccessibilityNodeInfo, value: String): Boolean {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        val success = runCatching {
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }.getOrDefault(false)
        if (success) return true

        // Preserve the user's real original clipboard even across back-to-back fallback pastes.
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (!hasSavedUserClip) {
            savedUserClip = runCatching { cm?.primaryClip }.getOrNull()
            hasSavedUserClip = true
        }
        coordinator.copyToClipboard("Hand Bot Paste", value)
        val pasted = runCatching {
            node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }.getOrDefault(false)
        scheduleClipboardRestore(cm)
        return pasted
    }

    private fun scheduleClipboardRestore(cm: ClipboardManager?) {
        if (cm == null) return
        val scope = serviceScope ?: return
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
        val labeledBy = runCatching { node.labeledBy }.getOrNull()
        val labelForText = if (labeledBy != null) {
            try {
                extractCompactLabel(labeledBy)
            } finally {
                recycleCompat(labeledBy)
            }
        } else {
            ""
        }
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
        var currentIsOwned = false
        try {
            repeat(2) {
                val parent = runCatching { current?.parent }.getOrNull() ?: return ""
                try {
                    val count = parent.childCount
                    var selfIndex = -1
                    for (i in 0 until count) {
                        val child = runCatching { parent.getChild(i) }.getOrNull() ?: continue
                        val matches = child == current
                        recycleCompat(child)
                        if (matches) {
                            selfIndex = i
                            break
                        }
                    }
                    if (selfIndex > 0) {
                        for (i in selfIndex - 1 downTo 0) {
                            val sibling = runCatching { parent.getChild(i) }.getOrNull() ?: continue
                            try {
                                if (!sibling.isEditable && sibling.isVisibleToUser) {
                                    val label = extractCompactLabel(sibling)
                                    if (label.isNotEmpty()) return label
                                }
                            } finally {
                                recycleCompat(sibling)
                            }
                        }
                    }
                    if (currentIsOwned) recycleCompat(current)
                    current = parent
                    currentIsOwned = true
                } catch (t: Throwable) {
                    recycleCompat(parent)
                    throw t
                }
            }
            return ""
        } finally {
            if (currentIsOwned) recycleCompat(current)
        }
    }

    private fun extractCompactLabel(node: AccessibilityNodeInfo, depth: Int = 0): String {
        if (depth > 2 || node.isEditable) return ""
        val direct = node.text?.toString().orEmpty().trim()
        if (direct.isNotEmpty() && direct.length <= 48) return direct
        val desc = node.contentDescription?.toString().orEmpty().trim()
        if (desc.isNotEmpty() && desc.length <= 48) return desc
        for (i in 0 until node.childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            try {
                if (!child.isEditable && child.isVisibleToUser) {
                    val found = extractCompactLabel(child, depth + 1)
                    if (found.isNotEmpty()) return found
                }
            } finally {
                recycleCompat(child)
            }
        }
        return ""
    }

    private fun nodeSignature(pkg: String, node: AccessibilityNodeInfo): String {
        val id = node.viewIdResourceName.orEmpty()
        val hint = node.hintText?.toString().orEmpty()
        val desc = node.contentDescription?.toString().orEmpty()
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        return "$pkg|$id|$hint|$desc|${node.windowId}|${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}"
    }

    @Suppress("DEPRECATION")
    private fun recycleCompat(node: AccessibilityNodeInfo?) {
        if (node == null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            runCatching { node.recycle() }
        }
    }

    companion object {
        private const val CLIPBOARD_RESTORE_DELAY_MS = 180L

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        @Volatile
        private var activeInstance: HandBotAccessibilityService? = null

        /**
         * Clears all cached per-run paste state (filled signatures, busy flags) when a new 🤖 run starts.
         */
        fun resetRunPasteState() {
            activeInstance?.resetLocalPasteState()
        }
    }
}
