package com.pebblepile.android.db

import android.database.sqlite.SQLiteException
import java.util.concurrent.Callable
import com.pebblepile.android.model.ApiReceipt
import com.pebblepile.android.model.CapturedSource
import com.pebblepile.android.model.ConditionSetting
import com.pebblepile.android.model.CoreTask
import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.model.NoteReply
import com.pebblepile.android.model.Conversation
import com.pebblepile.android.model.MemoryStage
import com.pebblepile.android.model.ResponseStage
import com.pebblepile.android.model.SourceRef
import java.util.UUID
import com.pebblepile.android.repository.CoreReader
import com.pebblepile.android.repository.CoreRepository
import com.pebblepile.android.repository.CoreWriter
import com.pebblepile.android.repository.DeletionObject
import com.pebblepile.android.repository.OperationKey
import com.pebblepile.android.repository.RepositoryWriteException
import com.pebblepile.android.repository.StoredReceipt

/** Executes each CoreAPI callback against one SQLite transaction and one library. */
class RoomCoreRepository(
    private val database: PebbleDatabase,
    private val failPoint: (() -> Unit)? = null,
) : CoreRepository {

    private val scheduler = RoomTaskStore(database)

    override fun <T> read(block: (CoreReader) -> T): T =
        database.runInTransaction(Callable { block(RoomWriter()) })

    override fun <T> write(block: (CoreWriter) -> T): T = try {
        database.runInTransaction(Callable { block(RoomWriter()) })
    } catch (error: SQLiteException) {
        throw RepositoryWriteException().apply { initCause(error) }
    }

    fun close() = database.close()

    private inner class RoomWriter : CoreWriter {
        override fun claimAttachments(recordId: String, attachments: List<com.pebblepile.android.model.NoteAttachment>): Boolean {
            val dao = database.attachmentDao()
            if (attachments.distinctBy { it.id }.size != attachments.size) return false
            if (attachments.any { attachment ->
                val row = dao.get(attachment.id)
                row == null || row.recordId != null || row.metadata() != attachment
            }) return false
            attachments.forEach { check(dao.claim(it.id, recordId) == 1) }
            return true
        }
        override val revision: Long
            get() = database.libraryDao().get()?.revision ?: 0

        override val futureCondition: ConditionSetting?
            get() = DbJson.decode(database.libraryDao().get()?.futureConditionJson)

        override val deletion = RoomDeletionWriter(database, ::putTask)

        override fun conversation(id: String) = database.conversationDao().visible(id)?.domain()
        override fun conversations() = database.conversationDao().visible().map { it.domain() }
        override fun conversationRecords(id: String) = database.conversationDao().records(id)
            .map { it.readWith(database.noteResponseDao().forRecord(it.id)) }
        override fun putConversation(conversation: Conversation) = with(conversation) {
            database.conversationDao().put(ConversationEntity(id, title, updatedAt, revision, titleOrigin.name, titleRecordId))
        }

        private fun RecordEntity.readWith(row: NoteResponseEntity?): PebbleRecord {
            val record = checkNotNull(DbJson.decode<PebbleRecord>(recordJson))
            val reply = DbJson.decode<NoteReply>(row?.replyJson) ?: return if (record.processing?.response == ResponseStage.RECEIVED) {
                record.copy(processing = record.processing.copy(response = ResponseStage.FAILED, memory = MemoryStage.WAITING,
                    error = "回应引用的原文或长期条件已更新，可以重新回应"))
            } else record
            val tags = if (record.memoryStage != MemoryStage.WRITTEN) emptyList() else
                reply.tags.filter { candidate -> record.tags.none { it.id == candidate.id ||
                    (it.name == candidate.name && it.profile == candidate.profile && it.sourceRef == candidate.sourceRef) } }
            return record.copy(modelReply = reply, tags = record.tags + tags)
        }

        override fun record(id: String): PebbleRecord? =
            database.recordDao().visible(id)?.readWith(database.noteResponseDao().forRecord(id))

        override fun records(): List<PebbleRecord> {
            val responses = database.noteResponseDao().all().associateBy { it.recordId }
            return database.recordDao().visibleRecords().map { it.readWith(responses[it.id]) }
        }

        override fun sourceVersionCount() = database.sourceDao().visibleVersionCount()

        override fun sources(recordId: String): List<CapturedSource> {
            val record = record(recordId) ?: return emptyList()
            val owned = database.sourceDao().visibleSources(recordId).map { row ->
                checkNotNull(DbJson.decode<CapturedSource>(row.sourceJson))
            }
            val references = record.tags.mapNotNull { it.sourceRef } +
                record.tags.flatMap { tag -> tag.profile?.historyEvidence.orEmpty().map { it.source } } +
                (record.suggestions + record.dinnerDecisions.orEmpty().flatMap { it.suggestions })
                    .flatMap { suggestion -> suggestion.evidence.map { it.sourceRef } }
            val external = (references.toSet() - owned.map { it.ref }.toSet()).mapNotNull { ref ->
                val link = DeletionObject("record_source", ref.sourceId, ref.sourceVersion, recordId)
                val version = DeletionObject("source_version", ref.sourceId, ref.sourceVersion)
                if (deletion.isDeleted(link) || deletion.isDeleted(version)) return@mapNotNull null
                database.sourceDao().get(ref.sourceId, ref.sourceVersion)?.let { DbJson.decode<CapturedSource>(it.sourceJson) }
            }
            return owned + external
        }

        override fun detachedSources(recordId: String) = database.deletionDao().detachedSources(recordId)
            .mapNotNull { row -> row.version?.let { SourceRef(row.id, it) } }.toSet()

        override fun task(id: String): CoreTask? =
            database.taskDao().get(id)?.let { DbJson.decode(it.taskJson) }

        override fun tasks(recordId: String): List<CoreTask> =
            database.taskDao().forRecord(recordId).mapNotNull { DbJson.decode(it.taskJson) }

        override fun receipt(key: OperationKey): StoredReceipt? =
            database.receiptDao().get(key.clientId, key.operationId)?.let { entity ->
                StoredReceipt(
                    requestHash = entity.requestHash,
                    receipt = DbJson.decode<ApiReceipt>(entity.receiptJson) ?: ApiReceipt(false),
                    deletionScope = DbJson.decode<Set<DeletionObject>>(entity.deletionScopeJson) ?: emptySet(),
                )
            }

        override fun putRecord(record: PebbleRecord) {
            val reply = record.modelReply
            val tags = if (reply == null) record.tags else record.tags.filter { tag ->
                tag.userReviewed || reply.tags.none { it.id == tag.id }
            }
            if (reply != null && record.bodySource != null && record.bodySource != reply.source) {
                database.noteResponseDao().remove(record.id)
            }
            database.recordDao().put(
                RecordEntity(
                    id = record.id,
                    recordJson = DbJson.encode(record.copy(modelReply = null, tags = tags)),
                    capturedAt = record.capturedAt,
                    status = record.status,
                    title = record.title,
                    revision = record.revision,
                )
            )
            val threads = database.conversationDao()
            if (threads.membership(record.id) == null) {
                if (record.processing == null) {
                    putConversation(record.legacyConversation())
                }
                threads.attach(ConversationTurnEntity(record.id, record.conversationId))
            }
        }

        override fun putNoteReply(recordId: String, reply: NoteReply) {
            database.noteResponseDao().put(NoteResponseEntity(recordId, UUID.randomUUID().toString(),
                reply.source.sourceId, reply.source.sourceVersion, reply.conditionRecordId, DbJson.encode(reply)))
        }
        override fun removeNoteReply(recordId: String) = database.noteResponseDao().remove(recordId)

        override fun invalidateProfileReaders(source: com.pebblepile.android.model.SourceRef) {
            database.noteResponseDao().dependencies().downstream(listOf(source)).forEach(::removeNoteReply)
        }

        override fun putSource(source: CapturedSource) {
            database.sourceDao().put(
                SourceVersionEntity(
                    sourceId = source.ref.sourceId,
                    sourceVersion = source.ref.sourceVersion,
                    recordId = source.recordId,
                    sourceJson = DbJson.encode(source),
                    capturedAt = source.capturedAt,
                    text = source.text,
                )
            )
            failPoint?.invoke()
        }

        override fun putTask(task: CoreTask) {
            database.taskDao().put(
                TaskEntity(
                    id = task.id,
                    taskJson = DbJson.encode(task),
                    recordId = task.recordId,
                    kind = task.kind.name,
                    state = task.state.name,
                    revision = task.revision,
                    inputRevision = task.inputRevision,
                )
            )
            // Control receipts may change phase; preserve the last committed scheduler payload.
            if (scheduler.onBusinessTaskWritten(task)) return
            task.phase?.let { phase ->
                database.checkpointDao().put(
                    TaskCheckpointEntity(
                        taskId = task.id,
                        stage = phase,
                        checkpointJson = DbJson.encode(mapOf("phase" to phase, "waitReason" to task.waitReason)),
                        updatedAt = java.time.Instant.now().toString(),
                    )
                )
            }
        }

        override fun enableOrganizing(recordId: String, source: com.pebblepile.android.model.SourceRef) {
            database.sourceDao().enableOrganizing(recordId, source.sourceId, source.sourceVersion)
        }

        override fun putReceipt(key: OperationKey, receipt: StoredReceipt) {
            database.receiptDao().put(
                OperationReceiptEntity(
                    clientId = key.clientId,
                    operationId = key.operationId,
                    requestHash = receipt.requestHash,
                    receiptJson = DbJson.encode(receipt.receipt),
                    deletionScopeJson = DbJson.encode(receipt.deletionScope),
                    committedRevision = receipt.receipt.libraryRevision ?: revision,
                )
            )
            val saved = receipt.receipt
            if (saved.success && saved.recordId != null && saved.jobId != null && saved.source != null) {
                database.sourceDao().enableOrganizing(saved.recordId, saved.source.sourceId, saved.source.sourceVersion)
            }
        }

        override fun setFutureCondition(condition: ConditionSetting) {
            val library = database.libraryDao().get() ?: LibraryEntity()
            DbJson.decode<ConditionSetting>(library.futureConditionJson)?.let { previous ->
                if (previous != condition) {
                    val dao = database.noteResponseDao()
                    val direct = dao.conditionReaders(previous.recordId)
                    val roots = direct.mapNotNull { dao.forRecord(it) }.map { com.pebblepile.android.model.SourceRef(it.sourceId, it.sourceVersion) }
                    dao.dependencies().downstream(roots).forEach(::removeNoteReply)
                    dao.removeCondition(previous.recordId)
                }
            }
            database.libraryDao().put(library.copy(futureConditionJson = DbJson.encode(condition)))
        }

        override fun advanceRevision(): Long {
            if (database.libraryDao().get() == null) {
                database.libraryDao().put(LibraryEntity(revision = 0))
            }
            database.libraryDao().advance()
            return database.libraryDao().get()?.revision ?: 0
        }
    }
}
