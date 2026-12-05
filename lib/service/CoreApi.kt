package com.pebblepile.android.service

import com.pebblepile.android.model.ApiReceipt
import com.pebblepile.android.model.CorrectionScope
import com.pebblepile.android.model.CoreTask
import com.pebblepile.android.model.DeleteRequest
import com.pebblepile.android.model.DeleteTarget
import com.pebblepile.android.model.DinnerDecision
import com.pebblepile.android.model.ItemStatus
import com.pebblepile.android.model.NoteAttachment
import com.pebblepile.android.model.SourceRef
import com.pebblepile.android.model.TagAction
import com.pebblepile.android.model.TaskAction
import com.pebblepile.android.model.PebbleRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * UI-facing contract implemented by the local core. The Android assembly supplies a repository.
 */
interface CoreApi {
    fun queryConversations(): List<com.pebblepile.android.model.Conversation>
    fun conversationRecords(conversationId: String): List<PebbleRecord>
    fun recordTurn(text: String, captureMethod: String, operationId: String, conversationId: String? = null): ApiReceipt
    fun recordTurn(text: String, captureMethod: String, operationId: String, conversationId: String?, attachments: List<NoteAttachment>): ApiReceipt
    fun renameConversation(conversationId: String, baseRevision: Long, title: String, operationId: String): ApiReceipt
    /** Emit the visible state of the requested jobs, including their initial state. */
    fun observeTasks(ids: List<String>): Flow<List<CoreTask>> =
        flow { emit(ids.mapNotNull(::getTask)) }.flowOn(Dispatchers.IO)

    /** Emit once on subscription and again when the visible record or its preference changes. */
    fun observeRecordChanges(recordId: String): Flow<Unit> = kotlinx.coroutines.flow.flowOf(Unit)

    /** Emit when records enter, leave or change in the visible notebook. */
    fun observeLibraryChanges(): Flow<Unit> = kotlinx.coroutines.flow.flowOf(Unit)

    fun setAutoOrganize(enabled: Boolean)
    fun recordExperience(request: CaptureRequest): ApiReceipt
    fun getRecordDetail(recordId: String, sourceRef: SourceRef? = null): RecordDetail?
    fun getDinnerDecision(recordId: String, decisionId: String): DinnerDecision? =
        getRecordDetail(recordId)?.record?.dinnerDecisions?.firstOrNull { it.id == decisionId }
    fun queryRecords(tags: Set<String> = emptySet()): RecordQueryResult
    fun queryNotebookData(): NotebookData {
        val records = queryRecords().records
        return NotebookData(records, records.sumOf { record ->
            getRecordDetail(record.id)?.sources.orEmpty().count { it.recordId == record.id }
        })
    }
    suspend fun requestNoteReply(recordId: String): String? = null
    fun exportMemoryMarkdown(): String
    /** Export visible source text. A null id selects the whole notebook in capture order. */
    fun exportNotesMarkdown(recordId: String? = null): String? {
        val records = if (recordId == null) queryRecords().records.asReversed() else
            listOfNotNull(getRecordDetail(recordId)?.record)
        if (records.isEmpty()) return null
        return buildString {
            if (recordId == null) append("# 叠石笔记\n\n")
            records.forEachIndexed { index, record ->
                if (index > 0) append("\n\n")
                append(if (recordId == null) "## " else "# ")
                append(record.capturedAt)
                if (record.title.isNotBlank()) append(" · ").append(record.title.lineSequence().joinToString(" "))
                append("\n\n").append(record.rawText)
            }
        }
    }
    fun queryContext(recordId: String): LocalContext?
    fun updateRecordTitle(recordId: String, baseRevision: Long, title: String, operationId: String): ApiReceipt
    fun editRecord(recordId: String, baseRevision: Long, title: String, text: String, operationId: String): ApiReceipt
    fun previewDeleteMemory(target: DeleteTarget): ApiReceipt
    fun deleteMemory(request: DeleteRequest): ApiReceipt
    fun removeSourceReference(recordId: String, baseRevision: Long, sourceRef: SourceRef, operationId: String): ApiReceipt
    fun getTask(jobId: String): CoreTask?
    fun controlTask(jobId: String, baseRevision: Long, action: TaskAction, operationId: String): ApiReceipt
    suspend fun recordExperience(
        text: String,
        captureMethod: String,
        operationId: String,
        recordId: String? = null,
        baseRevision: Long? = null
    ): ApiReceipt
    suspend fun getRecord(recordId: String): PebbleRecord?
    suspend fun reviseTags(recordId: String, baseRevision: Long, tagId: String, operationId: String): ApiReceipt
    suspend fun saveProfileTag(
        recordId: String, source: SourceRef, tagId: String?, name: String, quote: String,
        dimension: String, scope: String, direction: String, baseRevision: Long, operationId: String,
    ): ApiReceipt
    suspend fun reviseTag(
        recordId: String,
        baseRevision: Long,
        tagId: String,
        action: TagAction,
        name: String?,
        operationId: String,
    ): ApiReceipt
    suspend fun updateRecordGoal(
        recordId: String,
        baseRevision: Long,
        title: String,
        status: ItemStatus,
        operationId: String,
    ): ApiReceipt
    suspend fun recordOutcome(
        recordId: String, baseRevision: Long, choice: String, experience: String, operationId: String,
        decisionId: String? = null,
    ): ApiReceipt
    suspend fun reviseMemory(
        recordId: String, baseRevision: Long, condition: String, scope: CorrectionScope, operationId: String,
        basePreferenceRevision: Long? = null
    ): ApiReceipt
    suspend fun recentRecords(): List<PebbleRecord>
}

data class NotebookData(val records: List<PebbleRecord>, val sourceVersionCount: Int)
