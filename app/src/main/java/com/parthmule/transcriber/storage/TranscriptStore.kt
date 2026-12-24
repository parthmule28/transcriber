package com.parthmule.transcriber.storage

import com.parthmule.transcriber.domain.TranscriptSegmentData
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

interface TranscriptStore {
    fun observeTranscripts(): Flow<List<TranscriptEntity>>
    fun observeSummaries(): Flow<List<TranscriptSummary>> =
        observeTranscripts().map { list ->
            list.map { entity -> entity.toSummary() }
        }
    fun searchSummaries(query: String): Flow<List<TranscriptSummary>> {
        val needle = query.trim()
        if (needle.isEmpty()) return observeSummaries()
        return observeTranscripts().map { list ->
            list.filter { entity ->
                entity.title.contains(needle, ignoreCase = true) ||
                    entity.transcriptText.contains(needle, ignoreCase = true)
            }.map { it.toSummary() }
        }
    }
    suspend fun renameTranscript(
        id: String,
        newTitle: String,
        updatedAtMillis: Long = System.currentTimeMillis(),
    ) {
        val trimmed = newTitle.trim()
        require(trimmed.isNotEmpty()) { "Title must not be blank." }
        val existing = getTranscript(id) ?: return
        upsertTranscript(existing.copy(title = trimmed, updatedAtMillis = updatedAtMillis))
    }

    /** Replaces the readable text only; saved chunks keep the original transcription. */
    suspend fun updateTranscriptText(
        id: String,
        transcriptText: String,
        updatedAtMillis: Long = System.currentTimeMillis(),
    ) {
        require(transcriptText.isNotBlank()) { "Transcript text must not be blank." }
        val existing = getTranscript(id) ?: return
        upsertTranscript(existing.copy(transcriptText = transcriptText, updatedAtMillis = updatedAtMillis))
    }

    /**
     * Saves a summary of [sourceText]. Returns false, changing nothing, if the transcript is gone
     * or its text is no longer [sourceText].
     */
    suspend fun saveSummary(
        id: String,
        sourceText: String,
        summaryText: String,
        actionItemsJson: String,
        suggestedTitle: String?,
        modelId: String,
        cost: Double?,
    ): Boolean {
        val existing = getTranscript(id)?.takeIf { it.transcriptText == sourceText } ?: return false
        upsertTranscript(
            existing.copy(
                summaryText = summaryText,
                actionItemsJson = actionItemsJson,
                suggestedTitle = suggestedTitle,
                summaryModelId = modelId,
                summaryCost = cost,
            ),
        )
        return true
    }

    /** Saves a translation under the same condition as [saveSummary]. */
    suspend fun saveTranslation(
        id: String,
        sourceText: String,
        translatedText: String,
        language: String,
    ): Boolean {
        val existing = getTranscript(id)?.takeIf { it.transcriptText == sourceText } ?: return false
        upsertTranscript(existing.copy(translatedText = translatedText, translatedLanguage = language))
        return true
    }

    fun observeTranscript(id: String): Flow<TranscriptEntity?>
    suspend fun getTranscript(id: String): TranscriptEntity?
    suspend fun getTranscriptsByIds(ids: List<String>): List<TranscriptEntity> =
        ids.mapNotNull { getTranscript(it) }.sortedByDescending { it.createdAtMillis }
    suspend fun getCachedAudioPaths(): List<String> =
        observeTranscripts().first().mapNotNull { it.cachedAudioPath }

    /** The audio of finished transcripts, which is only kept for playback and transcribing again. */
    suspend fun getCompletedAudio(): List<TranscriptAudio> =
        observeTranscripts().first().filter { it.status == JobStatus.COMPLETED.name }
            .mapNotNull { row -> row.cachedAudioPath?.let { TranscriptAudio(row.id, it) } }

    /** Forgets where the audio was, after its file is deleted. */
    suspend fun clearAudioPath(id: String) {
        val existing = getTranscript(id) ?: return
        upsertTranscript(existing.copy(cachedAudioPath = null))
    }
    suspend fun upsertTranscript(entity: TranscriptEntity)
    suspend fun deleteTranscript(id: String)
    suspend fun deleteTranscripts(ids: List<String>): List<String> {
        val paths = mutableListOf<String>()
        for (id in ids) {
            getTranscript(id)?.cachedAudioPath?.let { paths += it }
            deleteTranscript(id)
        }
        return paths
    }
    suspend fun getCompletedChunks(jobId: String): List<TranscriptChunkEntity>

    /** Deletes the saved parts and the segments made from them. */
    suspend fun deleteChunks(jobId: String) {}
    fun observeSegments(jobId: String): Flow<List<TranscriptSegmentData>>
    suspend fun getSegments(jobId: String): List<TranscriptSegmentData>
    suspend fun replaceSegments(jobId: String, segments: List<TranscriptSegmentData>)
    suspend fun saveSpeakerNames(id: String, speakerNamesJson: String?) {
        val existing = getTranscript(id) ?: return
        upsertTranscript(existing.copy(speakerNamesJson = speakerNamesJson))
    }
    suspend fun saveChunk(jobId: String, chunkIndex: Int, text: String, cost: Double?)

    fun observeChatMessages(jobId: String): Flow<List<TranscriptChatMessageEntity>>
    suspend fun getChatMessages(jobId: String): List<TranscriptChatMessageEntity>

    /** Adds all [messages] or none, in order. */
    suspend fun insertChatMessages(messages: List<TranscriptChatMessageEntity>)
    suspend fun updateChatMemory(jobId: String, summary: String?, upToMessageId: Long?)

    /** Deletes the messages and the memory made from them. */
    suspend fun clearChat(jobId: String)
}

class RoomTranscriptStore(
    private val dao: TranscriptDao,
) : TranscriptStore {
    override fun observeTranscripts(): Flow<List<TranscriptEntity>> = dao.observeAll()

    override fun observeSummaries(): Flow<List<TranscriptSummary>> = dao.observeSummaries()

    override fun searchSummaries(query: String): Flow<List<TranscriptSummary>> {
        val needle = query.trim()
        if (needle.isEmpty()) return dao.observeSummaries()
        val escaped = needle
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_")
        return dao.searchSummaries(escaped)
    }

    override suspend fun renameTranscript(id: String, newTitle: String, updatedAtMillis: Long) {
        val trimmed = newTitle.trim()
        require(trimmed.isNotEmpty()) { "Title must not be blank." }
        dao.updateTitle(id, trimmed, updatedAtMillis)
    }

    override suspend fun updateTranscriptText(id: String, transcriptText: String, updatedAtMillis: Long) {
        require(transcriptText.isNotBlank()) { "Transcript text must not be blank." }
        dao.updateTranscriptText(id, transcriptText, updatedAtMillis)
    }

    override suspend fun saveSummary(
        id: String,
        sourceText: String,
        summaryText: String,
        actionItemsJson: String,
        suggestedTitle: String?,
        modelId: String,
        cost: Double?,
    ): Boolean =
        dao.updateSummary(id, sourceText, summaryText, actionItemsJson, suggestedTitle, modelId, cost) > 0

    override suspend fun saveTranslation(
        id: String,
        sourceText: String,
        translatedText: String,
        language: String,
    ): Boolean = dao.updateTranslation(id, sourceText, translatedText, language) > 0

    override fun observeTranscript(id: String): Flow<TranscriptEntity?> = dao.observeById(id)

    override suspend fun getTranscript(id: String): TranscriptEntity? = dao.getById(id)

    override suspend fun getTranscriptsByIds(ids: List<String>): List<TranscriptEntity> {
        if (ids.isEmpty()) return emptyList()
        return dao.getByIds(ids)
    }

    override suspend fun getCachedAudioPaths(): List<String> = dao.getCachedAudioPaths()

    override suspend fun getCompletedAudio(): List<TranscriptAudio> = dao.getCompletedAudio()

    override suspend fun clearAudioPath(id: String) = dao.clearAudioPath(id)

    override suspend fun upsertTranscript(entity: TranscriptEntity) = dao.upsertTranscript(entity)

    override suspend fun deleteTranscript(id: String) = dao.deleteById(id)

    override suspend fun deleteTranscripts(ids: List<String>): List<String> {
        if (ids.isEmpty()) return emptyList()
        val paths = dao.getAudioPathsByIds(ids)
        dao.deleteByIds(ids)
        return paths
    }

    override suspend fun getCompletedChunks(jobId: String): List<TranscriptChunkEntity> =
        dao.getChunks(jobId)

    override suspend fun deleteChunks(jobId: String) = dao.deleteChunksAndSegments(jobId)

    override fun observeSegments(jobId: String): Flow<List<TranscriptSegmentData>> =
        dao.observeSegments(jobId).map { rows -> rows.map { it.toData() } }

    override suspend fun getSegments(jobId: String): List<TranscriptSegmentData> =
        dao.getSegments(jobId).map { it.toData() }

    override suspend fun replaceSegments(jobId: String, segments: List<TranscriptSegmentData>) {
        dao.replaceSegments(
            jobId,
            segments.mapIndexed { index, segment ->
                TranscriptSegmentEntity(
                    jobId = jobId,
                    segmentIndex = index,
                    startSeconds = segment.startSeconds,
                    endSeconds = segment.endSeconds,
                    speakerId = segment.speakerId,
                    text = segment.text,
                )
            },
        )
    }

    override suspend fun saveSpeakerNames(id: String, speakerNamesJson: String?) =
        dao.updateSpeakerNames(id, speakerNamesJson)

    override fun observeChatMessages(jobId: String): Flow<List<TranscriptChatMessageEntity>> =
        dao.observeChatMessages(jobId)

    override suspend fun getChatMessages(jobId: String): List<TranscriptChatMessageEntity> =
        dao.getChatMessages(jobId)

    override suspend fun insertChatMessages(messages: List<TranscriptChatMessageEntity>) =
        dao.insertChatMessages(messages)

    override suspend fun updateChatMemory(jobId: String, summary: String?, upToMessageId: Long?) =
        dao.updateChatMemory(jobId, summary, upToMessageId)

    override suspend fun clearChat(jobId: String) = dao.clearChat(jobId)

    override suspend fun saveChunk(jobId: String, chunkIndex: Int, text: String, cost: Double?) {
        dao.upsertChunk(
            TranscriptChunkEntity(
                jobId = jobId,
                chunkIndex = chunkIndex,
                text = text,
                cost = cost,
            ),
        )
    }
}

private fun TranscriptSegmentEntity.toData() = TranscriptSegmentData(startSeconds, endSeconds, text, speakerId)

private fun TranscriptEntity.toSummary(): TranscriptSummary = TranscriptSummary(
    id = id,
    title = title,
    durationSeconds = durationSeconds,
    modelId = modelId,
    status = status,
    completedChunks = completedChunks,
    totalChunks = totalChunks,
    previewText = transcriptText.take(200),
    totalCost = totalCost,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis,
)
