package com.parthmule.transcriber.storage

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Thread-safe in-memory [TranscriptStore] for fast JVM unit tests.
 */
class InMemoryTranscriptStore : TranscriptStore {
    private val mutex = Mutex()
    private val transcripts = MutableStateFlow<Map<String, TranscriptEntity>>(emptyMap())
    private val chunks = mutableMapOf<String, MutableMap<Int, TranscriptChunkEntity>>()

    override fun observeTranscripts(): Flow<List<TranscriptEntity>> =
        transcripts.map { map -> map.values.sortedByDescending { it.createdAtMillis } }

    override fun observeTranscript(id: String): Flow<TranscriptEntity?> =
        transcripts.map { it[id] }

    override suspend fun getTranscript(id: String): TranscriptEntity? =
        mutex.withLock { transcripts.value[id] }

    override suspend fun upsertTranscript(entity: TranscriptEntity) {
        mutex.withLock {
            transcripts.value = transcripts.value + (entity.id to entity)
        }
    }

    override suspend fun deleteTranscript(id: String) {
        mutex.withLock {
            transcripts.value = transcripts.value - id
            chunks.remove(id)
        }
    }

    override suspend fun getCompletedChunks(jobId: String): List<TranscriptChunkEntity> =
        mutex.withLock {
            chunks[jobId]?.values?.sortedBy { it.chunkIndex }.orEmpty()
        }

    override suspend fun deleteChunks(jobId: String) {
        mutex.withLock { chunks.remove(jobId) }
    }

    override suspend fun saveChunk(jobId: String, chunkIndex: Int, text: String, cost: Double?) {
        mutex.withLock {
            val map = chunks.getOrPut(jobId) { mutableMapOf() }
            map[chunkIndex] = TranscriptChunkEntity(jobId, chunkIndex, text, cost)
        }
    }
}
