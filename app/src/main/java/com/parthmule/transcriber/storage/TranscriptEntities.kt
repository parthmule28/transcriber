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
