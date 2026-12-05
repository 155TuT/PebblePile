package com.pebblepile.android.service

import com.pebblepile.android.algorithm.NotebookIntelligence
import com.pebblepile.android.model.Conversation
import com.pebblepile.android.model.TitleOrigin
import com.pebblepile.android.model.TurnProcessing
import com.pebblepile.android.model.ApiReceipt
import com.pebblepile.android.model.CapturedSource
import com.pebblepile.android.model.CleanupState
import com.pebblepile.android.model.ConditionSetting
import com.pebblepile.android.model.CoreTask
import com.pebblepile.android.model.CorrectionScope
import com.pebblepile.android.model.DeletePreview
import com.pebblepile.android.model.DeleteRequest
import com.pebblepile.android.model.DeleteTarget
import com.pebblepile.android.model.DeleteTargetType
import com.pebblepile.android.model.DeletionResult
import com.pebblepile.android.model.ItemStatus
import com.pebblepile.android.model.OutcomeItem
import com.pebblepile.android.model.NoteAttachment
import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.model.ProfileClaim
import com.pebblepile.android.model.RecordTag
import com.pebblepile.android.model.SourceRef
import com.pebblepile.android.model.TagAction
import com.pebblepile.android.model.TagReviewState
import com.pebblepile.android.model.TaskAction
import com.pebblepile.android.model.TaskKind
import com.pebblepile.android.model.TaskState
import com.pebblepile.android.repository.CoreReader
import com.pebblepile.android.repository.CoreRepository
import com.pebblepile.android.repository.CoreWriter
import com.pebblepile.android.repository.DeletionJobAccess
import com.pebblepile.android.repository.DeletionObject
import com.pebblepile.android.repository.DeletionPermission
import com.pebblepile.android.repository.DeletionPlan
import com.pebblepile.android.repository.DeletionReader
import com.pebblepile.android.repository.DeletionWriter
import com.pebblepile.android.repository.OperationKey
import com.pebblepile.android.repository.RepositoryWriteException
import com.pebblepile.android.repository.StoredReceipt
import com.pebblepile.utils.toLowerHex
import java.nio.ByteBuffer
import java.security.MessageDigest
import com.pebblepile.android.model.captureInstant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

data class CaptureRequest(
    val text: String,
    val captureMethod: String,
    val operationId: String,
    val recordId: String? = null,
    val baseRevision: Long? = null,
    val capturedAt: String? = null
)

data class RecordDetail(
    val record: PebbleRecord,
    val sources: List<CapturedSource>,
    val jobIds: List<String>,
    val libraryRevision: Long,
    val futureCondition: ConditionSetting?
)

data class RecordQueryResult(val records: List<PebbleRecord>, val libraryRevision: Long)

data class LocalContext(
    val currentCondition: String?,
    val futureCondition: ConditionSetting?,
    val snapshotId: String,
    val libraryRevision: Long
)

/** Local, single-library CoreAPI. The same instance serves home capture and system sharing. */
class LocalCoreApi(
    private val repository: CoreRepository,
    private val clientId: String = "android",
    @Volatile private var autoOrganize: Boolean = true,
    private val clock: () -> String = { LocalDateTime.now().format(dateTimeFormat) },
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val decorateCreatedRecord: (PebbleRecord, SourceRef) -> PebbleRecord = ::organizeNotebookRecord,
    private val onTaskQueued: (CoreTask, Boolean) -> Unit = { _, _ -> },
    private val requiresBackgroundProcessing: (String) -> Boolean = { true },
    private val onTurnSaved: (String, SourceRef) -> Unit = { _, _ -> },
    private val attachmentDestination: () -> String? = { null },
) : CoreApi {
    private val deletionTokens by lazy { DeletionPreviewTokens() }

    override fun queryConversations(): List<Conversation> = repository.read { tx ->
        tx.conversations().asReversed().sortedByDescending { captureInstant(it.updatedAt) }
    }

    override fun conversationRecords(conversationId: String): List<PebbleRecord> = repository.read { tx ->
        tx.conversationRecords(conversationId).sortedBy { captureInstant(it.capturedAt) }
    }

    override fun recordTurn(text: String, captureMethod: String, operationId: String, conversationId: String?): ApiReceipt =
        recordTurn(text, captureMethod, operationId, conversationId, emptyList())

    override fun recordTurn(text: String, captureMethod: String, operationId: String, conversationId: String?,
                            attachments: List<NoteAttachment>): ApiReceipt {
        val destination = if (attachments.isEmpty()) null else attachmentDestination()
        return write(operationId, "record_turn", text, captureMethod, conversationId,
            *attachments.flatMap { listOf(it.id, it.name, it.mimeType, it.sizeBytes.toString()) }.toTypedArray()) { tx ->
            if ((text.isBlank() && attachments.isEmpty()) || text.codePointCount(0, text.length) > 10_000)
                return@write invalid("请输入不超过 10000 个字符的原话，或添加附件")
            if (captureMethod.isBlank()) return@write invalid("缺少记录来源")
            val now = clock()
            val id = newId()
            val thread = if (conversationId == null) Conversation(newId(), NotebookIntelligence.title(text.ifBlank { attachments.first().name }), now, titleRecordId = id)
                else tx.conversation(conversationId)?.let { previous ->
                    val updated = previous.copy(updatedAt = now, revision = previous.revision + 1)
                    if (text.isNotBlank() && previous.titleOrigin == TitleOrigin.FIRST_NOTE &&
                        tx.record(previous.titleRecordId.orEmpty())?.rawText?.isBlank() == true)
                        updated.copy(title = NotebookIntelligence.title(text), titleRecordId = id)
                    else updated
                }
                    ?: return@write invalid("对话已删除，请新建对话")
            val source = SourceRef(newId(), 1)
            if (!tx.claimAttachments(id, attachments)) return@write invalid("附件已失效，请重新选择")
            val record = PebbleRecord(id, text, now, captureMethod, bodySource = source,
                processing = initialProcessing(thread.id, attachments, destination), attachments = attachments.ifEmpty { null })
            tx.putConversation(thread)
            tx.putRecord(record)
            tx.putSource(CapturedSource(source, id, text, captureMethod, now))
            saved(record, "已保存在本机").copy(source = source, conversationId = thread.id)
        }
    }

    private fun initialProcessing(thread: String, attachments: List<NoteAttachment>, destination: String?) =
        if (attachments.isNotEmpty() && destination == null) TurnProcessing(thread, com.pebblepile.android.model.ResponseStage.LOCAL_ONLY)
        else TurnProcessing(thread, attachmentDestination = destination.takeIf { attachments.isNotEmpty() })

    override fun renameConversation(conversationId: String, baseRevision: Long, title: String, operationId: String): ApiReceipt =
        write(operationId, "rename_conversation", conversationId, baseRevision.toString(), title) { tx ->
            val name = title.trim()
            if (name.isEmpty() || name.codePointCount(0, name.length) > 100 || name.any(Char::isISOControl))
                return@write invalid("请输入 1 至 100 个字符的单行名称")
            val old = tx.conversation(conversationId) ?: return@write invalid("对话已删除")
            if (old.revision != baseRevision) return@write ApiReceipt(false, conflict = true, currentRevision = old.revision,
                message = "对话已更新，请重新改名", code = "REVISION_CONFLICT")
            val updated = old.copy(title = name, revision = old.revision + 1, titleOrigin = TitleOrigin.USER, titleRecordId = null)
            tx.putConversation(updated)
            ApiReceipt(true, revision = updated.revision, title = name, conversationId = old.id)
        }

    override fun setAutoOrganize(enabled: Boolean) {
        autoOrganize = enabled
    }

    override suspend fun recordExperience(
        text: String,
        captureMethod: String,
        operationId: String,
        recordId: String?,
        baseRevision: Long?
    ): ApiReceipt = recordExperience(CaptureRequest(text, captureMethod, operationId, recordId, baseRevision))

    override fun recordExperience(request: CaptureRequest): ApiReceipt = write(
        request.operationId, "record_experience", request.text, request.captureMethod,
        request.recordId, request.baseRevision?.toString(), request.capturedAt
    ) { tx ->
        if (request.text.isBlank() || request.text.codePointCount(0, request.text.length) > 10_000) {
            return@write invalid("请输入 1 至 10000 个字符的原话")
        }
        if (request.captureMethod.isBlank()) return@write invalid("缺少记录来源")
        if (request.capturedAt != null && captureInstant(request.capturedAt) == null) {
            return@write invalid("请使用有效的记录时间")
        }
        if (request.recordId == null && request.baseRevision != null) {
            return@write invalid("新增记录无需提供基准修订")
        }
        val old = request.recordId?.let { tx.record(it) }
        if (request.recordId != null) {
            if (old == null) return@write invalid("记录不存在")
            checkRevision(tx, old, request.baseRevision)?.let { return@write it }
        }
        val recordId = old?.id ?: newId()
        val capturedAt = request.capturedAt ?: clock()
        val source = SourceRef(newId(), 1)
        val organize = autoOrganize
        val record = old?.copy(revision = old.revision + 1) ?: run {
            val captured = PebbleRecord(recordId, request.text, capturedAt, request.captureMethod, bodySource = source)
            if (organize) decorateCreatedRecord(captured, source) else captured
        }
        tx.putRecord(record)
        tx.putSource(CapturedSource(source, recordId, request.text, request.captureMethod, capturedAt))
        saved(record, "已保存").copy(source = source,
            jobId = enqueue(tx, record, TaskKind.ORGANIZE, organize && requiresBackgroundProcessing(request.text)))
    }

    override suspend fun getRecord(recordId: String): PebbleRecord? = getRecordDetail(recordId)?.record

    override fun getRecordDetail(recordId: String, sourceRef: SourceRef?): RecordDetail? = repository.read { tx ->
        val record = tx.record(recordId) ?: return@read null
        val sources = tx.sources(recordId).filter { sourceRef == null || it.ref == sourceRef }
        if (sourceRef != null && sources.isEmpty()) return@read null
        val tasks = tx.tasks(recordId).filter { canReadTask(tx, it) }
        val preference = tx.futureCondition
        RecordDetail(record.withPublishedSuggestions(preference), sources, tasks.map { it.id }, tx.revision, preference)
    }

    override suspend fun recentRecords(): List<PebbleRecord> = queryRecords().records

    override fun exportMemoryMarkdown(): String = repository.read { tx ->
        val records = tx.records().asReversed().sortedByDescending { captureInstant(it.capturedAt) }
        com.pebblepile.android.algorithm.memoryMarkdown(tx, records)
    }

    override fun queryRecords(tags: Set<String>): RecordQueryResult = repository.read { tx ->
        val preference = tx.futureCondition
        val records = tx.records().asReversed().filter { record ->
            tags.all { name -> record.tags.any { it.name == name && !it.excluded } }
        }.map { record -> record to captureInstant(record.capturedAt) }
            .sortedByDescending { it.second }
            .map { it.first.withPublishedSuggestions(preference) }
        RecordQueryResult(records, tx.revision)
    }

    override fun queryContext(recordId: String): LocalContext? = repository.read { tx ->
        val record = tx.record(recordId) ?: return@read null
        LocalContext(
            record.currentGoalCondition,
            tx.futureCondition,
            "local-${record.id}-${record.revision}-${tx.futureCondition?.revision ?: 0}",
            tx.revision
        )
    }

    override fun queryNotebookData(): NotebookData = repository.read { tx ->
        val records = tx.records().asReversed().sortedByDescending { captureInstant(it.capturedAt) }
        NotebookData(records, tx.sourceVersionCount())
    }

    override fun updateRecordTitle(recordId: String, baseRevision: Long, title: String, operationId: String): ApiReceipt =
        changeRecord(recordId, baseRevision, operationId, "update_record", title) { tx, record ->
            if (title.isBlank()) return@changeRecord invalid("记录标题不能为空")
            val updated = record.copy(title = title, revision = record.revision + 1)
            tx.putRecord(updated)
            saved(updated, "记录标题已更新").copy(title = updated.title)
        }

    override fun editRecord(
        recordId: String, baseRevision: Long, title: String, text: String, operationId: String,
    ): ApiReceipt {
        // Read the destination before holding Room's write transaction. Publication locks configuration first.
        val destination = attachmentDestination()
        return changeRecord(recordId, baseRevision, operationId, "edit_record", title, text) { tx, old ->
            if ((text.isBlank() && old.noteAttachments.isEmpty()) || text.codePointCount(0, text.length) > 10_000) {
                return@changeRecord invalid("请输入不超过 10000 个字符的正文，或保留附件")
            }
            if (old.isGoal && title.isBlank()) return@changeRecord invalid("事项名称不能为空")
            val next = old.copy(revision = old.revision + 1, title = title.trim(), rawText = text)
            if (text == old.rawText) {
                tx.putRecord(next)
                return@changeRecord saved(next, "记录已更新")
            }
            val owned = tx.sources(recordId).filter { it.recordId == recordId }
            val primary = owned.find { it.ref == old.bodySource } ?: owned.firstOrNull { it.text == old.rawText }
            // Some migrated notes have only a text projection. Keep their original as version one.
            val sourceId = primary?.ref?.sourceId ?: newId()
            val previousVersion = if (primary != null) {
                owned.filter { it.ref.sourceId == sourceId }.maxOf { it.ref.sourceVersion }
            } else if (old.rawText.isNotBlank()) {
                tx.putSource(CapturedSource(SourceRef(sourceId, 1), recordId, old.rawText, old.captureMethod, old.capturedAt))
                1L
            } else 0L
            val source = CapturedSource(SourceRef(sourceId, previousVersion + 1), recordId, text,
                primary?.captureMethod ?: old.captureMethod, primary?.capturedAt ?: old.capturedAt)
            val managed = old.processing != null
            val organize = !managed && autoOrganize
            val updated = revisedProjection(next, owned, primary?.ref, source.ref, organize)
                .copy(modelReply = null, processing = old.processing?.let { initialProcessing(it.conversationId, old.noteAttachments, destination) })
            tx.conversation(old.conversationId)?.takeIf { it.titleRecordId == recordId && it.titleOrigin != TitleOrigin.USER }?.let {
                val nextTitleNote = if (text.isNotBlank()) updated else
                    tx.conversationRecords(it.id).firstOrNull { other -> other.id != recordId && other.rawText.isNotBlank() } ?: updated
                val name = nextTitleNote.rawText.ifBlank { nextTitleNote.noteAttachments.firstOrNull()?.name.orEmpty() }
                tx.putConversation(it.copy(title = NotebookIntelligence.title(name), titleRecordId = nextTitleNote.id,
                    titleOrigin = TitleOrigin.FIRST_NOTE, revision = it.revision + 1))
            }
            primary?.ref?.let { previous ->
                tx.invalidateProfileReaders(previous)
                // Reviewed proposals can outlive their model reply. Retract a cross-record
                // inference when a cited version changes, including copies kept for review.
                for (reader in tx.records()) {
                    val tags = reader.tags.filterNot { tag -> tag.profile?.historyEvidence.orEmpty().any { it.source == previous } }
                    if (tags.size != reader.tags.size) tx.putRecord(reader.copy(tags = tags, revision = reader.revision + 1))
                }
            }
            if (old.modelReply != null) tx.removeNoteReply(recordId)
            tx.putRecord(updated)
            tx.putSource(source)
            saved(updated, "记录已更新").copy(source = source.ref, conversationId = updated.processing?.conversationId,
                jobId = enqueue(tx, updated, TaskKind.ORGANIZE, organize && requiresBackgroundProcessing(text)))
        }
    }

    private fun revisedProjection(
        record: PebbleRecord, owned: List<CapturedSource>, previous: SourceRef?, source: SourceRef, organize: Boolean,
    ): PebbleRecord {
        val retained = record.tags.filter { tag ->
            tag.userReviewed || tag.excluded || tag.reviewState == TagReviewState.CONFIRMED ||
                (tag.sourceRef != null && tag.sourceRef.sourceId != previous?.sourceId)
        }
        val generated = if (organize) decorateCreatedRecord(record.copy(bodySource = source, people = emptyList(),
            tags = emptyList(), modelReply = null), source) else null
        // 0.1.0 assigned positional IDs to two rules. Recover the original topic even when a user renamed it.
        val reviewedTopics = retained.mapNotNull { tag ->
            val index = tag.id.removePrefix("${record.id}:rule-").toIntOrNull()
            if (tag.algorithmVersion != "local-rules-0.1" || index == null) return@mapNotNull null
            val original = owned.firstOrNull { it.ref == tag.sourceRef }?.text ?: return@mapNotNull null
            buildList {
                if (original.contains(Regex("吃|饭|汤|晚餐|预算"))) add("饮食")
                if (original.contains(Regex("加班|工作|忙|省事"))) add("加班")
            }.getOrNull(index)
        }.toSet()
        val computed = generated?.tags.orEmpty().filter { tag ->
            tag.name !in reviewedTopics && retained.none { it.id == tag.id || it.name == tag.name }
        }
        return record.copy(
            bodySource = source,
            people = generated?.people.orEmpty(),
            tags = retained + computed,
            supersededDinnerDecisionId = record.dinnerDecisions?.lastOrNull()?.id,
            suggestions = emptyList(),
        )
    }

    override fun previewDeleteMemory(target: DeleteTarget): ApiReceipt {
        if (target.id.isBlank()) return invalid("缺少删除目标")
        val ref = target.ref()
        return repository.read { tx ->
            val storage = tx.deletion ?: return@read deletionUnavailable()
            val permission = DeletionPermission.DELETE
            val authority = storage.authority(clientId) ?: return@read forbidden()
            if (!storage.allows(authority, permission, setOf(ref))) return@read forbidden()
            if (storage.isDeleted(ref)) return@read targetUnavailable(deleted = true, tx.revision)
            val item = storage.item(ref) ?: return@read targetUnavailable(deleted = false, tx.revision)
            val plan = planDeletion(storage, item)
            if (!storage.allows(authority, permission, plan.affectedObjects)) return@read forbidden()
            val previewId = deletionTokens.issue(authority, clientId, target, tx.revision, plan)
            ApiReceipt(
                success = true,
                libraryRevision = tx.revision,
                deletePreview = DeletePreview(target, previewId, tx.revision, plan.impact())
            )
        }
    }

    override fun deleteMemory(request: DeleteRequest): ApiReceipt {
        val (target, previewId, baseRevision, operationId) = request
        if (target.id.isBlank() || previewId.isBlank() || baseRevision < 0) return invalid("删除请求参数无效")
        val ref = target.ref()
        val permission = DeletionPermission.DELETE
        val hash = requestHash("delete_memory", ref.type, ref.id, previewId, baseRevision.toString())
        return commit(operationId, hash, authorize = { tx, previous ->
            authorizeDeletion(tx, permission, setOf(ref), previous)
        }) { tx ->
            val storage = checkNotNull(tx.deletion)
            val authority = storage.authority(clientId) ?: return@commit WriteResult(forbidden())
            if (storage.isDeleted(ref)) return@commit WriteResult(targetUnavailable(deleted = true, tx.revision))
            val item = storage.item(ref) ?: return@commit WriteResult(targetUnavailable(deleted = false, tx.revision))
            val plan = planDeletion(storage, item)
            val scope = plan.affectedObjects
            if (!storage.allows(authority, permission, scope)) return@commit WriteResult(forbidden())
            val expected = deletionTokens.issue(authority, clientId, target, tx.revision, plan)
            if (baseRevision != tx.revision || !deletionTokens.matches(previewId, expected)) {
                return@commit WriteResult(deleteConflict(tx.revision))
            }

            val recordId = target.id.takeIf { target.type == DeleteTargetType.RECORD }
            val jobId = isolate(storage, plan, tx.revision + 1, recordId, DeletionJobAccess(permission, scope))
            val cleanupState = if (jobId == null) CleanupState.COMPLETE else CleanupState.PENDING
            WriteResult(ApiReceipt(
                success = true,
                message = "已删除",
                jobId = jobId,
                deletion = DeletionResult(target, plan.impact(), cleanupState)
            ), scope)
        }
    }

    override fun removeSourceReference(
        recordId: String,
        baseRevision: Long,
        sourceRef: SourceRef,
        operationId: String
    ): ApiReceipt {
        if (recordId.isBlank() || sourceRef.sourceId.isBlank() || sourceRef.sourceVersion < 1 || baseRevision < 1) {
            return invalid("移除引用参数无效")
        }
        val recordRef = DeletionObject("record", recordId)
        val referenceRef = DeletionObject("record_source", sourceRef.sourceId, sourceRef.sourceVersion, recordId)
        val permission = DeletionPermission.REVISE
        val hash = requestHash(
            "update_record", recordId, baseRevision.toString(), "remove_source_reference",
            sourceRef.sourceId, sourceRef.sourceVersion.toString()
        )
        return commit(operationId, hash, authorize = { tx, previous ->
            authorizeDeletion(tx, permission, setOf(recordRef, referenceRef), previous)
        }) { tx ->
            val storage = checkNotNull(tx.deletion)
            val record = tx.record(recordId)
                ?: return@commit WriteResult(targetUnavailable(storage.isDeleted(recordRef), tx.revision))
            if (record.revision != baseRevision) return@commit WriteResult(conflict(recordId, record.revision))
            val item = storage.sourceReference(recordId, sourceRef)
                ?: return@commit WriteResult(targetUnavailable(storage.isDeleted(referenceRef), tx.revision))
            val plan = planDeletion(storage, item)
            val scope = plan.affectedObjects + recordRef
            if (!storage.allows(clientId, permission, scope)) return@commit WriteResult(forbidden())
            val jobId = isolate(storage, plan, tx.revision + 1, recordId, DeletionJobAccess(permission, scope))
            val current = checkNotNull(tx.record(recordId))
            WriteResult(saved(current, "已移除引用").copy(jobId = jobId), scope)
        }
    }

    override suspend fun reviseTags(recordId: String, baseRevision: Long, tagId: String, operationId: String): ApiReceipt =
        reviseTag(recordId, baseRevision, tagId, TagAction.EXCLUDE, null, operationId)

    override suspend fun saveProfileTag(
        recordId: String, source: SourceRef, tagId: String?, name: String, quote: String,
        dimension: String, scope: String, direction: String, baseRevision: Long, operationId: String,
    ): ApiReceipt = changeRecord(recordId, baseRevision, operationId, "save_profile_tag", source.sourceId,
        source.sourceVersion.toString(), tagId.orEmpty(), name, quote, dimension, scope, direction) { tx, record ->
        val statement = name.trim()
        val concept = dimension.trim()
        val applies = scope.trim().ifEmpty { "一般" }
        val excerpt = quote.trim()
        fun valid(value: String, limit: Int) = value.isNotEmpty() && value.none(Char::isISOControl) &&
            value.codePointCount(0, value.length) <= limit
        if (!valid(statement, 80) || !valid(concept, 32) || !valid(applies, 48) ||
            direction !in setOf("prefer", "avoid", "neutral")) return@changeRecord invalid("请核对判断、维度、条件和方向")
        if (source != record.bodySource || excerpt.isEmpty() || excerpt.codePointCount(0, excerpt.length) > 200 ||
            tx.sources(recordId).none { it.recordId == recordId && it.ref == source && it.text.contains(excerpt) }) {
            return@changeRecord invalid("请从本条当前版本选择不超过 200 字的原话")
        }
        val prior = tagId?.let { id -> record.tags.find { it.id == id } }
        if (tagId != null && (prior?.profile == null || prior.sourceRef != source)) return@changeRecord invalid("画像或来源版本已更新")
        val tag = RecordTag(tagId ?: "$recordId:manual:${newId()}", statement, excerpt, "user-profile-1",
            reviewState = TagReviewState.CONFIRMED, sourceRef = source, userReviewed = true,
            profile = ProfileClaim(concept, applies, direction, if (direction == "neutral") "withdrawal" else "explicit"))
        val updated = record.copy(revision = record.revision + 1,
            tags = if (prior == null) record.tags + tag else record.tags.map { if (it.id == tag.id) tag else it })
        tx.invalidateProfileReaders(source)
        tx.putRecord(updated)
        saved(updated, "画像判断已确认")
    }

    override suspend fun reviseTag(
        recordId: String,
        baseRevision: Long,
        tagId: String,
        action: TagAction,
        name: String?,
        operationId: String,
    ): ApiReceipt = changeRecord(
        recordId, baseRevision, operationId,
        if (action == TagAction.EXCLUDE) "revise_tags" else "revise_tag",
        *(if (action == TagAction.EXCLUDE) arrayOf(tagId) else arrayOf(tagId, action.name, name.orEmpty())),
    ) { tx, record ->
        val target = record.tags.find { it.id == tagId } ?: return@changeRecord invalid("标签不存在")
        if (target.profile != null && action != TagAction.EXCLUDE && target.sourceRef != record.bodySource)
            return@changeRecord invalid("原文已更新，请用当前版本重新核实判断")
        if (action == TagAction.CONFIRM && !target.profile?.historyEvidence.isNullOrEmpty()) {
            val available = tx.sources(recordId).associateBy { it.ref }
            if (target.sourceQuote !in record.rawText || target.profile!!.historyEvidence.orEmpty().any { link ->
                    val cited = available[link.source]
                    cited == null || link.quote !in cited.text || tx.record(cited.recordId)?.bodySource != link.source
                }) return@changeRecord invalid("较早的引文已更新，请用当前来源重新核实判断")
        }
        if (action == TagAction.MODIFY && name.isNullOrBlank()) return@changeRecord invalid("修改后的标签不能为空")
        val updated = record.copy(
            revision = record.revision + 1,
            tags = record.tags.map { tag ->
                if (tag.id != tagId) tag else when (action) {
                    TagAction.CONFIRM -> tag.copy(excluded = false, reviewState = TagReviewState.CONFIRMED)
                    TagAction.MODIFY -> tag.copy(name = name!!.trim(), excluded = false, reviewState = TagReviewState.CONFIRMED,
                        profile = tag.profile?.copy(mechanism = null, alternative = null, historyEvidence = null))
                    TagAction.EXCLUDE -> tag.copy(excluded = true, reviewState = TagReviewState.CONFIRMED)
                    TagAction.REVIEW -> tag.copy(excluded = false, reviewState = TagReviewState.NEEDS_REVIEW)
                }.copy(userReviewed = true)
            },
        )
        target.sourceRef?.let(tx::invalidateProfileReaders)
        tx.putRecord(updated)
        val message = when (action) {
            TagAction.CONFIRM -> if (record.tags.single { it.id == tagId }.excluded) "标签已恢复" else "标签已确认"
            TagAction.MODIFY -> "标签已修改"
            TagAction.EXCLUDE -> "已排除标签"
            TagAction.REVIEW -> "标签已标记为待核对"
        }
        saved(updated, message)
    }

    override suspend fun updateRecordGoal(
        recordId: String,
        baseRevision: Long,
        title: String,
        status: ItemStatus,
        operationId: String,
    ): ApiReceipt = changeRecord(
        recordId, baseRevision, operationId, "update_record_goal", title, status.name,
    ) { tx, record ->
        if (title.isBlank()) return@changeRecord invalid("事项名称不能为空")
        val updated = record.copy(
            revision = record.revision + 1,
            title = title.trim(),
            itemStatus = status,
            goalEnabled = true,
        )
        tx.putRecord(updated)
        saved(updated, "事项信息已更新")
    }

    override suspend fun recordOutcome(
        recordId: String, baseRevision: Long, choice: String, experience: String, operationId: String,
        decisionId: String?,
    ): ApiReceipt = changeRecord(recordId, baseRevision, operationId, "record_outcome", choice, experience,
        *listOfNotNull(decisionId).toTypedArray()) { tx, record ->
        if (choice.isBlank() && experience.isBlank()) return@changeRecord invalid("请补充实际选择或体验")
        if (decisionId != null && record.dinnerDecisions.orEmpty().none { it.id == decisionId && !it.redacted }) {
            return@changeRecord invalid("建议已失效或不属于这条记录，请核对后再提交。")
        }
        val outcome = OutcomeItem(newId(), choice, experience, clock(), decisionId)
        val updated = record.copy(
            revision = record.revision + 1,
            outcomes = record.outcomes + outcome,
        )
        tx.putRecord(updated)
        saved(updated, "实际反馈已保存").copy(
            outcomeId = outcome.id,
            decisionId = outcome.decisionId,
        )
    }

    private fun PebbleRecord.withPublishedSuggestions(preference: ConditionSetting?): PebbleRecord {
        val decisions = dinnerDecisions ?: return copy(suggestions = suggestions.filterNot {
            it.id == "$id:suggestion" && it.title == "优先选择准备简单的晚餐" &&
                it.reason == "示例依据：记录中提到了时间紧张或希望省事。正式建议由团队任务模块提供。"
        })
        val latest = decisions.lastOrNull()
        if (latest != null && latest.preferenceRevision != (preference?.revision ?: 0L)) {
            return copy(supersededDinnerDecisionId = latest.id, suggestions = emptyList())
        }
        return copy(suggestions = currentDinnerDecision?.suggestions.orEmpty())
    }

    override suspend fun reviseMemory(
        recordId: String, baseRevision: Long, condition: String, scope: CorrectionScope, operationId: String,
        basePreferenceRevision: Long?
    ): ApiReceipt = changeRecord(recordId, baseRevision, operationId, "revise_memory", condition, scope.name,
        *listOfNotNull(basePreferenceRevision?.takeIf { it != 0L }?.toString()).toTypedArray()) { tx, record ->
        if (condition.isBlank()) return@changeRecord invalid("适用条件不能为空")
        if (scope == CorrectionScope.FUTURE && (basePreferenceRevision ?: 0L) != (tx.futureCondition?.revision ?: 0L)) {
            return@changeRecord conflict(recordId, record.revision).copy(
                currentRecord = record.withPublishedSuggestions(tx.futureCondition), currentPreference = tx.futureCondition,
                message = "长期条件已更新，请核对当前条件后再提交。"
            )
        }
        val updated = record.copy(
            currentCondition = condition,
            conditionScope = scope,
            revision = record.revision + 1,
            currentGoalCondition = if (scope == CorrectionScope.THIS_TIME) condition else record.currentGoalCondition,
            goalEnabled = if (scope == CorrectionScope.THIS_TIME) true else record.goalEnabled,
            supersededDinnerDecisionId = if (scope == CorrectionScope.THIS_TIME && condition != record.currentGoalCondition)
                record.dinnerDecisions?.lastOrNull()?.id else record.supersededDinnerDecisionId,
        )
        tx.putRecord(updated)
        if (scope == CorrectionScope.THIS_TIME) {
            saved(updated, "仅本次条件已更新")
        } else {
            tx.setFutureCondition(ConditionSetting(condition, recordId, tx.revision + 1))
            saved(updated, "已保存为以后适用的明确偏好")
        }
    }

    override fun getTask(jobId: String): CoreTask? = repository.read { taskForCaller(it, jobId) }

    override fun controlTask(jobId: String, baseRevision: Long, action: TaskAction, operationId: String): ApiReceipt =
        write(operationId, "control_task", jobId, baseRevision.toString(), action.name) { tx ->
            val task = taskForCaller(tx, jobId) ?: return@write invalid("任务不存在")
            if (task.revision != baseRevision) {
                return@write conflict(task.recordId, task.revision).copy(jobId = task.id, task = task)
            }
            if (action !in task.allowedActions) return@write invalid("当前任务状态不支持此操作")
            val updated = when (action) {
                TaskAction.PAUSE -> task.copy(state = TaskState.WAITING, waitReason = "user_paused")
                TaskAction.RESUME -> task.copy(state = TaskState.QUEUED, waitReason = null)
                TaskAction.CANCEL -> task.copy(state = TaskState.CANCELLED, waitReason = null)
                TaskAction.RETRY -> task.copy(state = TaskState.QUEUED, waitReason = null, phase = "retry_queued")
            }.copy(revision = task.revision + 1)
            tx.putTask(updated)
            ApiReceipt(true, recordId = updated.recordId, jobId = updated.id, task = updated)
        }

    private fun changeRecord(
        recordId: String,
        baseRevision: Long,
        operationId: String,
        method: String,
        vararg params: String,
        change: (CoreWriter, PebbleRecord) -> ApiReceipt
    ): ApiReceipt = write(operationId, method, recordId, baseRevision.toString(), *params) { tx ->
        val record = tx.record(recordId) ?: return@write invalid("记录不存在")
        val conflict = checkRevision(tx, record, baseRevision)
        conflict ?: change(tx, record)
    }

    private fun write(
        operationId: String,
        method: String,
        vararg params: String?,
        apply: (CoreWriter) -> ApiReceipt
    ): ApiReceipt = commit(operationId, requestHash(method, *params)) { WriteResult(apply(it)) }

    private data class WriteResult(val receipt: ApiReceipt, val deletionScope: Set<DeletionObject> = emptySet())

    private fun commit(
        operationId: String,
        hash: String,
        authorize: (CoreWriter, StoredReceipt?) -> ApiReceipt? = { _, _ -> null },
        apply: (CoreWriter) -> WriteResult
    ): ApiReceipt {
        if (operationId.isBlank()) return invalid("缺少操作标识")
        val key = OperationKey(clientId, operationId)
        var wake: CoreTask? = null
        var replace = false
        val receipt = try {
            repository.write { tx ->
                val previous = tx.receipt(key)
                authorize(tx, previous?.takeIf { it.requestHash == hash })?.let { return@write it }
                if (previous != null) {
                    return@write if (previous.requestHash == hash) {
                        wake = previous.receipt.jobId?.let(tx::task)?.takeIf { it.state == TaskState.QUEUED }
                        previous.receipt
                    }
                    else invalid("操作标识已用于其他内容").copy(reason = "OPERATION_ID_REUSED", libraryRevision = tx.revision)
                }
                val (result, scope) = apply(tx)
                if (!result.success) return@write result.copy(libraryRevision = tx.revision)
                val committed = result.copy(libraryRevision = tx.advanceRevision())
                tx.putReceipt(key, StoredReceipt(hash, committed, scope))
                wake = committed.jobId?.let(tx::task)?.takeIf { it.state == TaskState.QUEUED }
                // A fresh resume or retry must supersede a still-finishing Worker for the old lease.
                replace = committed.task != null
                committed
            }
        } catch (_: RepositoryWriteException) {
            ApiReceipt(false, message = "保存失败，请重试", code = "PROCESSING_FAILED", nextAction = "retry", retryable = true)
        }
        if (receipt.success) wake?.let { onTaskQueued(it, replace) }
        if (receipt.success && receipt.conversationId != null && receipt.recordId != null && receipt.source != null)
            onTurnSaved(receipt.recordId, receipt.source)
        return receipt
    }

    private fun authorizeDeletion(
        tx: CoreWriter,
        permission: DeletionPermission,
        roots: Set<DeletionObject>,
        previous: StoredReceipt?
    ): ApiReceipt? {
        val storage = tx.deletion ?: return deletionUnavailable()
        val scope = previous?.deletionScope.orEmpty() + roots
        return if (storage.allows(clientId, permission, scope)) null else forbidden()
    }

    private fun DeletionReader.allows(clientId: String, permission: DeletionPermission, scope: Set<DeletionObject>): Boolean {
        val authority = authority(clientId) ?: return false
        return allows(authority, permission, scope)
    }

    private fun isolate(
        storage: DeletionWriter,
        plan: DeletionPlan,
        revision: Long,
        recordId: String?,
        access: DeletionJobAccess
    ): String? {
        if (!storage.isolate(plan, revision)) return null
        val task = CoreTask(newId(), recordId, TaskKind.DELETE_CLEANUP, revision, phase = "isolated")
        storage.putCleanupTask(task, plan, access)
        return task.id
    }

    private fun taskForCaller(tx: CoreReader, jobId: String): CoreTask? =
        tx.task(jobId)?.takeIf { canReadTask(tx, it) }

    private fun canReadTask(tx: CoreReader, task: CoreTask): Boolean {
        if (task.kind != TaskKind.DELETE_CLEANUP) return true
        val storage = tx.deletion ?: return false
        val access = storage.cleanupAccess(task.id) ?: return false
        return storage.allows(clientId, access.permission, access.objects)
    }

    private fun deletionUnavailable() = ApiReceipt(
        false, message = "删除仓储尚未接入", code = "PROCESSING_FAILED", reason = "DELETION_STORAGE_UNAVAILABLE"
    )

    private fun forbidden() = ApiReceipt(false, message = "当前授权范围无法执行此操作", code = "FORBIDDEN")

    private fun targetUnavailable(deleted: Boolean, revision: Long) = if (deleted) {
        invalid("目标已删除").copy(reason = "TARGET_DELETED", libraryRevision = revision)
    } else {
        invalid("目标不存在").copy(reason = "TARGET_NOT_FOUND", libraryRevision = revision)
    }

    private fun deleteConflict(revision: Long) = ApiReceipt(
        false, message = "删除影响范围已变化，请重新预览并确认。", conflict = true,
        code = "REVISION_CONFLICT", currentRevision = revision, nextAction = "preview_again"
    )

    private fun enqueue(tx: CoreWriter, record: PebbleRecord, kind: TaskKind, enabled: Boolean = autoOrganize): String? {
        if (!enabled) return null
        val task = CoreTask(newId(), record.id, kind, record.revision)
        tx.putTask(task)
        return task.id
    }

    private fun checkRevision(tx: CoreReader, record: PebbleRecord, baseRevision: Long?): ApiReceipt? = when {
        baseRevision == null -> invalid("修改记录需要基准修订")
        record.revision != baseRevision -> conflict(record.id, record.revision)
            .copy(currentRecord = record.withPublishedSuggestions(tx.futureCondition))
        else -> null
    }

    private fun saved(record: PebbleRecord, message: String) = ApiReceipt(true, record.id, record.revision, message)

    private fun invalid(message: String) = ApiReceipt(false, message = message, code = "INVALID_INPUT")

    private fun conflict(recordId: String?, revision: Long) = ApiReceipt(
        false, recordId, message = "内容已更新，请核对当前版本后重试。",
        conflict = true, currentRevision = revision, code = "REVISION_CONFLICT", nextAction = "review_current_revision"
    )

    private fun requestHash(method: String, vararg params: String?): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (part in listOf("0.1.0", method) + params) {
            val bytes = part?.toByteArray(Charsets.UTF_8)
            digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(bytes?.size ?: -1).array())
            if (bytes != null) digest.update(bytes)
        }
        return digest.digest().toLowerHex()
    }

    private companion object {
        val dateTimeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    }
}
