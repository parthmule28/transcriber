package com.parthmule.transcriber.storage

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface TranscriptDao {
    @Query("SELECT * FROM transcripts ORDER BY createdAtMillis DESC")
    fun observeAll(): Flow<List<TranscriptEntity>>

    @Query(
        """
        SELECT id, title, durationSeconds, modelId, status, completedChunks, totalChunks,
               substr(transcriptText, 1, 200) AS previewText,
               totalCost, createdAtMillis, updatedAtMillis
        FROM transcripts
        ORDER BY createdAtMillis DESC
        """,
    )
    fun observeSummaries(): Flow<List<TranscriptSummary>>

    @Query(
        """
        SELECT id, title, durationSeconds, modelId, status, completedChunks, totalChunks,
               substr(transcriptText, 1, 200) AS previewText,
               totalCost, createdAtMillis, updatedAtMillis
        FROM transcripts
        WHERE title LIKE '%' || :escapedQuery || '%' ESCAPE '\'
           OR transcriptText LIKE '%' || :escapedQuery || '%' ESCAPE '\'
        ORDER BY createdAtMillis DESC
        """,
    )
    fun searchSummaries(escapedQuery: String): Flow<List<TranscriptSummary>>

    @Query("UPDATE transcripts SET title = :title, updatedAtMillis = :updatedAtMillis WHERE id = :id")
    suspend fun updateTitle(id: String, title: String, updatedAtMillis: Long)

    @Query("UPDATE transcripts SET transcriptText = :transcriptText, updatedAtMillis = :updatedAtMillis WHERE id = :id")
    suspend fun updateTranscriptText(id: String, transcriptText: String, updatedAtMillis: Long)

    @Query(
        """
        UPDATE transcripts
        SET summaryText = :summaryText, actionItemsJson = :actionItemsJson, suggestedTitle = :suggestedTitle,
            summaryModelId = :modelId, summaryCost = :cost
        WHERE id = :id AND transcriptText = :sourceText
        """,
    )
    suspend fun updateSummary(
        id: String,
        sourceText: String,
        summaryText: String,
        actionItemsJson: String,
        suggestedTitle: String?,
        modelId: String,
        cost: Double?,
    ): Int

    @Query(
        """
        UPDATE transcripts SET translatedText = :translatedText, translatedLanguage = :language
        WHERE id = :id AND transcriptText = :sourceText
        """,
    )
    suspend fun updateTranslation(id: String, sourceText: String, translatedText: String, language: String): Int

    @Query("SELECT * FROM transcripts WHERE id = :id LIMIT 1")
    fun observeById(id: String): Flow<TranscriptEntity?>

    @Query("SELECT * FROM transcripts WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): TranscriptEntity?

    @Query("SELECT * FROM transcripts WHERE id IN (:ids) ORDER BY createdAtMillis DESC")
    suspend fun getByIds(ids: List<String>): List<TranscriptEntity>

    @Query("SELECT cachedAudioPath FROM transcripts WHERE id IN (:ids) AND cachedAudioPath IS NOT NULL")
    suspend fun getAudioPathsByIds(ids: List<String>): List<String>

    @Query("SELECT cachedAudioPath FROM transcripts WHERE cachedAudioPath IS NOT NULL")
    suspend fun getCachedAudioPaths(): List<String>

    @Upsert
    suspend fun upsertTranscript(entity: TranscriptEntity)

    @Query("DELETE FROM transcripts WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM transcripts WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)

    @Query("SELECT * FROM transcript_chunks WHERE jobId = :jobId ORDER BY chunkIndex ASC")
    suspend fun getChunks(jobId: String): List<TranscriptChunkEntity>

    @Query("DELETE FROM transcript_chunks WHERE jobId = :jobId")
    suspend fun deleteChunks(jobId: String)

    @Upsert
    suspend fun upsertChunk(chunk: TranscriptChunkEntity)
}
