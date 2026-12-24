package com.parthmule.transcriber.storage

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

enum class JobStatus {
    RECORDED,
    RUNNING,
    COMPLETED,
    PARTIAL,
    FAILED,
    CANCELLED,
}

@Entity(tableName = "transcripts")
data class TranscriptEntity(
    @PrimaryKey val id: String,
    val title: String,
    val cachedAudioPath: String?,
    val durationSeconds: Double,
    val modelId: String,
    val status: String,
    val completedChunks: Int,
    val totalChunks: Int,
    val transcriptText: String,
    val totalCost: Double?,
    val errorMessage: String?,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val summaryText: String? = null,
    /** Key points and action items, in the format of `TranscriptSummaryParser.encodeLists`. */
    val actionItemsJson: String? = null,
    val suggestedTitle: String? = null,
    val summaryModelId: String? = null,
    val summaryCost: Double? = null,
    val translatedText: String? = null,
    val translatedLanguage: String? = null,
    /** Names given to speaker labels, in the format of `SpeakerNames.encode`. */
    val speakerNamesJson: String? = null,
    /** What the chat was about up to and including message [chatMemoryUpToMessageId]. */
    val chatMemorySummary: String? = null,
    val chatMemoryUpToMessageId: Long? = null,
)

/**
 * Lightweight projection for the Home list so Room never loads multi-tens-of-KB
 * transcript bodies into memory until a user opens a specific recording.
 */
data class TranscriptSummary(
    val id: String,
    val title: String,
    val durationSeconds: Double,
    val modelId: String,
    val status: String,
    val completedChunks: Int,
    val totalChunks: Int,
    val previewText: String,
    val totalCost: Double?,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
)

/** Where the audio of transcript [id] is, without loading its text. */
data class TranscriptAudio(
    val id: String,
    val cachedAudioPath: String,
)

@Entity(
    tableName = "transcript_chunks",
    primaryKeys = ["jobId", "chunkIndex"],
    foreignKeys = [
        ForeignKey(
            entity = TranscriptEntity::class,
            parentColumns = ["id"],
            childColumns = ["jobId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("jobId")],
)
data class TranscriptChunkEntity(
    val jobId: String,
    val chunkIndex: Int,
    val text: String,
    val cost: Double?,
)

/** A timed piece of the original transcription. The text people read and edit is on the transcript. */
@Entity(
    tableName = "transcript_segments",
    foreignKeys = [
        ForeignKey(
            entity = TranscriptEntity::class,
            parentColumns = ["id"],
            childColumns = ["jobId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("jobId", "segmentIndex")],
)
data class TranscriptSegmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val jobId: String,
    val segmentIndex: Int,
    val startSeconds: Double,
    val endSeconds: Double,
    val speakerId: String?,
    val text: String,
)

/** One question ([role] "user") or answer ("assistant") about a transcript. */
@Entity(
    tableName = "transcript_chat_messages",
    foreignKeys = [
        ForeignKey(
            entity = TranscriptEntity::class,
            parentColumns = ["id"],
            childColumns = ["jobId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("jobId", "createdAtMillis")],
)
data class TranscriptChatMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val jobId: String,
    val role: String,
    val content: String,
    val cost: Double?,
    val createdAtMillis: Long,
)
