package com.pebblepile.android.benchmark

import com.pebblepile.android.NoteHttpClient
import com.pebblepile.android.algorithm.NotebookIntelligence
import com.pebblepile.android.model.*
import com.pebblepile.android.service.organizeNotebookRecord
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

object CrossDomain {
    private fun note(id: String, index: Int, text: String): PebbleRecord {
        val label = "$id-$index"
        return PebbleRecord(label, text, "${LocalDate.of(2026, 10, 3).plusDays(index.toLong())}T12:00:00Z",
            "app_home_record", bodySource = SourceRef(label, 1), processing = TurnProcessing("conversation-$id"))
    }

    private fun source(ref: SourceRef) = JSONObject().put("id", ref.sourceId).put("version", ref.sourceVersion)

    @JvmStatic fun main(args: Array<String>) {
        val people = JSONArray(File(args[0]).readText())
        val earlier = JSONObject(File(args[1]).readText())
        val stage = args[2].toInt()
        val version = args[3]
        val model = args[4]
        val output = JSONArray()
        for (i in 0 until people.length()) {
            val person = people.getJSONObject(i)
            val id = person.getString("id")
            val notes = person.getJSONArray("notes")
            val turns = person.getJSONArray("turns")
            val arms = if (version != "v2" && stage > 1) listOf(version, "${version}_masked") else listOf(version)
            for (arm in arms) {
                val prior = (0 until notes.length()).map { j ->
                    val n = note(id, j + 1, notes.getString(j))
                    organizeNotebookRecord(n, requireNotNull(n.bodySource))
                }.toMutableList()
                val receipts = JSONArray()
                val row = JSONObject().put("person", id).put("arm", arm).put("round", stage)
                    .put("version", NotebookIntelligence.PROMPT_VERSION).put("receipts", receipts)
                for (round in 1..minOf(stage, 2)) {
                    val n = note(id, notes.length() + round, turns.getString(round - 1))
                    val ref = requireNotNull(n.bodySource)
                    val full = makeContext(n, prior)
                    val ctx = if (round == 2 && arm.endsWith("_masked")) maskFirstNewCard(full, requireNotNull(prior.last().bodySource)) else full
                    if (round == stage) {
                        row.put("messages", NoteHttpClient.payload(model, ctx).getJSONArray("messages"))
                        break
                    }
                    val writer = if (round == 1) version else arm
                    val raw = earlier.getString("$id/$writer/$round")
                    val envelope = JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", raw))))
                    val answer = NoteHttpClient.parse(envelope.toString())
                    val accepted = grounded(n, ref, model, answer, ctx, prior)
                    val reply = NoteReply(answer.text, model, ref, NotebookIntelligence.PROMPT_VERSION, accepted, null, null)
                    val stored = organizeNotebookRecord(n.copy(modelReply = reply), ref)
                    val tags = JSONArray()
                    for (tag in accepted) tags.put(JSONObject().put("name", tag.name).put("quote", tag.sourceQuote)
                        .put("source", source(requireNotNull(tag.sourceRef))).put("profile", profileFields(tag) ?: JSONObject.NULL)
                        .put("stored", stored.tags.any { it.id == tag.id }))
                    receipts.put(JSONObject().put("record", n.id).put("source", source(ref))
                        .put("proposed", answer.tags.size).put("accepted", tags))
                    prior.add(stored)
                }
                output.put(row)
            }
        }
        File(args[5]).writeText(output.toString())
    }
}
