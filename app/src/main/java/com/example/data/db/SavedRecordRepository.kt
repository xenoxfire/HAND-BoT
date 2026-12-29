package com.example.data.db

import com.example.core.security.KeystoreCrypto
import com.example.domain.model.CapturedField
import com.example.domain.model.SavedRecord
import com.example.domain.model.SavedRecordPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SavedRecordRepository @Inject constructor(
    private val dao: SavedRecordDao,
    private val crypto: KeystoreCrypto,
    private val json: Json
) {
    val totalCount: Flow<Int> = dao.observeCount()

    val allRecords: Flow<List<SavedRecord>> = dao.observeAll()
        .map { entities ->
            entities.mapNotNull { entity -> decryptEntity(entity) }
        }
        .flowOn(Dispatchers.Default)

    suspend fun saveRecord(
        fields: List<CapturedField>,
        sentClipboardText: String,
        rollNumber: String,
        createdAt: Long = System.currentTimeMillis()
    ): Long = withContext(Dispatchers.Default) {
        val payload = SavedRecordPayload(
            fields = fields,
            sentClipboardText = sentClipboardText,
            rollNumber = rollNumber
        )
        val rawJson = json.encodeToString(SavedRecordPayload.serializer(), payload)
        val encrypted = crypto.encrypt(rawJson)
        dao.insert(
            SavedRecordEntity(
                createdAt = createdAt,
                encryptedPayload = encrypted
            )
        )
    }

    suspend fun deleteById(id: Long) {
        dao.deleteById(id)
    }

    suspend fun clearAll() {
        dao.deleteAll()
    }

    private fun decryptEntity(entity: SavedRecordEntity): SavedRecord? {
        return try {
            val rawJson = crypto.decrypt(entity.encryptedPayload)
            val payload = json.decodeFromString(SavedRecordPayload.serializer(), rawJson)
            SavedRecord(
                id = entity.id,
                createdAt = entity.createdAt,
                fields = payload.fields,
                sentClipboardText = payload.sentClipboardText,
                rollNumber = payload.rollNumber
            )
        } catch (_: Exception) {
            null
        }
    }

    fun formatRecordForCopy(record: SavedRecord): String {
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        val lines = mutableListOf<String>()
        lines.add("Date: ${formatter.format(Date(record.createdAt))}")
        if (record.rollNumber.isNotBlank()) {
            lines.add("Roll number: ${record.rollNumber}")
        }
        if (record.sentClipboardText.isNotBlank()) {
            lines.add("Sent text: ${record.sentClipboardText}")
        }
        for (field in record.fields) {
            if (field.isRollNumber && field.value == record.rollNumber) continue
            lines.add("${field.label}: ${field.value}")
        }
        return lines.joinToString("\n")
    }

    fun formatAllAsTsv(records: List<SavedRecord>): String {
        if (records.isEmpty()) return ""
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        val labelDisplayByKey = linkedMapOf<String, String>()
        records.flatMap { it.fields }
            .filterNot { it.isRollNumber }
            .forEach { field ->
                val key = field.label.trim().lowercase(Locale.ROOT)
                if (key.isNotEmpty() && !labelDisplayByKey.containsKey(key)) {
                    labelDisplayByKey[key] = field.label.trim()
                }
            }

        val header = buildList {
            add("Date & Time")
            add("Roll Number")
            add("Sent Text")
            addAll(labelDisplayByKey.values)
        }

        val rows = records.map { record ->
            val fieldMap = record.fields.associate { it.label.trim().lowercase(Locale.ROOT) to it.value }
            buildList {
                add(sanitizeCell(formatter.format(Date(record.createdAt))))
                add(sanitizeCell(record.rollNumber))
                add(sanitizeCell(record.sentClipboardText))
                for (key in labelDisplayByKey.keys) {
                    add(sanitizeCell(fieldMap[key].orEmpty()))
                }
            }.joinToString("\t")
        }

        return (listOf(header.joinToString("\t")) + rows).joinToString("\n")
    }

    private fun sanitizeCell(value: String): String {
        return value.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()
    }
}
