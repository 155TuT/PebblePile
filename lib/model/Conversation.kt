package com.pebblepile.android.model

enum class ResponseStage { PENDING, SENDING, RECEIVED, LOCAL_ONLY, FAILED }
enum class MemoryStage { WAITING, PROCESSING, WRITTEN, FAILED }
enum class TitleOrigin { FIRST_NOTE, MODEL, USER }

data class Conversation(
    val id: String,
    val title: String,
    val updatedAt: String,
    val revision: Long = 1,
    val titleOrigin: TitleOrigin = TitleOrigin.FIRST_NOTE,
    val titleRecordId: String? = null,
)

data class TurnProcessing(
    val conversationId: String,
    val response: ResponseStage = ResponseStage.PENDING,
    val memory: MemoryStage = MemoryStage.WAITING,
    val error: String? = null,
    /** Configuration generation authorized when this attachment-bearing turn was sent or explicitly retried. */
    val attachmentDestination: String? = null,
)
