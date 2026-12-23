package com.parthmule.transcriber.storage

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE transcripts ADD COLUMN summaryText TEXT")
        db.execSQL("ALTER TABLE transcripts ADD COLUMN actionItemsJson TEXT")
        db.execSQL("ALTER TABLE transcripts ADD COLUMN suggestedTitle TEXT")
        db.execSQL("ALTER TABLE transcripts ADD COLUMN summaryModelId TEXT")
        db.execSQL("ALTER TABLE transcripts ADD COLUMN summaryCost REAL")
        db.execSQL("ALTER TABLE transcripts ADD COLUMN translatedText TEXT")
        db.execSQL("ALTER TABLE transcripts ADD COLUMN translatedLanguage TEXT")
    }
}

@Database(
    entities = [TranscriptEntity::class, TranscriptChunkEntity::class],
    version = 2,
    exportSchema = false,
)
abstract class TranscriptDatabase : RoomDatabase() {
    abstract fun transcriptDao(): TranscriptDao

    companion object {
        @Volatile
        private var instance: TranscriptDatabase? = null

        fun getInstance(context: Context): TranscriptDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    TranscriptDatabase::class.java,
                    "transcriber.db",
                ).addMigrations(MIGRATION_1_2).build().also { instance = it }
            }
        }
    }
}
