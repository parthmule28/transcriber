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

internal val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE transcripts ADD COLUMN speakerNamesJson TEXT")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS transcript_segments (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "jobId TEXT NOT NULL, segmentIndex INTEGER NOT NULL, startSeconds REAL NOT NULL, " +
                "endSeconds REAL NOT NULL, speakerId TEXT, text TEXT NOT NULL, " +
                "FOREIGN KEY(jobId) REFERENCES transcripts(id) ON UPDATE NO ACTION ON DELETE CASCADE)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_transcript_segments_jobId_segmentIndex " +
                "ON transcript_segments(jobId, segmentIndex)",
        )
    }
}

@Database(
    entities = [TranscriptEntity::class, TranscriptChunkEntity::class, TranscriptSegmentEntity::class],
    version = 3,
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
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3).build().also { instance = it }
            }
        }
    }
}
