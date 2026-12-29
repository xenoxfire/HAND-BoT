package com.example.data.prefs

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.core.security.KeystoreCrypto
import com.example.domain.model.ActiveAutoPasteSession
import com.example.domain.model.AppSettings
import com.example.domain.model.BotCommand
import com.example.domain.model.FieldMapping
import com.example.domain.model.TelegramCredentials
import com.example.domain.model.ThemeMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

private val Context.handBotDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "hand_bot_preferences"
)

@Serializable
private data class StoredCredentials(
    val apiId: Int = 0,
    val apiHash: String = "",
    val phoneNumber: String = ""
)

@Singleton
class SettingsDataStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val crypto: KeystoreCrypto,
    private val json: Json
) {
    private object Keys {
        val BOT_USERNAME = stringPreferencesKey("bot_username")
        val BOT_COMMANDS = stringPreferencesKey("bot_commands_json")
        val SEARCH_COMMAND = stringPreferencesKey("search_command")
        val INBOX_COMMAND = stringPreferencesKey("inbox_command")
        val CANCEL_COMMAND = stringPreferencesKey("cancel_command")
        val CONFIRM_COMMAND = stringPreferencesKey("confirm_command")
        val FIELD_MAPPINGS = stringPreferencesKey("field_mappings_json")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val BUBBLE_SIZE_DP = intPreferencesKey("bubble_size_dp")
        val ENCRYPTED_CREDENTIALS = stringPreferencesKey("encrypted_telegram_credentials")
        val ENCRYPTED_TDLIB_DB_KEY = stringPreferencesKey("encrypted_tdlib_db_key")
        val ENCRYPTED_ACTIVE_SESSION = stringPreferencesKey("encrypted_active_auto_paste_session")
    }

    val settingsFlow: Flow<AppSettings> = context.handBotDataStore.data.map { prefs ->
        val commands = prefs[Keys.BOT_COMMANDS]?.let { raw ->
            runCatching {
                json.decodeFromString(ListSerializer(BotCommand.serializer()), raw)
            }.getOrNull()
        } ?: AppSettings.defaultBotCommands()

        val mappings = prefs[Keys.FIELD_MAPPINGS]?.let { raw ->
            runCatching {
                json.decodeFromString(ListSerializer(FieldMapping.serializer()), raw)
            }.getOrNull()
        } ?: AppSettings.defaultFieldMappings()

        val themeMode = prefs[Keys.THEME_MODE]?.let { raw ->
            runCatching { ThemeMode.valueOf(raw) }.getOrNull()
        } ?: ThemeMode.SYSTEM

        val bubbleSizeDp = (prefs[Keys.BUBBLE_SIZE_DP] ?: AppSettings.DEFAULT_BUBBLE_SIZE_DP)
            .coerceIn(AppSettings.MIN_BUBBLE_SIZE_DP, AppSettings.MAX_BUBBLE_SIZE_DP)

        AppSettings(
            botUsername = prefs[Keys.BOT_USERNAME].orEmpty(),
            botCommands = commands,
            searchCommand = prefs[Keys.SEARCH_COMMAND].orEmpty(),
            inboxCommand = prefs[Keys.INBOX_COMMAND].orEmpty(),
            cancelCommand = prefs[Keys.CANCEL_COMMAND].orEmpty(),
            confirmCommand = prefs[Keys.CONFIRM_COMMAND].orEmpty(),
            fieldMappings = mappings,
            themeMode = themeMode,
            bubbleSizeDp = bubbleSizeDp
        )
    }

    val credentialsFlow: Flow<TelegramCredentials> = context.handBotDataStore.data.map { prefs ->
        val encrypted = prefs[Keys.ENCRYPTED_CREDENTIALS] ?: return@map TelegramCredentials()
        runCatching {
            val raw = crypto.decrypt(encrypted)
            val stored = json.decodeFromString(StoredCredentials.serializer(), raw)
            TelegramCredentials(
                apiId = stored.apiId,
                apiHash = stored.apiHash,
                phoneNumber = stored.phoneNumber
            )
        }.getOrDefault(TelegramCredentials())
    }

    suspend fun getOrCreateTdlibEncryptionKey(): ByteArray {
        val current = context.handBotDataStore.data.first()[Keys.ENCRYPTED_TDLIB_DB_KEY]
        if (current != null) {
            val decoded = runCatching {
                crypto.decryptBytes(Base64.decode(current, Base64.NO_WRAP))
            }.getOrNull()
            if (decoded != null && decoded.size == 32) {
                return decoded
            }
        }
        val freshKey = crypto.generateRandomKey(32)
        val encryptedBase64 = Base64.encodeToString(crypto.encryptBytes(freshKey), Base64.NO_WRAP)
        context.handBotDataStore.edit { prefs ->
            prefs[Keys.ENCRYPTED_TDLIB_DB_KEY] = encryptedBase64
        }
        return freshKey
    }

    suspend fun saveCredentials(credentials: TelegramCredentials) {
        val stored = StoredCredentials(
            apiId = credentials.apiId,
            apiHash = credentials.apiHash.trim(),
            phoneNumber = credentials.phoneNumber.trim()
        )
        val encrypted = crypto.encrypt(json.encodeToString(StoredCredentials.serializer(), stored))
        context.handBotDataStore.edit { prefs ->
            prefs[Keys.ENCRYPTED_CREDENTIALS] = encrypted
        }
    }

    suspend fun clearCredentials() {
        context.handBotDataStore.edit { prefs ->
            prefs.remove(Keys.ENCRYPTED_CREDENTIALS)
            prefs.remove(Keys.ENCRYPTED_TDLIB_DB_KEY)
        }
    }

    suspend fun updateBotUsername(username: String) {
        val cleaned = username.trim().removePrefix("@").trim()
        context.handBotDataStore.edit { prefs ->
            prefs[Keys.BOT_USERNAME] = cleaned
        }
    }

    suspend fun updateBotCommands(commands: List<BotCommand>) {
        val encoded = json.encodeToString(ListSerializer(BotCommand.serializer()), commands)
        context.handBotDataStore.edit { prefs ->
            prefs[Keys.BOT_COMMANDS] = encoded
        }
    }

    suspend fun updateSpecialCommands(
        search: String,
        inbox: String,
        cancel: String,
        confirm: String
    ) {
        context.handBotDataStore.edit { prefs ->
            prefs[Keys.SEARCH_COMMAND] = search.trim()
            prefs[Keys.INBOX_COMMAND] = inbox.trim()
            prefs[Keys.CANCEL_COMMAND] = cancel.trim()
            prefs[Keys.CONFIRM_COMMAND] = confirm.trim()
        }
    }

    suspend fun updateFieldMappings(mappings: List<FieldMapping>) {
        val encoded = json.encodeToString(ListSerializer(FieldMapping.serializer()), mappings)
        context.handBotDataStore.edit { prefs ->
            prefs[Keys.FIELD_MAPPINGS] = encoded
        }
    }

    suspend fun resetFieldMappingsToDefault() {
        updateFieldMappings(AppSettings.defaultFieldMappings())
    }

    suspend fun updateThemeMode(mode: ThemeMode) {
        context.handBotDataStore.edit { prefs ->
            prefs[Keys.THEME_MODE] = mode.name
        }
    }

    suspend fun updateBubbleSizeDp(sizeDp: Int) {
        val clamped = sizeDp.coerceIn(AppSettings.MIN_BUBBLE_SIZE_DP, AppSettings.MAX_BUBBLE_SIZE_DP)
        context.handBotDataStore.edit { prefs ->
            prefs[Keys.BUBBLE_SIZE_DP] = clamped
        }
    }

    suspend fun saveActiveSession(session: ActiveAutoPasteSession) {
        val encoded = json.encodeToString(ActiveAutoPasteSession.serializer(), session)
        val encrypted = crypto.encrypt(encoded)
        context.handBotDataStore.edit { prefs ->
            prefs[Keys.ENCRYPTED_ACTIVE_SESSION] = encrypted
        }
    }

    suspend fun loadActiveSession(): ActiveAutoPasteSession? {
        val encrypted = context.handBotDataStore.data.first()[Keys.ENCRYPTED_ACTIVE_SESSION]
            ?: return null
        return runCatching {
            val raw = crypto.decrypt(encrypted)
            json.decodeFromString(ActiveAutoPasteSession.serializer(), raw)
        }.getOrNull()
    }

    suspend fun clearActiveSession() {
        context.handBotDataStore.edit { prefs ->
            prefs.remove(Keys.ENCRYPTED_ACTIVE_SESSION)
        }
    }
}
