package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SavedRecordDao {
    @Query("SELECT * FROM saved_records ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<SavedRecordEntity>>

    @Query("SELECT COUNT(*) FROM saved_records")
    fun observeCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: SavedRecordEntity): Long

    @Query("DELETE FROM saved_records WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM saved_records")
    suspend fun deleteAll()
}
