package com.example.data.telegram

import android.content.Context
import android.os.Build
import com.example.data.prefs.SettingsDataStore
import com.example.domain.model.CapturedField
import com.example.domain.model.ConnectionState
import com.example.domain.model.TelegramCredentials
import com.example.domain.parser.MonospaceParser
import com.example.domain.parser.MonospaceSpan
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class BotReply(
    val messageId: Long,
    val chatId: Long,
    val rawText: String,
    val capturedFields: List<CapturedField>,
    val rollNumber: String?,
    val timestampMillis: Long,
    val isEdit: Boolean = false
)

class TelegramFloodWaitException(
    val retryAfterSeconds: Int,
    message: String
) : Exception(message)

class TelegramException(
    val code: Int,
    message: String
) : Exception(message)

/**
 * Manages a real TDLib user session (never Bot API).
 * Encrypts the local TDLib database with a 32-byte key stored via Android Keystore.
 * Strictly routes commands to the configured target bot username and ignores all other chats.
 */
@Singleton
class TelegramClientManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsDataStore: SettingsDataStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _floodWaitSeconds = MutableStateFlow(0)
    val floodWaitSeconds: StateFlow<Int> = _floodWaitSeconds.asStateFlow()

    private val _botReplies = MutableSharedFlow<BotReply>(extraBufferCapacity = 64)
    val botReplies: SharedFlow<BotReply> = _botReplies.asSharedFlow()

    private val waiterRegistry = ReplyWaiterRegistry()

    @Volatile
    private var client: Client? = null

    @Volatile
    private var pendingCredentials: TelegramCredentials? = null

    @Volatile
    private var cachedBotUsername: String = ""

    @Volatile
    private var cachedBotChatId: Long = 0L

    @Volatile
    private var isAuthorized: Boolean = false

    private var floodWaitJob: Job? = null
    private var initialized: Boolean = false

    @Synchronized
    fun ensureStarted() {
        if (initialized && client != null) return
        _connectionState.value = ConnectionState.Initializing

        try {
            runCatching { Client.execute(TdApi.SetLogVerbosityLevel(0)) }
            val created = Client.create(
                { result -> handleUpdate(result) },
                null,
                null
            )
            client = created
            initialized = true
        } catch (e: UnsatisfiedLinkError) {
            _connectionState.value = ConnectionState.LibraryUnavailable(
                "TDLib native binary failed to load on this device architecture (${Build.SUPPORTED_ABIS.joinToString()}): ${e.message}"
            )
        } catch (t: Throwable) {
            _connectionState.value = ConnectionState.Error(
                t.message ?: "Failed to initialize TDLib client."
            )
        }
    }

    suspend fun startWithCredentials(apiId: Int, apiHash: String, phoneNumber: String = "") {
        require(apiId > 0) { "Enter a valid numeric Telegram API ID from my.telegram.org." }
        require(apiHash.trim().length >= 16) { "Enter a valid Telegram API Hash from my.telegram.org." }

        val creds = TelegramCredentials(
            apiId = apiId,
            apiHash = apiHash.trim(),
            phoneNumber = phoneNumber.trim()
        )
        pendingCredentials = creds
        settingsDataStore.saveCredentials(creds)
        ensureStarted()

        val state = _connectionState.value
        if (state is ConnectionState.WaitCredentials && client != null) {
            sendTdlibParameters(creds)
        } else if (state is ConnectionState.WaitPhoneNumber && phoneNumber.isNotBlank()) {
            submitPhoneNumber(phoneNumber)
        }
    }

    suspend fun submitPhoneNumber(phone: String) {
        val cleaned = phone.trim()
        require(cleaned.length >= 6) { "Enter your full phone number including country code (e.g. +919876543210)." }

        val existing = settingsDataStore.credentialsFlow.first()
        settingsDataStore.saveCredentials(existing.copy(phoneNumber = cleaned))
        _connectionState.value = ConnectionState.LoggingIn

        try {
            sendRequest(TdApi.SetAuthenticationPhoneNumber(cleaned, null))
        } catch (e: TelegramFloodWaitException) {
            startFloodWaitCountdown(e.retryAfterSeconds, e.message ?: "FloodWait")
        } catch (e: Throwable) {
            _connectionState.value = ConnectionState.Error(e.message ?: "Failed to send phone number.")
        }
    }

    suspend fun submitAuthCode(code: String) {
        val cleaned = code.trim()
        require(cleaned.isNotEmpty()) { "Enter the verification code sent by Telegram." }
        _connectionState.value = ConnectionState.LoggingIn
        try {
            sendRequest(TdApi.CheckAuthenticationCode(cleaned))
        } catch (e: TelegramFloodWaitException) {
            startFloodWaitCountdown(e.retryAfterSeconds, e.message ?: "FloodWait")
        } catch (e: Throwable) {
            _connectionState.value = ConnectionState.Error(e.message ?: "Invalid authentication code.")
        }
    }

    suspend fun submitPassword(password: String) {
        require(password.isNotEmpty()) { "Enter your 2-step verification password." }
        _connectionState.value = ConnectionState.LoggingIn
        try {
            sendRequest(TdApi.CheckAuthenticationPassword(password))
        } catch (e: TelegramFloodWaitException) {
            startFloodWaitCountdown(e.retryAfterSeconds, e.message ?: "FloodWait")
        } catch (e: Throwable) {
            _connectionState.value = ConnectionState.Error(e.message ?: "Invalid 2-step password.")
        }
    }

    suspend fun logout() {
        cachedBotChatId = 0L
        cachedBotUsername = ""
        isAuthorized = false
        waiterRegistry.cancelActiveWaiter()
        floodWaitJob?.cancel()
        _floodWaitSeconds.value = 0

        val currentClient = client
        if (currentClient == null) {
            settingsDataStore.clearCredentials()
            _connectionState.value = ConnectionState.WaitCredentials
            return
        }

        _connectionState.value = ConnectionState.LoggingOut
        try {
            sendRequest(TdApi.LogOut())
        } catch (_: Throwable) {
            // Proceed to clear local keys even if server logout errors out.
        } finally {
            settingsDataStore.clearCredentials()
            runCatching { File(context.filesDir, "tdlib").deleteRecursively() }
        }
    }

    /**
     * Sends a text command strictly to the configured target bot username and waits indefinitely
     * for a reply strictly newer than the sent message ID. Cancelled only by ❌ or bubble stop.
     * Never resends a command automatically.
     */
    suspend fun sendCommandAndAwaitReply(
        commandText: String,
        targetBotUsername: String
    ): BotReply {
        val cleanedBot = targetBotUsername.trim().removePrefix("@").trim()
        if (cleanedBot.isBlank()) {
            throw TelegramException(400, "Set the target bot username in Settings first.")
        }
        if (!isAuthorized) {
            throw TelegramException(401, "Log in to Telegram on the Home or Settings screen first.")
        }
        val activeFlood = _floodWaitSeconds.value
        if (activeFlood > 0) {
            throw TelegramFloodWaitException(activeFlood, "Paused for Telegram FloodWait (${activeFlood}s left).")
        }

        val chatId = resolveTargetBotChatId(cleanedBot)
        // Register waiter BEFORE calling SendMessage so an instant bot reply is never lost.
        val waiter = waiterRegistry.registerWaiter(chatId)

        try {
            val content = TdApi.InputMessageText(
                TdApi.FormattedText(commandText, emptyArray()),
                null,
                false
            )
            val sentObj = sendRequest(
                TdApi.SendMessage(
                    chatId,
                    null,
                    null,
                    null,
                    null,
                    content
                )
            )
            val sentMessageId = (sentObj as? TdApi.Message)?.id ?: 0L
            waiterRegistry.onCommandSent(waiter, sentMessageId)

            return waiter.deferred.await()
        } catch (e: CancellationException) {
            waiterRegistry.removeWaiter(waiter)
            throw e
        } catch (t: Throwable) {
            waiterRegistry.removeWaiter(waiter)
            throw t
        }
    }

    /**
     * Cancels any active command wait immediately (used by ❌ and long-press ☯).
     */
    fun cancelPendingWait() {
        waiterRegistry.cancelActiveWaiter()
    }

    fun invalidateBotCache() {
        cachedBotChatId = 0L
        cachedBotUsername = ""
    }

    private suspend fun resolveTargetBotChatId(username: String): Long {
        if (cachedBotChatId != 0L && cachedBotUsername.equals(username, ignoreCase = true)) {
            return cachedBotChatId
        }
        val result = sendRequest(TdApi.SearchPublicChat(username))
        if (result !is TdApi.Chat) {
            throw TelegramException(404, "Could not find bot @$username.")
        }
        // Ensure it is a private chat with a bot account.
        val type = result.type
        if (type is TdApi.ChatTypePrivate) {
            val userObj = runCatching { sendRequest(TdApi.GetUser(type.userId)) }.getOrNull()
            if (userObj is TdApi.User && userObj.type !is TdApi.UserTypeBot) {
                throw TelegramException(400, "@$username is not a Telegram bot account.")
            }
        } else {
            throw TelegramException(400, "@$username is not a direct bot chat.")
        }
        cachedBotUsername = username
        cachedBotChatId = result.id
        return result.id
    }

    private fun handleUpdate(obj: TdApi.Object?) {
        when (obj) {
            is TdApi.UpdateAuthorizationState -> {
                handleAuthState(obj.authorizationState)
            }
            is TdApi.UpdateMessageSendSucceeded -> {
                val msg = obj.message
                if (msg != null && cachedBotChatId != 0L && msg.chatId == cachedBotChatId) {
                    waiterRegistry.recordSentMessageId(msg.chatId, msg.id)
                }
            }
            is TdApi.UpdateNewMessage -> {
                handleNewMessage(obj.message)
            }
            is TdApi.UpdateMessageContent -> {
                handleMessageContentUpdate(obj.chatId, obj.messageId, obj.newContent)
            }
        }
    }

    private fun handleAuthState(state: TdApi.AuthorizationState?) {
        when (state) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> {
                scope.launch {
                    val creds = pendingCredentials ?: settingsDataStore.credentialsFlow.first()
                    if (creds.hasApiKeys) {
                        sendTdlibParameters(creds)
                    } else {
                        _connectionState.value = ConnectionState.WaitCredentials
                    }
                }
            }
            is TdApi.AuthorizationStateWaitPhoneNumber -> {
                isAuthorized = false
                _connectionState.value = ConnectionState.WaitPhoneNumber
            }
            is TdApi.AuthorizationStateWaitCode -> {
                isAuthorized = false
                val hint = when (val type = state.codeInfo?.type) {
                    is TdApi.AuthenticationCodeTypeTelegramMessage -> "Sent via Telegram app"
                    is TdApi.AuthenticationCodeTypeSms -> "Sent via SMS"
                    is TdApi.AuthenticationCodeTypeCall -> "Phone call code"
                    else -> "Enter verification code"
                }
                _connectionState.value = ConnectionState.WaitCode(hint)
            }
            is TdApi.AuthorizationStateWaitPassword -> {
                isAuthorized = false
                _connectionState.value = ConnectionState.WaitPassword(state.passwordHint.orEmpty())
            }
            is TdApi.AuthorizationStateReady -> {
                isAuthorized = true
                scope.launch { refreshAccountProfile() }
            }
            is TdApi.AuthorizationStateLoggingOut -> {
                isAuthorized = false
                _connectionState.value = ConnectionState.LoggingOut
            }
            is TdApi.AuthorizationStateClosing -> {
                isAuthorized = false
                _connectionState.value = ConnectionState.Initializing
            }
            is TdApi.AuthorizationStateClosed -> {
                isAuthorized = false
                client = null
                initialized = false
                _connectionState.value = ConnectionState.Closed
            }
            else -> Unit
        }
    }

    private fun handleNewMessage(message: TdApi.Message?) {
        if (message == null || message.isOutgoing) return
        val targetId = cachedBotChatId
        if (targetId == 0L || message.chatId != targetId) return

        val reply = parseMessageContent(
            chatId = message.chatId,
            messageId = message.id,
            content = message.content,
            timestampMillis = message.date.toLong() * 1000L,
            isEdit = false
        ) ?: return

        // Complete pending waiter directly (no coroutine hop or race condition).
        waiterRegistry.onIncomingReply(reply)
        // Always emit to shared flow so extra bot messages after the first reply still merge.
        _botReplies.tryEmit(reply)
    }

    private fun handleMessageContentUpdate(
        chatId: Long,
        messageId: Long,
        newContent: TdApi.MessageContent?
    ) {
        val targetId = cachedBotChatId
        if (targetId == 0L || chatId != targetId) return

        val reply = parseMessageContent(
            chatId = chatId,
            messageId = messageId,
            content = newContent,
            timestampMillis = System.currentTimeMillis(),
            isEdit = true
        ) ?: return

        // Edits never block or falsely trigger the next command waiter; emit for live merging.
        _botReplies.tryEmit(reply)
    }

    private fun parseMessageContent(
        chatId: Long,
        messageId: Long,
        content: TdApi.MessageContent?,
        timestampMillis: Long,
        isEdit: Boolean
    ): BotReply? {
        val formattedText: TdApi.FormattedText? = when (content) {
            is TdApi.MessageText -> content.text
            is TdApi.MessagePhoto -> content.caption
            is TdApi.MessageDocument -> content.caption
            is TdApi.MessageVideo -> content.caption
            else -> null
        }

        val text = formattedText?.text.orEmpty()
        val entities = formattedText?.entities.orEmpty()

        // Extract ONLY monospace entities: Code, Pre, PreCode. Ignore all other text.
        val monospaceSpans = entities.mapNotNull { entity ->
            when (entity.type) {
                is TdApi.TextEntityTypeCode,
                is TdApi.TextEntityTypePre,
                is TdApi.TextEntityTypePreCode -> MonospaceSpan(entity.offset, entity.length)
                else -> null
            }
        }

        // Keep all parsed fields as normal fields (isRollNumber = false) so numeric passwords
        // are always pasted by their mapping. 🔍/📬 explicitly read rollNumber separately.
        val parsedFields = MonospaceParser.parse(text, monospaceSpans, allowRollNumberDetection = false)
        val roll = MonospaceParser.extractRollNumber(parsedFields)

        return BotReply(
            messageId = messageId,
            chatId = chatId,
            rawText = text,
            capturedFields = parsedFields,
            rollNumber = roll,
            timestampMillis = timestampMillis,
            isEdit = isEdit
        )
    }

    private suspend fun sendTdlibParameters(creds: TelegramCredentials) {
        val tdlibRoot = File(context.filesDir, "tdlib")
        val dbDir = File(tdlibRoot, "db").apply { mkdirs() }
        val filesDir = File(tdlibRoot, "files").apply { mkdirs() }
        val encryptionKey = settingsDataStore.getOrCreateTdlibEncryptionKey()

        val parameters = TdApi.SetTdlibParameters().apply {
            useTestDc = false
            databaseDirectory = dbDir.absolutePath
            filesDirectory = filesDir.absolutePath
            databaseEncryptionKey = encryptionKey
            useFileDatabase = true
            useChatInfoDatabase = true
            useMessageDatabase = true
            useSecretChats = false
            apiId = creds.apiId
            apiHash = creds.apiHash
            systemLanguageCode = Locale.getDefault().language.ifBlank { "en" }
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android" }
            systemVersion = "Android ${Build.VERSION.RELEASE}"
            applicationVersion = "1.0"
        }

        try {
            sendRequest(parameters)
        } catch (e: TelegramFloodWaitException) {
            startFloodWaitCountdown(e.retryAfterSeconds, e.message ?: "FloodWait")
        } catch (e: Throwable) {
            _connectionState.value = ConnectionState.Error(e.message ?: "Failed to set TDLib parameters.")
        }
    }

    private suspend fun refreshAccountProfile() {
        try {
            val me = sendRequest(TdApi.GetMe())
            if (me is TdApi.User) {
                val fullName = listOf(me.firstName, me.lastName)
                    .filter { it.isNotBlank() }
                    .joinToString(" ")
                    .ifBlank { "Telegram User" }
                val handle = me.usernames?.activeUsernames?.firstOrNull().orEmpty()
                _connectionState.value = ConnectionState.Ready(
                    accountName = fullName,
                    username = handle
                )
            } else {
                _connectionState.value = ConnectionState.Ready(accountName = "Telegram User")
            }
        } catch (_: Throwable) {
            _connectionState.value = ConnectionState.Ready(accountName = "Connected")
        }
    }

    private suspend fun sendRequest(function: TdApi.Function<*>): TdApi.Object {
        val activeClient = client
            ?: throw TelegramException(503, "TDLib client is not initialized.")

        return suspendCancellableCoroutine { continuation ->
            activeClient.send(function) { result ->
                if (!continuation.isActive) return@send
                when (result) {
                    is TdApi.Error -> {
                        val floodSeconds = parseFloodWaitSeconds(result.code, result.message)
                        if (floodSeconds > 0) {
                            startFloodWaitCountdown(floodSeconds, result.message)
                            continuation.resumeWithException(
                                TelegramFloodWaitException(floodSeconds, result.message)
                            )
                        } else {
                            continuation.resumeWithException(
                                TelegramException(result.code, result.message.orEmpty())
                            )
                        }
                    }
                    null -> continuation.resumeWithException(
                        TelegramException(500, "Empty response from TDLib.")
                    )
                    else -> continuation.resume(result)
                }
            }
        }
    }

    private fun startFloodWaitCountdown(seconds: Int, message: String) {
        floodWaitJob?.cancel()
        floodWaitJob = scope.launch {
            var remaining = seconds
            while (remaining > 0) {
                _floodWaitSeconds.value = remaining
                _connectionState.value = ConnectionState.Error(
                    message = "Telegram FloodWait: wait ${remaining}s",
                    retryAfterSeconds = remaining
                )
                delay(1_000L)
                remaining--
            }
            _floodWaitSeconds.value = 0
            if (isAuthorized) {
                refreshAccountProfile()
            } else {
                _connectionState.value = ConnectionState.WaitPhoneNumber
            }
        }
    }

    companion object {
        private val RETRY_AFTER_REGEX = Regex("(?i)(?:retry after|flood_wait_?)\\s*(\\d+)")

        fun parseFloodWaitSeconds(code: Int, message: String?): Int {
            if (message.isNullOrBlank()) return 0
            val isRateLimited = code == 420 || code == 429 ||
                message.contains("FLOOD_WAIT", ignoreCase = true) ||
                message.contains("Too Many Requests", ignoreCase = true)
            if (!isRateLimited) return 0
            val match = RETRY_AFTER_REGEX.find(message)
            return match?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: Regex("\\d+").find(message)?.value?.toIntOrNull()
                ?: 0
        }
    }
}
