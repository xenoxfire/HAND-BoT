package com.example.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Stores each saved record as an Android Keystore AES-256-GCM encrypted blob.
 * No captured field values, roll numbers, or sent texts are stored in plaintext.
 */
@Entity(tableName = "saved_records")
data class SavedRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val createdAt: Long,
    val encryptedPayload: String
)
