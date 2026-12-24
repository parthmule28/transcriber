package com.parthmule.transcriber.storage

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class MigrationTest {
    private fun sqlOf(migration: Migration): List<String> {
        val statements = mutableListOf<String>()
        val db = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            check(method.name == "execSQL" && args.size == 1) { "unexpected ${method.name}" }
            statements += args[0] as String
            null
        } as SupportSQLiteDatabase
        migration.migrate(db)
        return statements
    }

    @Test
    fun migration1To2_onlyAddsNullableColumns() {
        assertEquals(1, MIGRATION_1_2.startVersion)
        assertEquals(2, MIGRATION_1_2.endVersion)
        assertEquals(
            listOf(
                "ALTER TABLE transcripts ADD COLUMN summaryText TEXT",
                "ALTER TABLE transcripts ADD COLUMN actionItemsJson TEXT",
                "ALTER TABLE transcripts ADD COLUMN suggestedTitle TEXT",
                "ALTER TABLE transcripts ADD COLUMN summaryModelId TEXT",
                "ALTER TABLE transcripts ADD COLUMN summaryCost REAL",
                "ALTER TABLE transcripts ADD COLUMN translatedText TEXT",
                "ALTER TABLE transcripts ADD COLUMN translatedLanguage TEXT",
            ),
            sqlOf(MIGRATION_1_2),
        )
    }

    /** Room refuses to open a migrated database whose columns differ from the entity. */
    @Test
    fun migratedColumns_matchTheEntity() {
        val versionOne = mapOf(
            "id" to "TEXT", "title" to "TEXT", "cachedAudioPath" to "TEXT", "durationSeconds" to "REAL",
            "modelId" to "TEXT", "status" to "TEXT", "completedChunks" to "INTEGER", "totalChunks" to "INTEGER",
            "transcriptText" to "TEXT", "totalCost" to "REAL", "errorMessage" to "TEXT",
            "createdAtMillis" to "INTEGER", "updatedAtMillis" to "INTEGER",
        )
        val added = (sqlOf(MIGRATION_1_2) + (sqlOf(MIGRATION_2_3) + sqlOf(MIGRATION_3_4)).filter { "ADD COLUMN" in it }).associate { sql ->
            sql.substringAfter("ADD COLUMN ").split(" ").let { (name, type) -> name to type }
        }
        val entity = TranscriptEntity::class.java.declaredFields
            .filterNot { Modifier.isStatic(it.modifiers) }
            .associate { field ->
                field.name to when (field.type.simpleName) {
                    "String" -> "TEXT"
                    "double", "Double" -> "REAL"
                    else -> "INTEGER"
                }
            }

        assertEquals(entity, versionOne + added)
    }

    /** Migrated rows hold null here, so this must keep compiling with every added column. */
    @Test
    fun addedColumns_areNullable() {
        val row = TranscriptEntity(
            id = "j", title = "T", cachedAudioPath = null, durationSeconds = 1.0, modelId = "m",
            status = JobStatus.COMPLETED.name, completedChunks = 1, totalChunks = 1, transcriptText = "Text",
            totalCost = null, errorMessage = null, createdAtMillis = 1L, updatedAtMillis = 1L,
        )
        assertEquals(
            row,
            row.copy(
                summaryText = null, actionItemsJson = null, suggestedTitle = null, summaryModelId = null,
                summaryCost = null, translatedText = null, translatedLanguage = null, speakerNamesJson = null,
                chatMemorySummary = null, chatMemoryUpToMessageId = null,
            ),
        )
    }

    @Test
    fun migration2To3_addsSegmentsAndSpeakerNames() {
        assertEquals(2, MIGRATION_2_3.startVersion)
        assertEquals(3, MIGRATION_2_3.endVersion)
        assertEquals(
            listOf(
                "ALTER TABLE transcripts ADD COLUMN speakerNamesJson TEXT",
                "CREATE TABLE IF NOT EXISTS transcript_segments (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "jobId TEXT NOT NULL, segmentIndex INTEGER NOT NULL, startSeconds REAL NOT NULL, " +
                    "endSeconds REAL NOT NULL, speakerId TEXT, text TEXT NOT NULL, " +
                    "FOREIGN KEY(jobId) REFERENCES transcripts(id) ON UPDATE NO ACTION ON DELETE CASCADE)",
                "CREATE INDEX IF NOT EXISTS index_transcript_segments_jobId_segmentIndex " +
                    "ON transcript_segments(jobId, segmentIndex)",
            ),
            sqlOf(MIGRATION_2_3),
        )
    }

    @Test
    fun migration3To4_addsChatMessagesAndMemory() {
        assertEquals(3, MIGRATION_3_4.startVersion)
        assertEquals(4, MIGRATION_3_4.endVersion)
        assertEquals(
            listOf(
                "ALTER TABLE transcripts ADD COLUMN chatMemorySummary TEXT",
                "ALTER TABLE transcripts ADD COLUMN chatMemoryUpToMessageId INTEGER",
                "CREATE TABLE IF NOT EXISTS transcript_chat_messages (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "jobId TEXT NOT NULL, role TEXT NOT NULL, content TEXT NOT NULL, cost REAL, " +
                    "createdAtMillis INTEGER NOT NULL, " +
                    "FOREIGN KEY(jobId) REFERENCES transcripts(id) ON UPDATE NO ACTION ON DELETE CASCADE)",
                "CREATE INDEX IF NOT EXISTS index_transcript_chat_messages_jobId_createdAtMillis " +
                    "ON transcript_chat_messages(jobId, createdAtMillis)",
            ),
            sqlOf(MIGRATION_3_4),
        )
    }

    /** The committed schema is what Room checks a migrated database against when it opens it. */
    @Test
    fun allMigrations_leadToTheCommittedSchema() {
        val database = Json.parseToJsonElement(
            File("schemas/com.parthmule.transcriber.storage.TranscriptDatabase/4.json").readText(),
        ).jsonObject.getValue("database").jsonObject
        assertEquals("4", database.getValue("version").jsonPrimitive.content)
        val tables = database.getValue("entities").jsonArray.map { it.jsonObject }
            .associateBy { it.getValue("tableName").jsonPrimitive.content }
        assertEquals(
            setOf("transcripts", "transcript_chunks", "transcript_segments", "transcript_chat_messages"),
            tables.keys,
        )

        val statements = sqlOf(MIGRATION_1_2) + sqlOf(MIGRATION_2_3) + sqlOf(MIGRATION_3_4)
        val columns = tables.getValue("transcripts").getValue("fields").jsonArray.map { it.jsonObject }.associate {
            it.getValue("columnName").jsonPrimitive.content to
                (it.getValue("affinity").jsonPrimitive.content to (it["notNull"]?.jsonPrimitive?.content == "true"))
        }
        val added = statements.filter { "ADD COLUMN" in it }
        assertEquals("version 1 had 13 columns", 13, columns.size - added.size)
        for (sql in added) {
            val (name, type) = sql.substringAfter("ADD COLUMN ").split(" ")
            assertEquals(name, type to false, columns[name])
        }

        val created = listOf("transcript_segments", "transcript_chat_messages").flatMap { name ->
            val table = tables.getValue(name)
            val indices = table.getValue("indices").jsonArray.map { it.jsonObject }
            (listOf(table) + indices).map {
                it.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", name).normalizedSql()
            }
        }
        assertEquals(created, statements.filter { it.startsWith("CREATE") }.map { it.normalizedSql() })
    }

    /** Room writes the same SQL with quotes and other spacing. */
    private fun String.normalizedSql() = replace("`", "").replace(Regex("\\s+"), "").lowercase()
}
