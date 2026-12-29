package com.example.domain.model

/**
 * Separate in-memory record buffer that accumulates captured fields, roll number, and sent
 * clipboard text across 🤖, 🔍, 📬, 📨, and bot edits until ✅ (save) or ❌ (discard).
 * Keeping this separate from the bubble's displayed chips ensures 🔍/📬 never erase saved fields.
 */
class SessionRecordBuffer {

    data class Snapshot(
        val fields: List<CapturedField>,
        val rollNumber: String,
        val sentClipboardText: String
    ) {
        val isEmpty: Boolean
            get() = fields.isEmpty() && rollNumber.isBlank() && sentClipboardText.isBlank()
    }

    private val lock = Any()
    private val fields = mutableListOf<CapturedField>()
    private var rollNumber: String = ""
    private var sentClipboardText: String = ""

    fun mergeFields(incoming: List<CapturedField>) {
        if (incoming.isEmpty()) return
        synchronized(lock) {
            for (field in incoming) {
                val normalField = if (field.isRollNumber) field.copy(isRollNumber = false) else field
                val idx = fields.indexOfFirst { it.label.equals(normalField.label, ignoreCase = true) }
                if (idx >= 0) {
                    fields[idx] = normalField
                } else {
                    fields.add(normalField)
                }
            }
        }
    }

    fun updateRollNumber(roll: String) {
        val trimmed = roll.trim()
        if (trimmed.isEmpty()) return
        synchronized(lock) {
            rollNumber = trimmed
        }
    }

    fun updateSentClipboardText(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        synchronized(lock) {
            sentClipboardText = trimmed
        }
    }

    fun snapshot(): Snapshot = synchronized(lock) {
        Snapshot(
            fields = fields.toList(),
            rollNumber = rollNumber,
            sentClipboardText = sentClipboardText
        )
    }

    fun clear() = synchronized(lock) {
        fields.clear()
        rollNumber = ""
        sentClipboardText = ""
    }
}
