package com.example.di

import android.content.Context
import androidx.room.Room
import com.example.data.db.HandBotDatabase
import com.example.data.db.SavedRecordDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): HandBotDatabase {
        return Room.databaseBuilder(
            context,
            HandBotDatabase::class.java,
            "hand_bot_encrypted.db"
        ).build()
    }

    @Provides
    @Singleton
    fun provideSavedRecordDao(database: HandBotDatabase): SavedRecordDao {
        return database.savedRecordDao()
    }
}
