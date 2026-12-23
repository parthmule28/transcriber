package com.parthmule.transcriber.storage

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

interface TranscriptStore {
    fun observeTranscripts(): Flow<List<TranscriptEntity>>
    fun observeSummaries(): Flow<List<TranscriptSummary>> =
        observeTranscripts().map { list ->
            list.map { entity ->
                TranscriptSummary(
                    id = entity.id,
                    title = entity.title,
                    durationSeconds = entity.durationSeconds,
                    modelId = entity.modelId,
                    status = entity.status,
                    completedChunks = entity.completedChunks,
                    totalChunks = entity.totalChunks,
                    previewText = entity.transcriptText.take(200),
                    totalCost = entity.totalCost,
                    createdAtMillis = entity.createdAtMillis,
                    updatedAtMillis = entity.updatedAtMillis,
                )
            }
        }
    fun observeTranscript(id: String): Flow<TranscriptEntity?>
    suspend fun getTranscript(id: String): TranscriptEntity?
    suspend fun upsertTranscript(entity: TranscriptEntity)
    suspend fun deleteTranscript(id: String)
    suspend fun getCompletedChunks(jobId: String): List<TranscriptChunkEntity>
    suspend fun saveChunk(jobId: String, chunkIndex: Int, text: String, cost: Double?)
}

class RoomTranscriptStore(
    private val dao: TranscriptDao,
) : TranscriptStore {
    override fun observeTranscripts(): Flow<List<TranscriptEntity>> = dao.observeAll()

    override fun observeSummaries(): Flow<List<TranscriptSummary>> = dao.observeSummaries()

    override fun observeTranscript(id: String): Flow<TranscriptEntity?> = dao.observeById(id)

    override suspend fun getTranscript(id: String): TranscriptEntity? = dao.getById(id)

    override suspend fun upsertTranscript(entity: TranscriptEntity) = dao.upsertTranscript(entity)

    override suspend fun deleteTranscript(id: String) = dao.deleteById(id)

    override suspend fun getCompletedChunks(jobId: String): List<TranscriptChunkEntity> =
        dao.getChunks(jobId)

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
