package com.parthmule.transcriber.storage

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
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

    @Query("SELECT id, cachedAudioPath FROM transcripts WHERE status = 'COMPLETED' AND cachedAudioPath IS NOT NULL")
    suspend fun getCompletedAudio(): List<TranscriptAudio>

    @Query("UPDATE transcripts SET cachedAudioPath = NULL WHERE id = :id")
    suspend fun clearAudioPath(id: String)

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

    @Query("SELECT * FROM transcript_segments WHERE jobId = :jobId ORDER BY segmentIndex ASC")
    fun observeSegments(jobId: String): Flow<List<TranscriptSegmentEntity>>

    @Query("SELECT * FROM transcript_segments WHERE jobId = :jobId ORDER BY segmentIndex ASC")
    suspend fun getSegments(jobId: String): List<TranscriptSegmentEntity>

    @Query("DELETE FROM transcript_segments WHERE jobId = :jobId AND segmentIndex >= :fromIndex")
    suspend fun deleteSegments(jobId: String, fromIndex: Int = 0)

    @Insert
    suspend fun insertSegments(segments: List<TranscriptSegmentEntity>)

    /** Writes only from the first difference on, since long recordings call this for every new part. */
    @Transaction
    suspend fun replaceSegments(jobId: String, segments: List<TranscriptSegmentEntity>) {
        val unchanged = getSegments(jobId).zip(segments).takeWhile { (saved, new) -> saved.copy(id = new.id) == new }.size
        deleteSegments(jobId, fromIndex = unchanged)
        insertSegments(segments.drop(unchanged))
    }

    @Transaction
    suspend fun deleteChunksAndSegments(jobId: String) {
        deleteChunks(jobId)
        deleteSegments(jobId)
    }

    @Query("UPDATE transcripts SET speakerNamesJson = :speakerNamesJson WHERE id = :id")
    suspend fun updateSpeakerNames(id: String, speakerNamesJson: String?)

    @Query("SELECT * FROM transcript_chat_messages WHERE jobId = :jobId ORDER BY id ASC")
    fun observeChatMessages(jobId: String): Flow<List<TranscriptChatMessageEntity>>

    @Query("SELECT * FROM transcript_chat_messages WHERE jobId = :jobId ORDER BY id ASC")
    suspend fun getChatMessages(jobId: String): List<TranscriptChatMessageEntity>

    @Insert
    suspend fun insertChatMessages(messages: List<TranscriptChatMessageEntity>)

    @Query("DELETE FROM transcript_chat_messages WHERE jobId = :jobId")
    suspend fun deleteChatMessages(jobId: String)

    @Query(
        """
        UPDATE transcripts SET chatMemorySummary = :summary, chatMemoryUpToMessageId = :upToMessageId
        WHERE id = :jobId
        """,
    )
    suspend fun updateChatMemory(jobId: String, summary: String?, upToMessageId: Long?)

    @Transaction
    suspend fun clearChat(jobId: String) {
        deleteChatMessages(jobId)
        updateChatMemory(jobId, summary = null, upToMessageId = null)
    }

    @Upsert
    suspend fun upsertChunk(chunk: TranscriptChunkEntity)
}
