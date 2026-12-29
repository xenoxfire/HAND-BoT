package com.example.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK
}

@Serializable
data class BotCommand(
    val id: String,
    val label: String,
    val text: String
)

@Serializable
data class FieldMapping(
    val id: String,
    val botLabel: String,
    val screenKeywords: List<String>
)

@Serializable
data class CapturedField(
    val label: String,
    val value: String,
    val isRollNumber: Boolean = false
)

@Serializable
data class SavedRecordPayload(
    val fields: List<CapturedField> = emptyList(),
    val sentClipboardText: String = "",
    val rollNumber: String = ""
)

data class SavedRecord(
    val id: Long,
    val createdAt: Long,
    val fields: List<CapturedField>,
    val sentClipboardText: String,
    val rollNumber: String
)

data class TelegramCredentials(
    val apiId: Int = 0,
    val apiHash: String = "",
    val phoneNumber: String = ""
) {
    val hasApiKeys: Boolean get() = apiId > 0 && apiHash.isNotBlank()
}

data class AppSettings(
    val botUsername: String = "",
    val botCommands: List<BotCommand> = defaultBotCommands(),
    val searchCommand: String = "",
    val inboxCommand: String = "",
    val cancelCommand: String = "",
    val confirmCommand: String = "",
    val fieldMappings: List<FieldMapping> = defaultFieldMappings(),
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val bubbleSizeDp: Int = DEFAULT_BUBBLE_SIZE_DP
) {
    companion object {
        const val MIN_BUBBLE_SIZE_DP = 32
        const val MAX_BUBBLE_SIZE_DP = 64
        const val DEFAULT_BUBBLE_SIZE_DP = 48

        fun defaultBotCommands(): List<BotCommand> = emptyList()

        fun defaultFieldMappings(): List<FieldMapping> = listOf(
            FieldMapping(
                id = "map_first_name",
                botLabel = "First name",
                screenKeywords = listOf("Name", "Full name", "First name")
            ),
            FieldMapping(
                id = "map_login",
                botLabel = "Login",
                screenKeywords = listOf("Username", "User name")
            ),
            FieldMapping(
                id = "map_password",
                botLabel = "Password",
                screenKeywords = listOf("Password")
            )
        )
    }
}

sealed interface ConnectionState {
    data object Idle : ConnectionState
    data object Initializing : ConnectionState
    data object WaitCredentials : ConnectionState
    data object WaitPhoneNumber : ConnectionState
    data class WaitCode(val hint: String = "") : ConnectionState
    data class WaitPassword(val passwordHint: String = "") : ConnectionState
    data object LoggingIn : ConnectionState
    data class Ready(val accountName: String, val username: String = "") : ConnectionState
    data object LoggingOut : ConnectionState
    data object Closed : ConnectionState
    data class LibraryUnavailable(val reason: String) : ConnectionState
    data class Error(val message: String, val retryAfterSeconds: Int = 0) : ConnectionState
}

enum class BubbleActionType {
    TOTP,
    RUN_LIST,
    SEARCH,
    INBOX,
    SEND_CLIPBOARD,
    CANCEL,
    CONFIRM
}

enum class SecondaryBubbleButton {
    NONE,
    CANCEL,
    CONFIRM
}

data class TotpDisplay(
    val code: String,
    val remainingSeconds: Int,
    val secret: String
)

data class BubbleChip(
    val id: String,
    val label: String,
    val value: String,
    val isRollNumber: Boolean = false,
    val isTotp: Boolean = false,
    val totpRemainingSeconds: Int = 0
)

data class FloatingBubbleState(
    val isRunning: Boolean = false,
    val isBusy: Boolean = false,
    val activeAction: BubbleActionType? = null,
    val spinningAction: BubbleActionType? = null,
    val secondaryButton: SecondaryBubbleButton = SecondaryBubbleButton.NONE,
    val queuedCount: Int = 0,
    val chips: List<BubbleChip> = emptyList(),
    val capturedFields: List<CapturedField> = emptyList(),
    val activeRollNumber: String = "",
    val lastSentClipboardText: String = "",
    val totpDisplay: TotpDisplay? = null,
    val statusMessage: String? = null,
    val isError: Boolean = false,
    val floodWaitSeconds: Int = 0,
    val captureSessionId: Long = 0L,
    val runSequenceId: Long = 0L,
    val pastedKeysForSession: Set<String> = emptySet(),
    val rollNumberPastedForSession: Boolean = false
)

@Serializable
data class ActiveAutoPasteSession(
    val capturedFields: List<CapturedField> = emptyList(),
    val activeRollNumber: String = "",
    val lastSentClipboardText: String = "",
    val pastedKeysForSession: Set<String> = emptySet(),
    val rollNumberPastedForSession: Boolean = false,
    val captureSessionId: Long = 0L,
    val runSequenceId: Long = 0L,
    val rollOnlyDisplayMode: Boolean = false,
    val secondaryButtonName: String = SecondaryBubbleButton.NONE.name
)

data class PermissionStatus(
    val overlayGranted: Boolean = false,
    val accessibilityEnabled: Boolean = false,
    val accessibilityConnected: Boolean = false,
    val notificationsGranted: Boolean = true
) {
    val accessibilityReady: Boolean get() = accessibilityEnabled && accessibilityConnected
    val allCoreGranted: Boolean get() = overlayGranted && accessibilityReady
}
