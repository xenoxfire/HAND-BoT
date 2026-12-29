package com.example.data.automation

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.example.data.db.SavedRecordRepository
import com.example.data.prefs.SettingsDataStore
import com.example.data.telegram.BotReply
import com.example.data.telegram.TelegramClientManager
import com.example.data.telegram.TelegramFloodWaitException
import com.example.domain.model.ActiveAutoPasteSession
import com.example.domain.model.BubbleActionType
import com.example.domain.model.BubbleChip
import com.example.domain.model.CapturedField
import com.example.domain.model.FloatingBubbleState
import com.example.domain.model.SecondaryBubbleButton
import com.example.domain.model.SessionRecordBuffer
import com.example.domain.model.TotpDisplay
import com.example.domain.totp.TotpGenerator
import com.example.service.HandBotAccessibilityService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

private sealed interface QueuedAction {
    val type: BubbleActionType
    data object RunList : QueuedAction {
        override val type = BubbleActionType.RUN_LIST
    }
    data object Search : QueuedAction {
        override val type = BubbleActionType.SEARCH
    }
    data object Inbox : QueuedAction {
        override val type = BubbleActionType.INBOX
    }
    data class SendClipboard(val text: String) : QueuedAction {
        override val type = BubbleActionType.SEND_CLIPBOARD
    }
    data object Cancel : QueuedAction {
        override val type = BubbleActionType.CANCEL
    }
    data object Confirm : QueuedAction {
        override val type = BubbleActionType.CONFIRM
    }
}

/**
 * Single source of truth for floating bubble state, single FIFO Telegram action queue,
 * immediate ❌/✅ visibility, separate SessionRecordBuffer (preserved across 🔍/📬),
 * extra/edited message merging, double-tap suppression, and live TOTP countdown.
 */
@Singleton
class AutomationCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val telegramClientManager: TelegramClientManager,
    private val settingsDataStore: SettingsDataStore,
    private val savedRecordRepository: SavedRecordRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow(FloatingBubbleState())
    val state: StateFlow<FloatingBubbleState> = _state.asStateFlow()

    // Separate record buffer preserved across 🔍 and 📬 until ✅ (save) or ❌ (discard).
    private val recordBuffer = SessionRecordBuffer()

    private val actionChannel = Channel<QueuedAction>(capacity = Channel.UNLIMITED)
    private val lock = Any()
    private val pendingTypes = mutableSetOf<BubbleActionType>()
    private var inFlightType: BubbleActionType? = null
    private var currentActionJob: Job? = null
    private var cancelEpoch: Long = 0L
    private var lastTapAtMillis: MutableMap<BubbleActionType, Long> = mutableMapOf()

    // Tracks whether the bubble is currently displaying roll-only mode (after 🔍 / 📬).
    @Volatile
    private var rollOnlyDisplayMode: Boolean = false

    @Volatile
    private var activeRollMessageId: Long = 0L

    private var runSequenceCounter: Long = 0L
    private var totpTickerJob: Job? = null
    private var statusClearJob: Job? = null

    init {
        // Restore any unfinished auto-paste session encrypted on disk (no time expiry).
        scope.launch {
            restoreEncryptedSession()
        }

        // Consume actions strictly one by one from ONE queue with zero added delay.
        scope.launch {
            for (action in actionChannel) {
                val myEpoch: Long
                val skip = synchronized(lock) {
                    if (!pendingTypes.remove(action.type)) {
                        // Drained/cleared by ❌ or bubble stop while queued.
                        myEpoch = cancelEpoch
                        true
                    } else {
                        inFlightType = action.type
                        myEpoch = cancelEpoch
                        false
                    }
                }
                if (skip) {
                    updateQueueMetrics()
                    continue
                }

                updateQueueMetrics()
                val job = scope.launch {
                    try {
                        val stale = synchronized(lock) { cancelEpoch != myEpoch }
                        if (stale) return@launch
                        waitForFloodWaitIfNeeded()
                        executeAction(action)
                    } catch (_: CancellationException) {
                        // Cancelled intentionally by ❌ or long-press ☯.
                    }
                }
                val alreadyCancelled = synchronized(lock) {
                    if (cancelEpoch != myEpoch) {
                        true
                    } else {
                        currentActionJob = job
                        false
                    }
                }
                if (alreadyCancelled) {
                    job.cancel()
                }
                job.join()
                synchronized(lock) {
                    if (currentActionJob === job) {
                        currentActionJob = null
                        inFlightType = null
                    }
                }
                updateQueueMetrics()
            }
        }

        // Capture extra bot messages and edits (UpdateMessageContent) without slowing the queue.
        scope.launch {
            telegramClientManager.botReplies.collect { reply ->
                handleFollowUpOrEdit(reply)
            }
        }

        // Mirror live TDLib FloodWait countdown into bubble state.
        scope.launch {
            telegramClientManager.floodWaitSeconds.collect { seconds ->
                _state.update {
                    it.copy(
                        floodWaitSeconds = seconds,
                        statusMessage = if (seconds > 0) "FloodWait: wait ${seconds}s" else it.statusMessage,
                        isError = seconds > 0 || it.isError
                    )
                }
            }
        }
    }

    fun setBubbleRunning(running: Boolean) {
        _state.update { it.copy(isRunning = running) }
        if (!running) {
            totpTickerJob?.cancel()
            totpTickerJob = null
        }
    }

    /**
     * Cancels any running wait/list and clears all queued actions (called on long-press ☯).
     */
    fun cancelAndClearQueue() {
        clearQueueAndCancelActive()
        _state.update {
            it.copy(
                spinningAction = null,
                isBusy = false,
                activeAction = null,
                queuedCount = 0
            )
        }
    }

    /**
     * Handles ☯ tap: reads Base32 2FA secret from clipboard, generates RFC 6238 6-digit TOTP,
     * shows it beside the bubble with live 30s countdown, and copies it immediately.
     */
    fun onTotpRequested(clipboardText: String) {
        val now = System.currentTimeMillis()
        if (isRapidDoubleTap(BubbleActionType.TOTP, now)) return

        val cleaned = clipboardText.trim()
        if (cleaned.isEmpty()) {
            showStatus("Clipboard is empty. Copy a Base32 2FA key first.", isError = true)
            return
        }

        val result = try {
            TotpGenerator.generate(cleaned, now)
        } catch (e: IllegalArgumentException) {
            showStatus(e.message ?: "Clipboard is not a valid Base32 2FA key.", isError = true)
            return
        }

        copyToClipboard("Hand Bot TOTP", result.code)
        val totpChip = BubbleChip(
            id = "totp_active",
            label = "2FA (${result.remainingSeconds}s)",
            value = result.code,
            isTotp = true,
            totpRemainingSeconds = result.remainingSeconds
        )
        _state.update { current ->
            val nonTotp = current.chips.filterNot { it.isTotp }
            current.copy(
                totpDisplay = TotpDisplay(
                    code = result.code,
                    remainingSeconds = result.remainingSeconds,
                    secret = cleaned
                ),
                chips = listOf(totpChip) + nonTotp
            )
        }
        showStatus("2FA ${result.code} copied", isError = false)
        startTotpTicker(cleaned)
    }

    fun enqueueRunList() {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            if (isRapidDoubleTap(BubbleActionType.RUN_LIST, now)) return
            if (inFlightType == BubbleActionType.RUN_LIST || pendingTypes.contains(BubbleActionType.RUN_LIST)) return
            pendingTypes.add(BubbleActionType.RUN_LIST)
        }
        // Fix #14: show ❌ the instant 🤖 is tapped (and keep it even if the list fails).
        _state.update { it.copy(secondaryButton = SecondaryBubbleButton.CANCEL) }
        updateQueueMetrics()
        actionChannel.trySend(QueuedAction.RunList)
    }

    fun enqueueSearch() = enqueue(QueuedAction.Search)

    fun enqueueInbox() = enqueue(QueuedAction.Inbox)

    fun enqueueSendClipboard(clipboardText: String) {
        val trimmed = clipboardText.trim()
        if (trimmed.isEmpty()) {
            showStatus("Clipboard is empty. Copy text before tapping 📨.", isError = true)
            return
        }
        val now = System.currentTimeMillis()
        synchronized(lock) {
            if (isRapidDoubleTap(BubbleActionType.SEND_CLIPBOARD, now)) return
            if (inFlightType == BubbleActionType.SEND_CLIPBOARD || pendingTypes.contains(BubbleActionType.SEND_CLIPBOARD)) return
            pendingTypes.add(BubbleActionType.SEND_CLIPBOARD)
        }
        // Record sent text in the buffer & show ✅ the moment 📨 is tapped so user can tap ✅ right away.
        recordBuffer.updateSentClipboardText(trimmed)
        _state.update {
            it.copy(
                lastSentClipboardText = trimmed,
                secondaryButton = SecondaryBubbleButton.CONFIRM
            )
        }
        persistCurrentSessionAsync()
        updateQueueMetrics()
        actionChannel.trySend(QueuedAction.SendClipboard(trimmed))
    }

    /**
     * Fix #14: tapping ❌ immediately cancels any running list/wait, clears the queue,
     * and dispatches the ❌ command at once.
     */
    fun enqueueCancel() {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            if (isRapidDoubleTap(BubbleActionType.CANCEL, now)) return
        }
        clearQueueAndCancelActive()
        synchronized(lock) {
            pendingTypes.add(BubbleActionType.CANCEL)
        }
        updateQueueMetrics()
        actionChannel.trySend(QueuedAction.Cancel)
    }

    /**
     * Fix #15: ✅ waits in the single queue behind 📨 until 📨 reply arrives, then sends.
     */
    fun enqueueConfirm() = enqueue(QueuedAction.Confirm)

    fun copyChipValue(chip: BubbleChip) {
        copyToClipboard("Hand Bot ${chip.label}", chip.value)
        showStatus("Copied ${chip.label}", isError = false)
    }

    fun markFieldPasted(mappingKey: String) {
        _state.update { current ->
            current.copy(pastedKeysForSession = current.pastedKeysForSession + mappingKey)
        }
        persistCurrentSessionAsync()
    }

    fun markRollNumberPasted() {
        _state.update { current ->
            current.copy(rollNumberPastedForSession = true)
        }
        persistCurrentSessionAsync()
    }

    fun copyToClipboard(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    private fun clearQueueAndCancelActive() {
        val jobToCancel: Job?
        synchronized(lock) {
            cancelEpoch++
            pendingTypes.clear()
            while (actionChannel.tryReceive().isSuccess) {
                // Drain queued actions immediately.
            }
            jobToCancel = currentActionJob
            currentActionJob = null
            inFlightType = null
        }
        telegramClientManager.cancelPendingWait()
        jobToCancel?.cancel()
    }

    private fun enqueue(action: QueuedAction) {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            // Ignore double taps and duplicate pending/running actions of the same type.
            if (isRapidDoubleTap(action.type, now)) return
            if (inFlightType == action.type || pendingTypes.contains(action.type)) return
            pendingTypes.add(action.type)
        }
        updateQueueMetrics()
        actionChannel.trySend(action)
    }

    private fun isRapidDoubleTap(type: BubbleActionType, now: Long): Boolean {
        val previous = lastTapAtMillis[type] ?: 0L
        if (now - previous < DOUBLE_TAP_WINDOW_MS) return true
        lastTapAtMillis[type] = now
        return false
    }

    private fun updateQueueMetrics() {
        val (busy, active, count) = synchronized(lock) {
            Triple(inFlightType != null, inFlightType, pendingTypes.size)
        }
        _state.update {
            it.copy(
                isBusy = busy,
                activeAction = active,
                queuedCount = count
            )
        }
    }

    private suspend fun waitForFloodWaitIfNeeded() {
        while (telegramClientManager.floodWaitSeconds.value > 0) {
            delay(500L)
        }
    }

    private fun handleFollowUpOrEdit(reply: BotReply) {
        if (reply.capturedFields.isEmpty()) return

        // Always merge monospace values into the persistent record buffer so nothing is lost.
        recordBuffer.mergeFields(reply.capturedFields)

        if (rollOnlyDisplayMode) {
            // Guard against older messages (e.g. an edit to a 🤖 numeric password message)
            // overwriting the active roll number chip or saved roll number.
            if (activeRollMessageId != 0L && reply.messageId < activeRollMessageId) return
            if (reply.isEdit && activeRollMessageId != 0L && reply.messageId != activeRollMessageId) return

            val roll = reply.rollNumber ?: return
            activeRollMessageId = reply.messageId
            recordBuffer.updateRollNumber(roll)
            val rollChip = BubbleChip(
                id = "roll_${UUID.randomUUID()}",
                label = "Roll",
                value = roll,
                isRollNumber = true
            )
            _state.update { current ->
                current.copy(
                    chips = listOf(rollChip),
                    activeRollNumber = roll,
                    rollNumberPastedForSession = if (current.activeRollNumber != roll) false else current.rollNumberPastedForSession
                )
            }
            persistCurrentSessionAsync()
            return
        }

        // Merge into visible capturedFields & chips immediately without blocking the queue.
        _state.update { current ->
            val merged = mergeCapturedFields(current.capturedFields, reply.capturedFields)
            val totpChips = current.chips.filter { it.isTotp }
            current.copy(
                capturedFields = merged,
                chips = buildCapturedChips(merged, totpChips)
            )
        }
        persistCurrentSessionAsync()
    }

    private suspend fun executeAction(action: QueuedAction) {
        val settings = settingsDataStore.settingsFlow.first()
        val botUsername = settings.botUsername.trim()
        if (botUsername.isBlank()) {
            showStatus("Set the bot username in Settings first.", isError = true)
            return
        }

        when (action) {
            is QueuedAction.RunList -> {
                val commands = settings.botCommands.filter { it.text.isNotBlank() }
                if (commands.isEmpty()) {
                    _state.update { it.copy(secondaryButton = SecondaryBubbleButton.CANCEL) }
                    showStatus("Add commands in the Commands tab first.", isError = true)
                    return
                }

                rollOnlyDisplayMode = false
                activeRollMessageId = 0L
                val collectedFields = mutableListOf<CapturedField>()
                val newSessionId = System.currentTimeMillis()
                val nextRunSeq = synchronized(lock) { ++runSequenceCounter }
                recordBuffer.clear()
                HandBotAccessibilityService.resetRunPasteState()
                _state.update {
                    it.copy(
                        spinningAction = BubbleActionType.RUN_LIST,
                        secondaryButton = SecondaryBubbleButton.CANCEL,
                        chips = it.chips.filter { chip -> chip.isTotp },
                        capturedFields = emptyList(),
                        activeRollNumber = "",
                        lastSentClipboardText = "",
                        pastedKeysForSession = emptySet(),
                        rollNumberPastedForSession = false,
                        captureSessionId = newSessionId,
                        runSequenceId = nextRunSeq
                    )
                }
                clearEncryptedSessionAsync()

                try {
                    for ((index, command) in commands.withIndex()) {
                        showStatus(
                            "Waiting for bot (${index + 1}/${commands.size}: ${command.label})",
                            isError = false,
                            autoClear = false
                        )
                        val reply = telegramClientManager.sendCommandAndAwaitReply(
                            commandText = command.text.trim(),
                            targetBotUsername = botUsername
                        )
                        // All 🤖 values are normal fields (never treated as roll numbers).
                        val normalFields = reply.capturedFields.map { it.copy(isRollNumber = false) }
                        recordBuffer.mergeFields(normalFields)

                        for (field in normalFields) {
                            val existingIndex = collectedFields.indexOfFirst {
                                it.label.equals(field.label, ignoreCase = true)
                            }
                            if (existingIndex >= 0) {
                                collectedFields[existingIndex] = field
                            } else {
                                collectedFields.add(field)
                            }
                        }

                        val newChips = buildCapturedChips(collectedFields, _state.value.chips.filter { it.isTotp })
                        _state.update {
                            it.copy(
                                capturedFields = collectedFields.toList(),
                                chips = newChips
                            )
                        }
                        persistCurrentSessionAsync()
                        // Send the next command IMMEDIATELY after the reply — zero delay.
                    }

                    _state.update {
                        it.copy(
                            spinningAction = null,
                            secondaryButton = SecondaryBubbleButton.CANCEL
                        )
                    }
                    showStatus(
                        if (collectedFields.isEmpty()) "Done (no monospace fields found)" else "Captured ${collectedFields.size} field(s)",
                        isError = false
                    )
                } catch (e: CancellationException) {
                    _state.update { it.copy(spinningAction = null) }
                    throw e
                } catch (e: TelegramFloodWaitException) {
                    _state.update {
                        it.copy(
                            spinningAction = null,
                            secondaryButton = SecondaryBubbleButton.CANCEL
                        )
                    }
                    showStatus("FloodWait: wait ${e.retryAfterSeconds}s", isError = true, autoClear = false)
                } catch (e: Throwable) {
                    _state.update {
                        it.copy(
                            spinningAction = null,
                            secondaryButton = SecondaryBubbleButton.CANCEL
                        )
                    }
                    showStatus(e.message ?: "Command sequence stopped.", isError = true)
                }
            }

            is QueuedAction.Search -> executeRollLookup(
                actionType = BubbleActionType.SEARCH,
                command = settings.searchCommand,
                botUsername = botUsername,
                missingMessage = "Set the 🔍 command in Commands first."
            )

            is QueuedAction.Inbox -> executeRollLookup(
                actionType = BubbleActionType.INBOX,
                command = settings.inboxCommand,
                botUsername = botUsername,
                missingMessage = "Set the 📬 command in Commands first."
            )

            is QueuedAction.SendClipboard -> {
                rollOnlyDisplayMode = false
                activeRollMessageId = 0L
                recordBuffer.updateSentClipboardText(action.text)
                _state.update {
                    it.copy(
                        spinningAction = BubbleActionType.SEND_CLIPBOARD,
                        lastSentClipboardText = action.text,
                        secondaryButton = SecondaryBubbleButton.CONFIRM
                    )
                }
                try {
                    showStatus("Waiting for bot", isError = false, autoClear = false)
                    val reply = telegramClientManager.sendCommandAndAwaitReply(
                        commandText = action.text,
                        targetBotUsername = botUsername
                    )
                    val normalFields = reply.capturedFields.map { it.copy(isRollNumber = false) }
                    recordBuffer.mergeFields(normalFields)

                    _state.update { current ->
                        val merged = mergeCapturedFields(current.capturedFields, normalFields)
                        val totpChips = current.chips.filter { it.isTotp }
                        current.copy(
                            spinningAction = null,
                            lastSentClipboardText = action.text,
                            capturedFields = merged,
                            chips = buildCapturedChips(merged, totpChips),
                            secondaryButton = SecondaryBubbleButton.CONFIRM
                        )
                    }
                    persistCurrentSessionAsync()
                    showStatus("Reply received. Ready to confirm ✅", isError = false)
                } catch (e: CancellationException) {
                    _state.update { it.copy(spinningAction = null) }
                    throw e
                } catch (e: TelegramFloodWaitException) {
                    _state.update {
                        it.copy(
                            spinningAction = null,
                            secondaryButton = SecondaryBubbleButton.CONFIRM
                        )
                    }
                    showStatus("FloodWait: wait ${e.retryAfterSeconds}s", isError = true, autoClear = false)
                } catch (e: Throwable) {
                    _state.update {
                        it.copy(
                            spinningAction = null,
                            secondaryButton = SecondaryBubbleButton.CONFIRM
                        )
                    }
                    showStatus(e.message ?: "Failed to send clipboard text.", isError = true)
                }
            }

            is QueuedAction.Cancel -> {
                val cmd = settings.cancelCommand.trim()
                if (cmd.isBlank()) {
                    clearCapturedSession(statusText = "Cancelled & cleared")
                    return
                }
                _state.update { it.copy(spinningAction = BubbleActionType.CANCEL) }
                try {
                    showStatus("Waiting for bot", isError = false, autoClear = false)
                    telegramClientManager.sendCommandAndAwaitReply(
                        commandText = cmd,
                        targetBotUsername = botUsername
                    )
                    clearCapturedSession(statusText = "Cancelled & cleared")
                } catch (e: CancellationException) {
                    _state.update { it.copy(spinningAction = null) }
                    throw e
                } catch (e: TelegramFloodWaitException) {
                    _state.update { it.copy(spinningAction = null) }
                    showStatus("FloodWait: wait ${e.retryAfterSeconds}s", isError = true, autoClear = false)
                } catch (e: Throwable) {
                    clearCapturedSession(statusText = e.message ?: "Cancelled (error sending ❌)")
                }
            }

            is QueuedAction.Confirm -> {
                val cmd = settings.confirmCommand.trim()
                if (cmd.isBlank()) {
                    showStatus("Set the ✅ command in Commands first.", isError = true)
                    return
                }
                _state.update { it.copy(spinningAction = BubbleActionType.CONFIRM) }
                try {
                    showStatus("Waiting for bot", isError = false, autoClear = false)
                    telegramClientManager.sendCommandAndAwaitReply(
                        commandText = cmd,
                        targetBotUsername = botUsername
                    )
                    // Fix #16: save from the separate record buffer so name/username/password
                    // captured before 🔍/📬 are always preserved!
                    val snapshot = recordBuffer.snapshot()
                    savedRecordRepository.saveRecord(
                        fields = snapshot.fields,
                        sentClipboardText = snapshot.sentClipboardText,
                        rollNumber = snapshot.rollNumber
                    )
                    clearCapturedSession(statusText = "Confirmed & saved encrypted")
                } catch (e: CancellationException) {
                    _state.update { it.copy(spinningAction = null) }
                    throw e
                } catch (e: TelegramFloodWaitException) {
                    _state.update { it.copy(spinningAction = null) }
                    showStatus("FloodWait: wait ${e.retryAfterSeconds}s", isError = true, autoClear = false)
                } catch (e: Throwable) {
                    _state.update { it.copy(spinningAction = null) }
                    showStatus(e.message ?: "Confirm command failed.", isError = true)
                }
            }
        }
    }

    private suspend fun executeRollLookup(
        actionType: BubbleActionType,
        command: String,
        botUsername: String,
        missingMessage: String
    ) {
        val cmd = command.trim()
        if (cmd.isBlank()) {
            showStatus(missingMessage, isError = true)
            return
        }

        rollOnlyDisplayMode = true
        activeRollMessageId = 0L
        // Keep capturedFields intact so un-pasted fields keep waiting across pages!
        // Only hide non-roll chips visually and reset rollNumber paste state for the new lookup.
        _state.update {
            it.copy(
                spinningAction = actionType,
                chips = emptyList(),
                activeRollNumber = "",
                rollNumberPastedForSession = false
            )
        }

        try {
            showStatus("Waiting for bot", isError = false, autoClear = false)
            val reply = telegramClientManager.sendCommandAndAwaitReply(
                commandText = cmd,
                targetBotUsername = botUsername
            )
            val roll = reply.rollNumber
            if (roll != null) {
                activeRollMessageId = reply.messageId
                recordBuffer.updateRollNumber(roll)
                val rollChip = BubbleChip(
                    id = "roll_${UUID.randomUUID()}",
                    label = "Roll",
                    value = roll,
                    isRollNumber = true
                )
                // Show ONLY the roll number chip while keeping un-pasted fields active for auto-paste.
                _state.update {
                    it.copy(
                        spinningAction = null,
                        chips = listOf(rollChip),
                        activeRollNumber = roll,
                        statusMessage = null,
                        isError = false
                    )
                }
                persistCurrentSessionAsync()
            } else {
                _state.update { it.copy(spinningAction = null) }
                showStatus("No 2–10 digit monospace roll number found.", isError = true)
            }
        } catch (e: CancellationException) {
            _state.update { it.copy(spinningAction = null) }
            throw e
        } catch (e: TelegramFloodWaitException) {
            _state.update { it.copy(spinningAction = null) }
            showStatus("FloodWait: wait ${e.retryAfterSeconds}s", isError = true, autoClear = false)
        } catch (e: Throwable) {
            _state.update { it.copy(spinningAction = null) }
            showStatus(e.message ?: "No reply received.", isError = true)
        }
    }

    private fun clearCapturedSession(statusText: String) {
        rollOnlyDisplayMode = false
        activeRollMessageId = 0L
        recordBuffer.clear()
        HandBotAccessibilityService.resetRunPasteState()
        _state.update {
            it.copy(
                spinningAction = null,
                secondaryButton = SecondaryBubbleButton.NONE,
                chips = emptyList(),
                capturedFields = emptyList(),
                activeRollNumber = "",
                lastSentClipboardText = "",
                pastedKeysForSession = emptySet(),
                rollNumberPastedForSession = false,
                captureSessionId = System.currentTimeMillis()
            )
        }
        clearEncryptedSessionAsync()
        showStatus(statusText, isError = false)
    }

    private suspend fun restoreEncryptedSession() {
        val saved = settingsDataStore.loadActiveSession() ?: return
        if (saved.capturedFields.isEmpty() && saved.activeRollNumber.isBlank()) return

        synchronized(lock) {
            if (saved.runSequenceId > runSequenceCounter) {
                runSequenceCounter = saved.runSequenceId
            }
        }
        rollOnlyDisplayMode = saved.rollOnlyDisplayMode
        if (saved.capturedFields.isNotEmpty()) {
            recordBuffer.mergeFields(saved.capturedFields)
        }
        if (saved.lastSentClipboardText.isNotBlank()) {
            recordBuffer.updateSentClipboardText(saved.lastSentClipboardText)
        }
        if (saved.activeRollNumber.isNotBlank()) {
            recordBuffer.updateRollNumber(saved.activeRollNumber)
        }

        val restoredSecondary = runCatching {
            SecondaryBubbleButton.valueOf(saved.secondaryButtonName)
        }.getOrDefault(SecondaryBubbleButton.NONE)

        _state.update { current ->
            // Do not overwrite if a brand new run already started before restore completed.
            if (current.capturedFields.isNotEmpty() || current.activeRollNumber.isNotBlank() || current.runSequenceId > saved.runSequenceId) {
                return@update current
            }
            val restoredChips = if (saved.rollOnlyDisplayMode && saved.activeRollNumber.isNotBlank()) {
                listOf(
                    BubbleChip(
                        id = "roll_${UUID.randomUUID()}",
                        label = "Roll",
                        value = saved.activeRollNumber,
                        isRollNumber = true
                    )
                )
            } else {
                buildCapturedChips(saved.capturedFields, current.chips.filter { it.isTotp })
            }
            current.copy(
                capturedFields = saved.capturedFields,
                activeRollNumber = saved.activeRollNumber,
                lastSentClipboardText = saved.lastSentClipboardText,
                pastedKeysForSession = saved.pastedKeysForSession,
                rollNumberPastedForSession = saved.rollNumberPastedForSession,
                captureSessionId = saved.captureSessionId,
                runSequenceId = saved.runSequenceId,
                secondaryButton = restoredSecondary,
                chips = restoredChips
            )
        }
    }

    private fun persistCurrentSessionAsync() {
        val snap = _state.value
        val session = ActiveAutoPasteSession(
            capturedFields = snap.capturedFields,
            activeRollNumber = snap.activeRollNumber,
            lastSentClipboardText = snap.lastSentClipboardText,
            pastedKeysForSession = snap.pastedKeysForSession,
            rollNumberPastedForSession = snap.rollNumberPastedForSession,
            captureSessionId = snap.captureSessionId,
            runSequenceId = snap.runSequenceId,
            rollOnlyDisplayMode = rollOnlyDisplayMode,
            secondaryButtonName = snap.secondaryButton.name
        )
        scope.launch {
            runCatching {
                if (session.capturedFields.isEmpty() && session.activeRollNumber.isBlank()) {
                    settingsDataStore.clearActiveSession()
                } else {
                    settingsDataStore.saveActiveSession(session)
                }
            }
        }
    }

    private fun clearEncryptedSessionAsync() {
        scope.launch {
            runCatching { settingsDataStore.clearActiveSession() }
        }
    }

    private fun mergeCapturedFields(
        existing: List<CapturedField>,
        incoming: List<CapturedField>
    ): List<CapturedField> {
        val merged = existing.toMutableList()
        for (field in incoming) {
            val normal = if (field.isRollNumber) field.copy(isRollNumber = false) else field
            val idx = merged.indexOfFirst { it.label.equals(normal.label, ignoreCase = true) }
            if (idx >= 0) merged[idx] = normal else merged.add(normal)
        }
        return merged
    }

    private fun buildCapturedChips(
        fields: List<CapturedField>,
        preservedTotpChips: List<BubbleChip>
    ): List<BubbleChip> {
        val fieldChips = fields.mapIndexed { idx, field ->
            BubbleChip(
                id = "field_${idx}_${field.label}",
                label = field.label,
                value = field.value,
                isRollNumber = false
            )
        }
        return preservedTotpChips + fieldChips
    }

    private fun startTotpTicker(secret: String) {
        totpTickerJob?.cancel()
        totpTickerJob = scope.launch {
            while (true) {
                delay(1_000L)
                val currentTotp = _state.value.totpDisplay ?: break
                if (currentTotp.secret != secret) break
                val next = runCatching { TotpGenerator.generate(secret) }.getOrNull() ?: break
                val updatedChip = BubbleChip(
                    id = "totp_active",
                    label = "2FA (${next.remainingSeconds}s)",
                    value = next.code,
                    isTotp = true,
                    totpRemainingSeconds = next.remainingSeconds
                )
                _state.update { state ->
                    val other = state.chips.filterNot { it.isTotp }
                    if (state.totpDisplay == null) state
                    else state.copy(
                        totpDisplay = currentTotp.copy(
                            code = next.code,
                            remainingSeconds = next.remainingSeconds
                        ),
                        chips = listOf(updatedChip) + other
                    )
                }
            }
        }
    }

    private fun showStatus(message: String, isError: Boolean, autoClear: Boolean = true) {
        statusClearJob?.cancel()
        _state.update { it.copy(statusMessage = message, isError = isError) }
        if (autoClear) {
            statusClearJob = scope.launch {
                delay(STATUS_AUTO_CLEAR_MS)
                _state.update { current ->
                    if (current.statusMessage == message) current.copy(statusMessage = null, isError = false)
                    else current
                }
            }
        }
    }

    companion object {
        private const val DOUBLE_TAP_WINDOW_MS = 450L
        private const val STATUS_AUTO_CLEAR_MS = 4_000L
    }
}
