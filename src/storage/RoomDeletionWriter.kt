package com.pebblepile.android.db

import com.pebblepile.android.model.ApiReceipt
import com.pebblepile.android.model.ConditionSetting
import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.model.TaskKind
import com.pebblepile.android.model.CoreTask
import com.pebblepile.android.model.SourceRef
import com.pebblepile.android.model.TaskState
import com.pebblepile.android.repository.DeletionAuthority
import com.pebblepile.android.repository.DeletionItem
import com.pebblepile.android.repository.DeletionJobAccess
import com.pebblepile.android.repository.DeletionLink
import com.pebblepile.android.repository.DeletionLinkKind
import com.pebblepile.android.repository.DeletionObject
import com.pebblepile.android.repository.DeletionPermission
import com.pebblepile.android.repository.DeletionPlan
import com.pebblepile.android.repository.DeletionTraversal
import com.pebblepile.android.repository.DeletionWriter
import com.pebblepile.android.repository.ReplyDependencies
import com.pebblepile.android.model.NoteReply

internal fun NoteResponseDao.dependencies() = ReplyDependencies(all().mapNotNull { row ->
    DbJson.decode<NoteReply>(row.replyJson)?.let { row.recordId to it }
}.toMap())

/** Dependency traversal and projection changes share the enclosing SQLite transaction. */
internal class RoomDeletionWriter(
    private val database: PebbleDatabase,
    private val saveTask: (CoreTask) -> Unit,
) : DeletionWriter {
    private val checkpointInputs by lazy { checkpointDependencies(database) }
    private val replies by lazy { database.noteResponseDao().all().mapNotNull { row ->
        DbJson.decode<NoteReply>(row.replyJson)?.let { row.recordId to it }
    }.toMap() }
    private val replyDependencies by lazy { ReplyDependencies(replies) }

    private fun detachedProfileOwner(ref: DeletionObject): String? {
        if (ref.type != "record_source") return null
        val owner = ref.relatedId ?: return null
        val source = SourceRef(ref.id, ref.version ?: return null)
        if (source in replies[owner]?.historySources.orEmpty()) return owner
        val record = DbJson.decode<PebbleRecord>(database.recordDao().visible(owner)?.recordJson)
        return owner.takeIf { record?.tags.orEmpty().any { tag -> tag.profile?.historyEvidence.orEmpty().any { it.source == source } } }
    }

    private fun conditionDescendants(owner: String): Set<String> {
        val dao = database.noteResponseDao()
        val direct = dao.conditionReaders(owner)
        val roots = direct.mapNotNull(dao::forRecord).map { SourceRef(it.sourceId, it.sourceVersion) }
        return direct.toSet() + replyDependencies.downstream(roots)
    }

    override fun authority(clientId: String): DeletionAuthority = DeletionAuthority(
        authorityInstanceId = "local-demo",
        libraryId = "library-local",
        generation = "current",
        principalId = "owner",
        authorizationRevision = 1,
    )

    override fun allows(
        authority: DeletionAuthority,
        permission: DeletionPermission,
        objects: Set<DeletionObject>
    ): Boolean = authority == authority("")

    override fun isDeleted(ref: DeletionObject): Boolean =
        database.deletionDao().isDeleted(ref.type, ref.id, ref.version, ref.relatedId)

    override fun item(ref: DeletionObject): DeletionItem? {
        if (isDeleted(ref)) return null
        val revision = when (ref.type) {
            "conversation" -> database.conversationDao().visible(ref.id)?.revision
            "record" -> database.recordDao().visible(ref.id)?.revision
            "source" -> database.sourceDao().all().filter { it.sourceId == ref.id && !isDeleted(it.versionRef) }
                .maxOfOrNull { it.sourceVersion }
            "source_version" -> database.sourceDao().get(ref.id, ref.version ?: return null)?.sourceVersion
            "job" -> database.taskDao().get(ref.id)?.revision
            else -> null
        }
        return revision?.let { DeletionItem(ref, it) }
    }

    private val SourceVersionEntity.versionRef
        get() = DeletionObject("source_version", sourceId, sourceVersion)

    private fun PebbleRecord.references(source: SourceRef) =
        tags.any { it.sourceRef == source || it.profile?.historyEvidence.orEmpty().any { ref -> ref.source == source } } ||
            replies[id]?.tags.orEmpty().any { it.profile?.historyEvidence.orEmpty().any { ref -> ref.source == source } } ||
            dinnerDecisions.orEmpty().any { source in it.inputSources.orEmpty() } ||
            (suggestions + dinnerDecisions.orEmpty().flatMap { it.suggestions })
                .any { entry -> entry.evidence.any { it.sourceRef == source } }

    override fun dependents(ref: DeletionObject, traversal: DeletionTraversal): List<DeletionLink> = buildList {
        if (traversal == DeletionTraversal.FULL_OBJECT && ref.type in setOf("record", "source_version", "record_source")) {
            checkpointInputs[ref].orEmpty().forEach { add(DeletionLink(it, DeletionLinkKind.DERIVED)) }
        }
        fun link(target: DeletionObject, revision: Long, kind: DeletionLinkKind) {
            if (!isDeleted(target)) add(DeletionLink(DeletionItem(target, revision), kind))
        }
        fun view(recordId: String) {
            database.recordDao().visible(recordId)?.let {
                link(DeletionObject("record", it.id), it.revision, DeletionLinkKind.RECORD_VIEW)
            }
        }
        when (ref.type) {
            "conversation" -> database.conversationDao().records(ref.id).forEach {
                link(DeletionObject("record", it.id), it.revision, DeletionLinkKind.REMOVE_WITH_INPUT)
            }
            "record" -> {
                if (traversal == DeletionTraversal.FULL_OBJECT) {
                    for (attachment in database.attachmentDao().owned(ref.id))
                        link(DeletionObject("attachment", attachment), 1, DeletionLinkKind.REMOVE_WITH_INPUT)
                    conditionDescendants(ref.id).filter { it != ref.id }.forEach(::view)
                    for (row in database.recordDao().visibleRecords()) {
                        if (row.id != ref.id && DbJson.decode<PebbleRecord>(row.recordJson)?.dinnerDecisions.orEmpty()
                                .any { it.conditionRecordId == ref.id }) view(row.id)
                    }
                    val condition = DbJson.decode<ConditionSetting>(database.libraryDao().get()?.futureConditionJson)
                    if (condition?.recordId == ref.id) {
                        link(DeletionObject("future_condition", ref.id), condition.revision, DeletionLinkKind.DERIVED)
                    }
                    val versions = database.sourceDao().visibleSources(ref.id)
                    for (source in versions) {
                        link(source.versionRef, source.sourceVersion, DeletionLinkKind.REMOVE_WITH_INPUT)
                    }
                    for (sourceId in versions.map { it.sourceId }.distinct()) {
                        val live = database.sourceDao().all().filter { it.sourceId == sourceId && !isDeleted(it.versionRef) }
                        if (live.isNotEmpty() && live.all { it.recordId == ref.id }) {
                            link(DeletionObject("source", sourceId), live.maxOf { it.sourceVersion }, DeletionLinkKind.REMOVE_WITH_INPUT)
                        }
                    }
                }
                for (row in database.taskDao().forRecord(ref.id)) {
                    val task = checkNotNull(DbJson.decode<CoreTask>(row.taskJson))
                    if (task.kind != TaskKind.DELETE_CLEANUP && task.allowedActions.isNotEmpty()) {
                        link(DeletionObject("job", task.id), task.revision, DeletionLinkKind.ACTIVE_JOB)
                    }
                }
            }
            "source" -> database.sourceDao().all().filter { it.sourceId == ref.id }.forEach {
                link(it.versionRef, it.sourceVersion, DeletionLinkKind.REMOVE_WITH_INPUT)
            }
            "source_version" -> {
                val source = SourceRef(ref.id, requireNotNull(ref.version))
                replyDependencies.downstream(listOf(source)).forEach(::view)
                val owner = database.sourceDao().get(source.sourceId, source.sourceVersion)?.recordId
                if (owner != null) view(owner)
                for (row in database.recordDao().visibleRecords()) {
                    val record = checkNotNull(DbJson.decode<PebbleRecord>(row.recordJson))
                    if (row.id != owner && record.references(source)) {
                        link(DeletionObject("record_source", ref.id, ref.version, row.id),
                            row.revision, DeletionLinkKind.REMOVE_WITH_INPUT)
                    }
                }
            }
            "record_source" -> ref.relatedId?.let { owner ->
                view(owner)
                val readerSource = detachedProfileOwner(ref)?.let {
                    DbJson.decode<PebbleRecord>(database.recordDao().visible(it)?.recordJson)?.bodySource
                }
                if (readerSource != null) replyDependencies.downstream(listOf(readerSource)).forEach(::view)
            }
        }
    }

    // This schema stores captures and record projections. Separate algorithm artifacts will
    // supply their own support groups when they enter the repository.
    override fun supportGroups(ref: DeletionObject): List<Set<DeletionObject>> = emptyList()

    override fun sourceReference(recordId: String, source: SourceRef): DeletionItem? {
        val row = database.recordDao().visible(recordId) ?: return null
        val owner = database.sourceDao().get(source.sourceId, source.sourceVersion) ?: return null
        val ref = DeletionObject("record_source", source.sourceId, source.sourceVersion, recordId)
        if (owner.recordId == recordId || isDeleted(owner.versionRef) || isDeleted(ref)) return null
        val record = checkNotNull(DbJson.decode<PebbleRecord>(row.recordJson))
        return DeletionItem(ref, row.revision).takeIf { record.references(source) }
    }

    override fun cleanupAccess(jobId: String): DeletionJobAccess? =
        database.deletionDao().job(jobId)?.let { DbJson.decode<DeletionJobAccess>(it.accessJson) }

    override fun isolate(plan: DeletionPlan, deletionRevision: Long): Boolean {
        val removed = plan.remove.map { it.ref }.toSet()
        val versions = removed.filter { it.type == "source_version" }.map { SourceRef(it.id, requireNotNull(it.version)) }
        val detachedReaders = removed.mapNotNull(::detachedProfileOwner)
        val detachedInputs = detachedReaders.mapNotNull { DbJson.decode<PebbleRecord>(database.recordDao().visible(it)?.recordJson)?.bodySource }
        val derived = replyDependencies.downstream(versions + detachedInputs) + detachedReaders +
            removed.filter { it.type == "record" }.flatMap { conditionDescendants(it.id) }
        derived.forEach(database.noteResponseDao()::remove)
        val titles = removed.filter { it.type == "record" }.mapNotNull { ref ->
            database.conversationDao().membership(ref.id)?.let { database.conversationDao().visible(it.conversationId) }
                ?.takeIf { it.titleRecordId == ref.id && it.titleOrigin != "USER" }
        }
        for (ref in removed) {
            when (ref.type) {
                "record" -> {
                    database.noteResponseDao().remove(ref.id)
                    database.noteResponseDao().removeCondition(ref.id)
                }
                "source_version" -> database.noteResponseDao().removeSource(ref.id, requireNotNull(ref.version))
            }
            database.deletionDao().putMarker(DeletionMarkerEntity(
                key = DeletionKeys.of(ref), type = ref.type, id = ref.id, version = ref.version,
                relatedId = ref.relatedId, deletedRevision = deletionRevision,
            ))
        }
        val changedRecords = plan.invalidate.filter { it.ref.type == "record" }.map { it.ref.id }.toSet()
        for (thread in titles) {
            if (DeletionObject("conversation", thread.id) in removed) continue
            val notes = database.conversationDao().records(thread.id).mapNotNull { DbJson.decode<PebbleRecord>(it.recordJson) }
            val remaining = notes.firstOrNull { it.rawText.isNotBlank() } ?: notes.firstOrNull()
            val text = remaining?.let { it.rawText.ifBlank { it.noteAttachments.firstOrNull()?.name.orEmpty() } }.orEmpty()
            database.conversationDao().put(thread.copy(title = com.pebblepile.android.algorithm.NotebookIntelligence.title(text),
                titleRecordId = remaining?.id, titleOrigin = "FIRST_NOTE", revision = thread.revision + 1))
        }
        val cancelledJobs = plan.cancel.map { it.ref.id }.toSet()
        for (item in plan.cancel) {
            val row = checkNotNull(database.taskDao().get(item.ref.id))
            val task = checkNotNull(DbJson.decode<CoreTask>(row.taskJson))
            val cancelled = task.copy(state = TaskState.CANCELLED, waitReason = null, revision = task.revision + 1)
            database.taskDao().put(row.copy(taskJson = DbJson.encode(cancelled), state = cancelled.state.name,
                revision = cancelled.revision))
        }
        val invalidatedJobs = invalidateDietCheckpoints(database, plan.invalidate)
        val decisionRecords = invalidatedJobs.mapNotNull { database.taskDao().get(it)?.recordId }
        val affectedRecords = changedRecords + decisionRecords
        for (id in affectedRecords) redactRecord(id, removed, invalidatedJobs, id in changedRecords)
        val deletedRecords = removed.filter { it.type == "record" }.map { it.id }.toSet()
        database.libraryDao().get()?.let { library ->
            val setting = DbJson.decode<ConditionSetting>(library.futureConditionJson)
            if (setting?.recordId in deletedRecords) database.libraryDao().put(library.copy(futureConditionJson = null))
        }
        for (row in database.receiptDao().all()) {
            val old = checkNotNull(DbJson.decode<ApiReceipt>(row.receiptJson))
            val updated = old.copy(
                title = old.title.takeUnless { old.recordId in deletedRecords ||
                    old.conversationId?.let { id -> DeletionObject("conversation", id) in removed } == true },
                currentRecord = old.currentRecord?.takeUnless { it.id in deletedRecords || it.id in affectedRecords },
                currentPreference = old.currentPreference?.takeUnless { it.recordId in deletedRecords },
                source = old.source?.takeUnless { DeletionObject("source_version", it.sourceId, it.sourceVersion) in removed },
                task = old.task?.let { task ->
                    if (task.id in cancelledJobs || task.id in invalidatedJobs) database.taskDao().get(task.id)?.let { DbJson.decode<CoreTask>(it.taskJson) }
                    else task
                },
            )
            if (updated != old) database.receiptDao().put(row.copy(receiptJson = DbJson.encode(updated)))
        }
        return true
    }

    private fun redactRecord(id: String, removed: Set<DeletionObject>, invalidatedJobs: Set<String>, invalidateRecord: Boolean) {
        val row = database.recordDao().get(id) ?: return
        val old = checkNotNull(DbJson.decode<PebbleRecord>(row.recordJson))
        fun loses(source: SourceRef?) = source != null && (
            DeletionObject("source_version", source.sourceId, source.sourceVersion) in removed ||
                DeletionObject("record_source", source.sourceId, source.sourceVersion, id) in removed
            )

        val owned = database.sourceDao().forRecord(id)
        val surviving = database.sourceDao().visibleSources(id)
        val losesPrimary = owned.any { it.versionRef in removed && it.text == old.rawText } &&
            surviving.none { it.text == old.rawText }
        val replacement = if (losesPrimary) surviving.firstOrNull()?.text.orEmpty() else old.rawText
        if (losesPrimary) database.conversationDao().visible(old.conversationId)?.takeIf {
            it.titleRecordId == id && it.titleOrigin != "USER"
        }?.let {
            database.conversationDao().put(it.copy(title = com.pebblepile.android.algorithm.NotebookIntelligence.title(replacement),
                revision = it.revision + 1, titleOrigin = "FIRST_NOTE"))
        }
        // Android's capture decorator derives the initial title and @people from the primary text.
        fun captureTitle(text: String): String = text.substring(0,
            text.offsetByCodePoints(0, minOf(18, text.codePointCount(0, text.length))))
        val decisions = old.dinnerDecisions?.map { decision ->
            val losesCondition = decision.conditionRecordId?.let { DeletionObject("record", it) in removed } == true
            if (decision.jobId in invalidatedJobs || losesCondition || decision.inputSources.orEmpty().any(::loses) || decision.suggestions.any { suggestion ->
                    suggestion.evidence.any { loses(it.sourceRef) }
                }) decision.copy(snapshotId = null, manifest = null, constraint = null, suggestions = emptyList(), rankingBasis = null,
                    inputSources = null, conditionRecordId = null)
            else decision
        }
        if (!invalidateRecord && decisions == old.dinnerDecisions) return
        val updated = old.copy(
            revision = old.revision + 1,
            title = if (losesPrimary && old.title == captureTitle(old.rawText)) captureTitle(replacement) else old.title,
            people = if (losesPrimary) old.people.filter { person ->
                surviving.any { source -> Regex("""@([\p{L}\p{N}_]{1,20})""").findAll(source.text)
                    .any { it.groupValues[1] == person } }
            } else old.people,
            rawText = replacement,
            bodySource = if (loses(old.bodySource)) surviving.firstOrNull { it.text == replacement }?.let {
                SourceRef(it.sourceId, it.sourceVersion)
            } else old.bodySource,
            tags = old.tags.filterNot { tag -> loses(tag.sourceRef) || (losesPrimary && tag.sourceRef == null) ||
                tag.profile?.historyEvidence.orEmpty().any { loses(it.source) } },
            // The title and reason of a suggestion can repeat a removed quote.
            suggestions = old.suggestions.filterNot { suggestion ->
                suggestion.evidence.any { loses(it.sourceRef) } || (losesPrimary && suggestion.evidence.isEmpty())
            },
            dinnerDecisions = decisions,
        )
        database.recordDao().put(row.copy(recordJson = DbJson.encode(updated), revision = updated.revision, title = updated.title))
    }

    override fun putCleanupTask(task: CoreTask, plan: DeletionPlan, access: DeletionJobAccess) {
        saveTask(task)
        database.deletionDao().putJob(
            DeletionJobEntity(
                jobId = task.id,
                planJson = DbJson.encode(plan),
                accessJson = DbJson.encode(access),
            )
        )
    }
}
