package com.parthmule.transcriber.storage

import com.parthmule.transcriber.domain.TranscriptSegmentData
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

    private val segments = MutableStateFlow<Map<String, List<TranscriptSegmentData>>>(emptyMap())

    override fun observeSegments(jobId: String): Flow<List<TranscriptSegmentData>> =
        segments.map { it[jobId].orEmpty() }

    override suspend fun getSegments(jobId: String): List<TranscriptSegmentData> = segments.value[jobId].orEmpty()

    override suspend fun replaceSegments(jobId: String, segments: List<TranscriptSegmentData>) {
        mutex.withLock { this.segments.value += jobId to segments }
    }

    private val chat = MutableStateFlow<List<TranscriptChatMessageEntity>>(emptyList())
    private var nextChatId = 1L

    override fun observeChatMessages(jobId: String): Flow<List<TranscriptChatMessageEntity>> =
        chat.map { messages -> messages.filter { it.jobId == jobId } }

    override suspend fun getChatMessages(jobId: String): List<TranscriptChatMessageEntity> =
        chat.value.filter { it.jobId == jobId }

    override suspend fun insertChatMessages(messages: List<TranscriptChatMessageEntity>) {
        mutex.withLock { chat.value += messages.map { it.copy(id = nextChatId++) } }
    }

    override suspend fun updateChatMemory(jobId: String, summary: String?, upToMessageId: Long?) {
        val existing = getTranscript(jobId) ?: return
        upsertTranscript(existing.copy(chatMemorySummary = summary, chatMemoryUpToMessageId = upToMessageId))
    }

    override suspend fun clearChat(jobId: String) {
        mutex.withLock { chat.value = chat.value.filterNot { it.jobId == jobId } }
        updateChatMemory(jobId, null, null)
    }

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
            segments.value -= id
            chat.value = chat.value.filterNot { it.jobId == id }
        }
    }

    override suspend fun getCompletedChunks(jobId: String): List<TranscriptChunkEntity> =
        mutex.withLock {
            chunks[jobId]?.values?.sortedBy { it.chunkIndex }.orEmpty()
        }

    override suspend fun deleteChunks(jobId: String) {
        mutex.withLock {
            chunks.remove(jobId)
            segments.value -= jobId
        }
    }

    override suspend fun saveChunk(jobId: String, chunkIndex: Int, text: String, cost: Double?) {
        mutex.withLock {
            val map = chunks.getOrPut(jobId) { mutableMapOf() }
            map[chunkIndex] = TranscriptChunkEntity(jobId, chunkIndex, text, cost)
        }
    }
}
