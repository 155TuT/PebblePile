package com.pebblepile.android.benchmark

import com.pebblepile.android.NoteHttpClient
import com.pebblepile.android.algorithm.NotebookIntelligence
import com.pebblepile.android.model.NoteReply
import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.model.SourceRef
import com.pebblepile.android.service.organizeNotebookRecord
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

// Fixtures contain only synthetic first-party records. All rounds use independent model calls.
object ProfileFixture {
    private val arms = listOf("raw_general", "raw_profile", "compact_general", "compact_profile", "default_profile")
    private const val origin = "app_home_record"
    private const val general = "请用中文回应当前用户，按需参考提供的历史记录。返回 JSON 对象，reply 是给用户的回应文本。"

    private fun record(person: String, index: Int, text: String): PebbleRecord {
        val id = "$person-" + index.toString().padStart(2, '0')
        val date = LocalDate.of(2026, 9, 1).plusDays(index.toLong())
        return PebbleRecord(id, text, "${date}T10:00:00Z", origin, bodySource = SourceRef(id, 1))
    }

    private fun stored(record: PebbleRecord, raw: String?, model: String, receipts: JSONArray): PebbleRecord {
        val source = requireNotNull(record.bodySource)
        if (raw == null) return organizeNotebookRecord(record, source)
        val envelope = JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", raw))))
        val answer = NoteHttpClient.parse(envelope.toString())
        val tags = NotebookIntelligence.groundedTags(record.id, source, record.rawText, model, answer, origin)
        val reply = NoteReply(answer.text, model, source, NotebookIntelligence.PROMPT_VERSION, tags, null, null)
        val organized = organizeNotebookRecord(record.copy(modelReply = reply), source)
        val saved = JSONArray()
        for (t in tags) saved.put(JSONObject().put("name", t.name).put("quote", t.sourceQuote).put("source", source.sourceId)
            .put("version", source.sourceVersion).put("dimension", t.profile?.dimension ?: JSONObject.NULL)
            .put("scope", t.profile?.scope ?: JSONObject.NULL).put("direction", t.profile?.direction ?: JSONObject.NULL)
            .put("basis", t.profile?.basis ?: JSONObject.NULL).put("stored", organized.tags.any { it.id == t.id }))
        receipts.put(JSONObject().put("record", record.id).put("proposed_count", answer.tags.size).put("validated", saved))
        return organized
    }

    @JvmStatic fun main(args: Array<String>) {
        val subjects = JSONArray(File(args[0]).readText())
        val completed = JSONObject(File(args[1]).readText())
        val round = args[2].toInt()
        require(round in 1..5)
        val budget = args[3].toInt()
        val model = args[4]
        val out = JSONArray()
        for (i in 0 until subjects.length()) {
            val person = subjects.getJSONObject(i)
            val id = person.getString("id")
            val notes = person.getJSONArray("notes")
            val turns = person.getJSONArray("turns")
            for (arm in arms) {
                val usesProfile = arm.endsWith("_profile")
                val compact = arm.startsWith("compact")
                val receipts = JSONArray()
                val prior = mutableListOf<PebbleRecord>()
                for (n in 0 until (notes.length() + round - 1)) {
                    val previousTurn = n - notes.length() + 1
                    val body = if (previousTurn <= 0) notes.getString(n) else turns.getString(previousTurn - 1)
                    val item = record(id, n + 1, body)
                    // Both compact readers see the exact same writer's accumulated validated tags.
                    val writer = if (compact) "compact_profile" else arm
                    val raw = if (previousTurn > 0 && (compact || usesProfile))
                        completed.getString("$id/$writer/$previousTurn") else null
                    prior.add(stored(item, raw, model, receipts))
                }
                val row = JSONObject().put("person", id).put("arm", arm).put("round", round).put("receipts", receipts)
                if (round <= 4) {
                    val query = turns.getString(round - 1)
                    val limit = if (compact) budget else 12000
                    val product = NotebookIntelligence.context(query, null, prior, limit, origin)
                    val ctx = if (compact || arm == "default_profile") product else product.copy(
                        history = product.history.map { it.copy(topics = emptyList()) }, profile = emptyList())
                    val payload = NoteHttpClient.payload(model, ctx)
                    val messages = payload.getJSONArray("messages")
                    if (arm.startsWith("raw")) {
                        val full = JSONObject(messages.getJSONObject(1).getString("content"))
                        val history = full.getJSONArray("history")
                        for (j in 0 until history.length()) {
                            history.getJSONObject(j).remove("topics")
                            history.getJSONObject(j).remove("confirmedTopics")
                            history.getJSONObject(j).remove("confirmed_topics")
                        }
                        full.remove("profile")
                        messages.getJSONObject(1).put("content", full.toString())
                    }
                    if (!usesProfile) messages.getJSONObject(0).put("content", general)
                    row.put("messages", messages).put("version", NotebookIntelligence.PROMPT_VERSION)
                }
                out.put(row)
            }
        }
        File(args[5]).writeText(out.toString())
    }
}
