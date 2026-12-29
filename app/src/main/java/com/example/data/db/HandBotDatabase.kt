package com.example.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [SavedRecordEntity::class],
    version = 1,
    exportSchema = false
)
abstract class HandBotDatabase : RoomDatabase() {
    abstract fun savedRecordDao(): SavedRecordDao
}
