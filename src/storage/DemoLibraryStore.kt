package com.pebblepile.android.db

import android.content.SharedPreferences
import com.pebblepile.android.model.ApiReceipt
import com.pebblepile.android.model.CapturedSource
import com.pebblepile.android.model.ClaimEvidence
import com.pebblepile.android.model.CleanupState
import com.pebblepile.android.model.ConditionSetting
import com.pebblepile.android.model.CoreTask
import com.pebblepile.android.model.CorrectionScope
import com.pebblepile.android.model.DeleteTarget
import com.pebblepile.android.model.DeleteTargetType
import com.pebblepile.android.model.DeletionImpact
import com.pebblepile.android.model.DeletionResult
import com.pebblepile.android.model.EvidenceItem
import com.pebblepile.android.model.ItemStatus
import com.pebblepile.android.model.retireLegacyFollowUp
import com.pebblepile.android.model.OutcomeItem
import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.model.ProfileClaim
import com.pebblepile.android.model.RecordTag
import com.pebblepile.android.model.SourceRef
import com.pebblepile.android.model.SuggestionItem
import com.pebblepile.android.model.TagReviewState
import com.pebblepile.android.model.TaskKind
import com.pebblepile.android.model.TaskState
import com.pebblepile.android.repository.CoreRepository
import com.pebblepile.android.repository.DeletionObject
import com.pebblepile.android.repository.OperationKey
import com.pebblepile.android.repository.RepositoryWriteException
import com.pebblepile.android.repository.StoredReceipt
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class DemoLibraryStore(private val preferences: SharedPreferences) {
    fun repository(): CoreRepository {
        val loaded = try {
            load()
        } catch (_: JSONException) {
            null
        }
        return SnapshotCoreRepository(loaded ?: DemoLibrary()) { library ->
            // Keep unreadable data intact so a later save cannot overwrite it.
            if (loaded == null) throw RepositoryWriteException()
            persist(library)
        }
    }

    internal fun load(): DemoLibrary {
        val state = preferences.getString("core_state", null)?.let { JSONObject(it) }
        val sources = state?.objects("sources").orEmpty().map { source ->
            CapturedSource(
                source.sourceRef(), source.getString("recordId"), source.getString("text"),
                source.getString("captureMethod"), source.getString("capturedAt")
            )
        }.associateByTo(linkedMapOf()) { it.ref }
        val sourcesByRecord = sources.values.groupBy { it.recordId }
        val records = JSONArray(preferences.getString("records", null) ?: "[]").objects()
            .map { decodeRecord(it, if (state == null) null else sourcesByRecord) }
            .associateByTo(linkedMapOf()) { it.id }
        if (state == null) {
            // Records written by the original demo had only one source and no stored receipts.
            val initialSources = records.values.map { record ->
                val ref = SourceRef("${record.id}:source", 1)
                CapturedSource(ref, record.id, record.rawText, record.captureMethod, record.capturedAt)
            }
            val revision = records.values.maxOfOrNull { it.revision } ?: 0
            val future = records.values.filter { it.conditionScope == CorrectionScope.FUTURE && it.currentCondition.isNotBlank() }
                .distinctBy { it.currentCondition }.singleOrNull()
            return DemoLibrary(
                revision = revision,
                futureCondition = future?.let { ConditionSetting(it.currentCondition, it.id, revision) },
                records = records,
                sources = initialSources.associateByTo(linkedMapOf()) { it.ref }
            )
        }
        val tasks = state.objects("tasks").map { decodeTask(it).retireLegacyFollowUp() }.associateByTo(linkedMapOf()) { it.id }
        val receipts = state.objects("receipts").associateTo(linkedMapOf()) { stored ->
            val key = OperationKey(stored.getString("clientId"), stored.getString("operationId"))
            val scope = stored.objects("deletionScope").mapTo(mutableSetOf()) { ref ->
                DeletionObject(ref.getString("type"), ref.getString("id"), ref.optionalLong("version"), ref.optionalString("relatedId"))
            }
            key to StoredReceipt(stored.getString("requestHash"), decodeReceipt(stored.getJSONObject("receipt")), scope)
        }
        val condition = state.optJSONObject("futureCondition")?.let {
            ConditionSetting(it.getString("text"), it.getString("recordId"), it.getLong("revision"))
        }
        for ((_, stored) in receipts) {
            val receipt = stored.receipt
            val id = receipt.recordId ?: continue
            if (receipt.success && receipt.message == "事项信息已更新") {
                records[id]?.let { records[id] = it.copy(goalEnabled = true) }
            }
        }
        return DemoLibrary(state.getLong("revision"), records, sources, tasks, receipts, condition)
    }

    private fun persist(library: DemoLibrary) {
        val state = JSONObject()
            .put("revision", library.revision)
            .put("sources", library.sources.values.jsonArray { source ->
                JSONObject()
                    .put("sourceId", source.ref.sourceId).put("sourceVersion", source.ref.sourceVersion)
                    .put("recordId", source.recordId).put("text", source.text)
                    .put("captureMethod", source.captureMethod).put("capturedAt", source.capturedAt)
            })
            .put("tasks", library.tasks.values.jsonArray(::encodeTask))
            .put("receipts", library.receipts.entries.jsonArray { (key, stored) ->
                JSONObject().put("clientId", key.clientId).put("operationId", key.operationId)
                    .put("requestHash", stored.requestHash).put("receipt", encodeReceipt(stored.receipt))
                    .put("deletionScope", stored.deletionScope.takeIf { it.isNotEmpty() }?.jsonArray { ref ->
                        JSONObject().put("type", ref.type).put("id", ref.id)
                            .put("version", ref.version).put("relatedId", ref.relatedId)
                    })
            })
            .put("futureCondition", library.futureCondition?.let {
                JSONObject().put("text", it.text).put("recordId", it.recordId).put("revision", it.revision)
            })
        val committed = preferences.edit()
            .putString("records", library.records.values.jsonArray(::encodeRecord).toString())
            .putString("core_state", state.toString())
            .commit()
        if (!committed) throw RepositoryWriteException()
    }

    private fun decodeRecord(obj: JSONObject, sourcesByRecord: Map<String, List<CapturedSource>>?): PebbleRecord {
        val id = obj.getString("id")
        val condition = obj.optString("condition")
        val conditionScope = CorrectionScope.entries.firstOrNull { it.name == obj.optString("conditionScope") }
        return PebbleRecord(
            id = id,
            rawText = obj.getString("rawText"),
            capturedAt = obj.optString("capturedAt"),
            captureMethod = obj.optString("captureMethod"),
            revision = obj.optLong("revision", 1),
            tags = obj.objects("tags").map {
                RecordTag(
                    it.getString("id"),
                    it.getString("name"),
                    it.optString("quote"),
                    it.optString("algorithm"),
                    it.optBoolean("excluded"),
                    TagReviewState.entries.firstOrNull { state -> state.name == it.optString("reviewState") }
                        ?: TagReviewState.AUTO,
                    it.optJSONObject("sourceRef")?.sourceRef(),
                    it.optBoolean("userReviewed"),
                    it.optJSONObject("profile")?.let { profile ->
                        ProfileClaim(
                            profile.getString("dimension"), profile.getString("scope"),
                            profile.getString("direction"), profile.getString("basis"),
                            profile.optionalString("mechanism"), profile.optionalString("alternative"),
                            profile.optJSONArray("historyEvidence")?.objects()?.map { evidence ->
                                ClaimEvidence(evidence.getJSONObject("source").sourceRef(), evidence.getString("quote"))
                            },
                        )
                    },
                )
            }.filterNot { tag ->
                tag.id == "$id:rule-0" && tag.algorithmVersion == "local-rules-0.1" && tag.name == "待整理" &&
                    tag.reviewState == TagReviewState.NEEDS_REVIEW && !tag.excluded && !tag.userReviewed
            },
            suggestions = obj.objects("suggestions").map { suggestion ->
                SuggestionItem(
                    suggestion.getString("id"), suggestion.optString("title"), suggestion.optString("reason"),
                    suggestion.objects("evidence").map {
                        val sourceRecordId = it.optString("sourceRecordId", id)
                        val quote = it.optString("quote")
                        // Older snapshots stored a prefix of the original text without its source ID.
                        val sourceRef = it.optJSONObject("sourceRef")?.sourceRef() ?: if (sourcesByRecord == null) {
                            SourceRef("$sourceRecordId:source", 1)
                        } else {
                            sourcesByRecord[sourceRecordId].orEmpty().singleOrNull { source ->
                                quote.isNotEmpty() && source.text.startsWith(quote)
                            }?.ref
                        }
                        EvidenceItem(
                            it.getString("id"), it.optString("title"), quote,
                            it.optString("date"), sourceRecordId, sourceRef ?: SourceRef("", 0),
                            it.optInt("start", 0),
                            it.optInt("end", quote.codePointCount(0, quote.length)),
                            it.optionalString("unavailableReason") ?: if (sourceRef == null) "旧引用需要重新核对来源" else null,
                        )
                    }
                )
            },
            outcomes = obj.objects("outcomes").map {
                OutcomeItem(it.getString("id"), it.optString("choice"), it.optString("experience"), it.optString("createdAt"))
            },
            currentCondition = condition,
            status = obj.optString("status", "已保存"),
            conditionScope = conditionScope,
            title = obj.optString("title"),
            currentGoalCondition = obj.optionalString("currentGoalCondition") ?: condition.takeIf {
                it.isNotBlank() && conditionScope != CorrectionScope.FUTURE
            },
            people = obj.optJSONArray("people")?.let { array ->
                (0 until array.length()).map(array::getString)
            }.orEmpty(),
            itemStatus = ItemStatus.entries.firstOrNull { it.name == obj.optString("itemStatus") }
                ?: ItemStatus.OPEN,
            goalEnabled = if (obj.has("goalEnabled")) obj.getBoolean("goalEnabled") else null,
            bodySource = obj.optJSONObject("bodySource")?.sourceRef(),
        )
    }

    private fun encodeRecord(record: PebbleRecord): JSONObject = JSONObject()
        .put("id", record.id).put("rawText", record.rawText).put("capturedAt", record.capturedAt)
        .put("captureMethod", record.captureMethod).put("revision", record.revision).put("title", record.title)
        .put("condition", record.currentCondition).put("status", record.status)
        .put("conditionScope", record.conditionScope?.name).put("currentGoalCondition", record.currentGoalCondition)
        .put("people", JSONArray(record.people)).put("itemStatus", record.itemStatus.name)
        .put("goalEnabled", record.goalEnabled)
        .put("bodySource", record.bodySource?.let {
            JSONObject().put("sourceId", it.sourceId).put("sourceVersion", it.sourceVersion)
        })
        .put("tags", record.tags.jsonArray {
            JSONObject().put("id", it.id).put("name", it.name).put("quote", it.sourceQuote)
                .put("algorithm", it.algorithmVersion).put("excluded", it.excluded)
                .put("reviewState", it.reviewState.name)
                .put("userReviewed", it.userReviewed)
                .put("profile", it.profile?.let { claim ->
                    JSONObject().put("dimension", claim.dimension).put("scope", claim.scope)
                        .put("direction", claim.direction).put("basis", claim.basis)
                        .put("mechanism", claim.mechanism).put("alternative", claim.alternative)
                        .put("historyEvidence", claim.historyEvidence?.jsonArray { evidence ->
                            JSONObject().put("quote", evidence.quote).put("source", JSONObject()
                                .put("sourceId", evidence.source.sourceId).put("sourceVersion", evidence.source.sourceVersion))
                        })
                })
                .put("sourceRef", it.sourceRef?.let { ref ->
                    JSONObject().put("sourceId", ref.sourceId).put("sourceVersion", ref.sourceVersion)
                })
        })
        .put("outcomes", record.outcomes.jsonArray {
            JSONObject().put("id", it.id).put("choice", it.choice)
                .put("experience", it.experience).put("createdAt", it.createdAt)
        })
        .put("suggestions", record.suggestions.jsonArray { suggestion ->
            JSONObject().put("id", suggestion.id).put("title", suggestion.title).put("reason", suggestion.reason)
                .put("evidence", suggestion.evidence.jsonArray {
                    JSONObject().put("id", it.id).put("title", it.title).put("quote", it.quote)
                        .put("date", it.recordDate).put("sourceRecordId", it.sourceRecordId)
                        .put("sourceRef", JSONObject().put("sourceId", it.sourceRef.sourceId)
                            .put("sourceVersion", it.sourceRef.sourceVersion))
                        .put("start", it.start).put("end", it.end)
                        .put("unavailableReason", it.unavailableReason)
                })
        })

    private fun decodeTask(task: JSONObject): CoreTask = CoreTask(
        task.getString("id"), task.optionalString("recordId"), readEnum<TaskKind>(task, "kind"),
        task.getLong("inputRevision"), task.getLong("revision"), readEnum<TaskState>(task, "state"),
        task.optionalString("waitReason"), task.optionalString("phase")
    )

    private fun encodeTask(task: CoreTask): JSONObject = JSONObject()
        .put("id", task.id).put("recordId", task.recordId).put("kind", task.kind.name)
        .put("inputRevision", task.inputRevision).put("revision", task.revision)
        .put("state", task.state.name).put("waitReason", task.waitReason).put("phase", task.phase)

    private fun decodeReceipt(obj: JSONObject): ApiReceipt = ApiReceipt(
        success = true,
        recordId = obj.optionalString("recordId"),
        revision = obj.optionalLong("recordRevision"),
        message = obj.optString("message"),
        libraryRevision = obj.getLong("libraryRevision"),
        source = if (obj.isNull("sourceId")) null else obj.sourceRef(),
        jobId = obj.optionalString("jobId"),
        outcomeId = obj.optionalString("outcomeId"),
        task = obj.optJSONObject("task")?.let(::decodeTask),
        title = obj.optionalString("title"),
        deletion = obj.optJSONObject("deletion")?.let(::decodeDeletion)
    )

    private fun encodeReceipt(receipt: ApiReceipt): JSONObject = JSONObject()
        .put("recordId", receipt.recordId).put("recordRevision", receipt.revision).put("message", receipt.message)
        .put("title", receipt.title)
        .put("libraryRevision", receipt.libraryRevision).put("jobId", receipt.jobId).put("outcomeId", receipt.outcomeId)
        .put("sourceId", receipt.source?.sourceId).put("sourceVersion", receipt.source?.sourceVersion)
        .put("task", receipt.task?.let(::encodeTask))
        .put("deletion", receipt.deletion?.let(::encodeDeletion))

    private fun encodeDeletion(result: DeletionResult): JSONObject = JSONObject()
        .put("targetType", result.target.type.name).put("targetId", result.target.id)
        .put("cleanupState", result.cleanupState.name)
        .put("remove", JSONObject(result.impact.remove)).put("invalidate", JSONObject(result.impact.invalidate))
        .put("cancel", JSONObject(result.impact.cancel)).put("rebuild", JSONObject(result.impact.rebuild))
        .put("affectedRecordIds", JSONArray(result.impact.affectedRecordIds))

    private fun decodeDeletion(obj: JSONObject): DeletionResult {
        fun counts(key: String): Map<String, Int> {
            val entries = obj.getJSONObject(key)
            return entries.keys().asSequence().associateWith(entries::getInt)
        }
        val records = obj.getJSONArray("affectedRecordIds")
        return DeletionResult(
            DeleteTarget(readEnum<DeleteTargetType>(obj, "targetType"), obj.getString("targetId")),
            DeletionImpact(counts("remove"), counts("invalidate"), counts("cancel"), counts("rebuild"),
                (0 until records.length()).map(records::getString)),
            readEnum<CleanupState>(obj, "cleanupState")
        )
    }

    private fun JSONObject.sourceRef() = SourceRef(getString("sourceId"), getLong("sourceVersion"))

    private fun JSONObject.optionalString(key: String): String? = if (isNull(key)) null else getString(key)
    private fun JSONObject.optionalLong(key: String): Long? = if (isNull(key)) null else getLong(key)

    private fun JSONObject.objects(key: String): List<JSONObject> = optJSONArray(key)?.objects().orEmpty()

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

    private fun <T> Iterable<T>.jsonArray(encode: (T) -> JSONObject): JSONArray =
        JSONArray().also { array -> forEach { array.put(encode(it)) } }

    private inline fun <reified E : Enum<E>> readEnum(obj: JSONObject, key: String): E {
        val value = obj.getString(key)
        return enumValues<E>().firstOrNull { it.name == value } ?: throw JSONException("Invalid value for $key")
    }
}
