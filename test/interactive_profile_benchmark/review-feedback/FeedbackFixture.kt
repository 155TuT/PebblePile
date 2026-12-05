package com.pebblepile.android.benchmark

import com.pebblepile.android.NoteHttpClient
import com.pebblepile.android.algorithm.NoteAnswer
import com.pebblepile.android.algorithm.NoteContext
import com.pebblepile.android.algorithm.NotebookIntelligence
import com.pebblepile.android.algorithm.ProfileMemory
import com.pebblepile.android.db.SnapshotCoreRepository
import com.pebblepile.android.model.TagAction
import com.pebblepile.android.service.LocalCoreApi
import com.pebblepile.android.service.ModelRequestException
import com.pebblepile.android.service.NoteResponder
import com.pebblepile.android.service.NotebookModel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant

/** Replay a measured writer reply; stop at the next request boundary for the real reader. */
object FeedbackFixture {
    @JvmStatic fun main(args: Array<String>) = runBlocking {
        val subjects = JSONArray(File(args[0]).readText())
        val prepared = JSONArray()
        for (i in 0 until subjects.length()) {
            val case = subjects.getJSONObject(i)
            for (action in listOf(TagAction.CONFIRM, TagAction.EXCLUDE)) {
                val repository = SnapshotCoreRepository()
                var seq = 0
                var timestamp = Instant.parse("2026-09-01T10:00:00Z")
                val api = LocalCoreApi(repository, clock = { timestamp.toString() }, newId = { "s" + (++seq) })
                var sourceStage = true
                var request: JSONObject? = null
                val client = object : NotebookModel {
                    override val model = case.getString("model")
                    override val includeHistory = true
                    override fun complete(context: NoteContext): NoteAnswer {
                        if (sourceStage) {
                            val msg = JSONObject().put("content", case.getString("writer_raw"))
                            val response = JSONObject().put("choices", JSONArray().put(JSONObject().put("message", msg)))
                            return NoteHttpClient.parse(response.toString())
                        }
                        request = NoteHttpClient.payload(model, context)
                        throw ModelRequestException("Captured next request")
                    }
                    override fun ifCurrent(block: () -> Unit): Boolean { block(); return true }
                }
                val offline = NoteResponder(repository, { null })
                val responder = NoteResponder(repository, { client })
                val notes = case.getJSONArray("notes")
                var conversationId: String? = null
                fun turn(text: String, op: String): String {
                    timestamp = timestamp.plusSeconds(86400)
                    val receipt = api.recordTurn(text, "app_home_record", op, conversationId)
                    check(receipt.success) { receipt.message }
                    conversationId = receipt.conversationId
                    return requireNotNull(receipt.recordId)
                }
                for (n in 0 until notes.length()) {
                    check(offline.respond(turn(notes.getString(n), "note$n")) == null)
                }
                val target = turn(case.getString("writer_note"), "writer")
                check(responder.respond(target) == null)
                val item = requireNotNull(api.getRecordDetail(target)).record
                val dimension = case.getString("dimension")
                val candidate = item.tags.single { it.profile?.dimension == dimension }
                val claim = requireNotNull(candidate.profile)
                check(claim.basis == "hypothesis" && candidate.sourceRef == item.bodySource &&
                    candidate.sourceQuote in item.rawText && !candidate.userReviewed && candidate in item.modelReply!!.tags)
                check(ProfileMemory.signals(api.queryRecords().records).none { it.dimension == dimension })
                val receipt = api.reviseTag(target, item.revision, candidate.id, action, null, "feedback")
                check(receipt.success) { receipt.message }
                val stored = api.getRecordDetail(target)!!.record.tags.single { it.id == candidate.id }
                sourceStage = false
                responder.respond(turn(case.getString("next"), "transfer"))
                val payload = requireNotNull(request)
                val content = JSONObject(payload.getJSONArray("messages").getJSONObject(1).getString("content"))
                val signals = content.getJSONArray("profile")
                val matched = (0 until signals.length()).map(signals::getJSONObject).filter { it.getString("dimension") == dimension }
                check(if (action == TagAction.CONFIRM) matched.single().getString("status") == "已确认" else matched.isEmpty())
                val audit = JSONObject().put("id", candidate.id).put("name", candidate.name)
                    .put("quote", candidate.sourceQuote).put("basis", claim.basis).put("scope", claim.scope)
                    .put("direction", claim.direction).put("dimension", dimension)
                    .put("source_id", candidate.sourceRef!!.sourceId).put("source_version", candidate.sourceRef!!.sourceVersion)
                    .put("before_review", candidate.reviewState.name).put("revision_before", item.revision)
                    .put("operation", action.name).put("receipt", receipt.message).put("revision_after", receipt.revision)
                    .put("after_review", stored.reviewState.name).put("excluded", stored.excluded)
                prepared.put(JSONObject().put("person", case.getString("person")).put("arm", action.name)
                    .put("round", 2).put("version", NotebookIntelligence.PROMPT_VERSION)
                    .put("audit", audit).put("messages", payload.getJSONArray("messages")))
            }
        }
        File(args[1]).writeText(prepared.toString(2))
    }
}
