package com.example.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.permissions.PermissionHelper
import com.example.data.automation.AutomationCoordinator
import com.example.data.db.SavedRecordRepository
import com.example.data.prefs.SettingsDataStore
import com.example.data.telegram.TelegramClientManager
import com.example.domain.model.AppSettings
import com.example.domain.model.BotCommand
import com.example.domain.model.ConnectionState
import com.example.domain.model.FieldMapping
import com.example.domain.model.FloatingBubbleState
import com.example.domain.model.PermissionStatus
import com.example.domain.model.SavedRecord
import com.example.domain.model.TelegramCredentials
import com.example.domain.model.ThemeMode
import com.example.service.FloatingBubbleService
import com.example.service.HandBotAccessibilityService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
class MainViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsDataStore: SettingsDataStore,
    private val telegramClientManager: TelegramClientManager,
    private val coordinator: AutomationCoordinator,
    private val savedRecordRepository: SavedRecordRepository
) : ViewModel() {

    val settings: StateFlow<AppSettings> = settingsDataStore.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    val themeMode: StateFlow<ThemeMode> = settings
        .map { it.themeMode }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ThemeMode.SYSTEM)

    val credentials: StateFlow<TelegramCredentials> = settingsDataStore.credentialsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TelegramCredentials())

    val connectionState: StateFlow<ConnectionState> = telegramClientManager.connectionState
    val floodWaitSeconds: StateFlow<Int> = telegramClientManager.floodWaitSeconds
    val bubbleState: StateFlow<FloatingBubbleState> = coordinator.state

    private val _permissions = MutableStateFlow(PermissionHelper.checkAll(context))
    val permissions: StateFlow<PermissionStatus> = _permissions.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    val savedRecords: StateFlow<List<SavedRecord>> = combine(
        savedRecordRepository.allRecords,
        _searchQuery
    ) { records, query ->
        val q = query.trim().lowercase()
        if (q.isEmpty()) records
        else records.filter { record ->
            record.rollNumber.lowercase().contains(q) ||
                record.sentClipboardText.lowercase().contains(q) ||
                record.fields.any {
                    it.label.lowercase().contains(q) || it.value.lowercase().contains(q)
                }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val totalSavedCount: StateFlow<Int> = savedRecordRepository.totalCount
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private val _toastEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toastEvents: SharedFlow<String> = _toastEvents.asSharedFlow()

    init {
        refreshPermissions()
        // Keep Accessibility connected/disconnected status live without waiting for ON_RESUME.
        viewModelScope.launch {
            HandBotAccessibilityService.isConnected.collect {
                refreshPermissions()
            }
        }
        // Auto-initialize TDLib if encrypted API keys are already saved locally.
        viewModelScope.launch {
            settingsDataStore.credentialsFlow.collect { creds ->
                if (creds.hasApiKeys && telegramClientManager.connectionState.value is ConnectionState.Idle) {
                    telegramClientManager.ensureStarted()
                }
            }
        }
    }

    fun refreshPermissions() {
        _permissions.value = PermissionHelper.checkAll(context)
    }

    fun startOrStopBubble() {
        refreshPermissions()
        val running = bubbleState.value.isRunning
        if (running) {
            FloatingBubbleService.stop(context)
            emitMessage("Floating bubble stopped")
        } else {
            if (!permissions.value.overlayGranted) {
                emitMessage("Enable 'Display over other apps' permission first")
                return
            }
            FloatingBubbleService.start(context)
            emitMessage("Floating bubble started")
        }
    }

    fun saveApiKeysAndConnect(apiIdText: String, apiHash: String, phone: String) {
        val apiId = apiIdText.trim().toIntOrNull() ?: 0
        if (apiId <= 0) {
            emitMessage("Enter a valid numeric Telegram API ID")
            return
        }
        if (apiHash.trim().length < 16) {
            emitMessage("Enter a valid Telegram API Hash")
            return
        }
        viewModelScope.launch {
            runCatching {
                telegramClientManager.startWithCredentials(apiId, apiHash, phone)
            }.onFailure {
                emitMessage(it.message ?: "Failed to save credentials")
            }
        }
    }

    fun submitPhone(phone: String) {
        viewModelScope.launch {
            runCatching { telegramClientManager.submitPhoneNumber(phone) }
                .onFailure { emitMessage(it.message ?: "Failed to send phone number") }
        }
    }

    fun submitCode(code: String) {
        viewModelScope.launch {
            runCatching { telegramClientManager.submitAuthCode(code) }
                .onFailure { emitMessage(it.message ?: "Failed to verify code") }
        }
    }

    fun submitPassword(password: String) {
        viewModelScope.launch {
            runCatching { telegramClientManager.submitPassword(password) }
                .onFailure { emitMessage(it.message ?: "Password verification failed") }
        }
    }

    fun logoutTelegram() {
        viewModelScope.launch {
            telegramClientManager.logout()
            emitMessage("Logged out and local session cleared")
        }
    }

    fun updateBotUsername(username: String) {
        viewModelScope.launch {
            settingsDataStore.updateBotUsername(username)
            telegramClientManager.invalidateBotCache()
            emitMessage("Target bot updated")
        }
    }

    fun updateThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsDataStore.updateThemeMode(mode) }
    }

    fun updateBubbleSizeDp(sizeDp: Int) {
        viewModelScope.launch { settingsDataStore.updateBubbleSizeDp(sizeDp) }
    }

    fun updateSpecialCommands(search: String, inbox: String, cancel: String, confirm: String) {
        viewModelScope.launch {
            settingsDataStore.updateSpecialCommands(search, inbox, cancel, confirm)
            emitMessage("Action commands saved")
        }
    }

    fun addBotCommand(label: String, text: String) {
        if (text.isBlank()) return
        viewModelScope.launch {
            val next = settings.value.botCommands + BotCommand(
                id = UUID.randomUUID().toString(),
                label = label.trim().ifBlank { text.trim() },
                text = text.trim()
            )
            settingsDataStore.updateBotCommands(next)
            emitMessage("Command added")
        }
    }

    fun updateBotCommand(id: String, label: String, text: String) {
        if (text.isBlank()) return
        viewModelScope.launch {
            val next = settings.value.botCommands.map { cmd ->
                if (cmd.id == id) cmd.copy(label = label.trim().ifBlank { text.trim() }, text = text.trim())
                else cmd
            }
            settingsDataStore.updateBotCommands(next)
            emitMessage("Command updated")
        }
    }

    fun deleteBotCommand(id: String) {
        viewModelScope.launch {
            val next = settings.value.botCommands.filterNot { it.id == id }
            settingsDataStore.updateBotCommands(next)
        }
    }

    fun moveBotCommand(id: String, moveUp: Boolean) {
        viewModelScope.launch {
            val list = settings.value.botCommands.toMutableList()
            val index = list.indexOfFirst { it.id == id }
            if (index < 0) return@launch
            val targetIndex = if (moveUp) index - 1 else index + 1
            if (targetIndex !in list.indices) return@launch
            val item = list.removeAt(index)
            list.add(targetIndex, item)
            settingsDataStore.updateBotCommands(list)
        }
    }

    fun addFieldMapping(botLabel: String, keywords: List<String>) {
        val cleanedLabel = botLabel.trim()
        val cleanedKeywords = keywords.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanedLabel.isEmpty() || cleanedKeywords.isEmpty()) return
        viewModelScope.launch {
            val next = settings.value.fieldMappings + FieldMapping(
                id = UUID.randomUUID().toString(),
                botLabel = cleanedLabel,
                screenKeywords = cleanedKeywords
            )
            settingsDataStore.updateFieldMappings(next)
            emitMessage("Mapping added")
        }
    }

    fun updateFieldMapping(id: String, botLabel: String, keywords: List<String>) {
        val cleanedLabel = botLabel.trim()
        val cleanedKeywords = keywords.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanedLabel.isEmpty() || cleanedKeywords.isEmpty()) return
        viewModelScope.launch {
            val next = settings.value.fieldMappings.map { mapping ->
                if (mapping.id == id) mapping.copy(botLabel = cleanedLabel, screenKeywords = cleanedKeywords)
                else mapping
            }
            settingsDataStore.updateFieldMappings(next)
            emitMessage("Mapping updated")
        }
    }

    fun deleteFieldMapping(id: String) {
        viewModelScope.launch {
            val next = settings.value.fieldMappings.filterNot { it.id == id }
            settingsDataStore.updateFieldMappings(next)
        }
    }

    fun resetFieldMappings() {
        viewModelScope.launch {
            settingsDataStore.resetFieldMappingsToDefault()
            emitMessage("Default mappings restored")
        }
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun copyText(label: String, value: String) {
        coordinator.copyToClipboard(label, value)
        emitMessage("Copied $label")
    }

    fun copyRecord(record: SavedRecord) {
        val formatted = savedRecordRepository.formatRecordForCopy(record)
        coordinator.copyToClipboard("Hand Bot Record", formatted)
        emitMessage("Record copied")
    }

    fun copyAllAsTsv() {
        val list = savedRecords.value
        if (list.isEmpty()) {
            emitMessage("No records to copy")
            return
        }
        val tsv = savedRecordRepository.formatAllAsTsv(list)
        coordinator.copyToClipboard("Hand Bot Spreadsheet Rows", tsv)
        emitMessage("Copied ${list.size} row(s) as TSV")
    }

    fun deleteRecord(id: Long) {
        viewModelScope.launch {
            savedRecordRepository.deleteById(id)
            emitMessage("Record deleted")
        }
    }

    fun clearAllRecords() {
        viewModelScope.launch {
            savedRecordRepository.clearAll()
            emitMessage("All saved records cleared")
        }
    }

    fun showMessage(message: String) {
        emitMessage(message)
    }

    private fun emitMessage(message: String) {
        _toastEvents.tryEmit(message)
    }
}
