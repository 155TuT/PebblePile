package com.pebblepile.android.repository

import com.pebblepile.android.model.ApiReceipt
import com.pebblepile.android.model.CapturedSource
import com.pebblepile.android.model.ConditionSetting
import com.pebblepile.android.model.CoreTask
import com.pebblepile.android.model.Conversation
import com.pebblepile.android.model.PebbleRecord

data class OperationKey(val clientId: String, val operationId: String)
data class StoredReceipt(
    val requestHash: String,
    val receipt: ApiReceipt,
    val deletionScope: Set<DeletionObject> = emptySet()
)

/** SQLite implements this contract for one library per repository instance. */
interface CoreRepository {
    /** Run the entire callback against a consistent read view. */
    fun <T> read(block: (CoreReader) -> T): T

    /** Commit the entire callback as one transaction. A failed write rolls back and throws. */
    fun <T> write(block: (CoreWriter) -> T): T
}

interface CoreReader {
    fun conversation(id: String): Conversation? = conversations().find { it.id == id }
    fun conversations(): List<Conversation> = emptyList()
    fun conversationRecords(id: String): List<PebbleRecord> = records().filter { it.conversationId == id }
    val revision: Long
    val futureCondition: ConditionSetting?
    val deletion: DeletionReader? get() = null
    fun record(id: String): PebbleRecord?
    fun records(): List<PebbleRecord>
    fun sources(recordId: String): List<CapturedSource>
    fun task(id: String): CoreTask?
    fun tasks(recordId: String): List<CoreTask>
    fun receipt(key: OperationKey): StoredReceipt?
}

interface CoreWriter : CoreReader {
    fun putConversation(conversation: Conversation) { error("当前仓储未实现对话") }
    override val deletion: DeletionWriter? get() = null

    fun putRecord(record: PebbleRecord)

    fun putNoteReply(recordId: String, reply: com.pebblepile.android.model.NoteReply) {
        throw UnsupportedOperationException("此仓储尚未接入模型回应")
    }

    /** Insert an exact source version, keeping previously stored versions available. */
    fun putSource(source: CapturedSource)

    fun putTask(task: CoreTask)
    fun enableOrganizing(recordId: String, source: com.pebblepile.android.model.SourceRef) {}

    /** Store the original successful receipt under its unique operation key. */
    fun putReceipt(key: OperationKey, receipt: StoredReceipt)

    fun setFutureCondition(condition: ConditionSetting)
    fun advanceRevision(): Long
}

class RepositoryWriteException : RuntimeException()
