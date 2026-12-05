package com.pebblepile.android.benchmark

import com.pebblepile.android.algorithm.*
import com.pebblepile.android.model.*
import org.json.JSONArray
import org.json.JSONObject

internal fun makeContext(n: PebbleRecord, prior: List<PebbleRecord>) =
    NotebookIntelligence.context(n.rawText, null, prior, 12000, n.captureMethod,
        asOf = n.capturedAt, currentConversationId = n.conversationId)
internal fun grounded(n: PebbleRecord, ref: SourceRef, model: String, answer: NoteAnswer, ctx: NoteContext, prior: List<PebbleRecord>) =
    NotebookIntelligence.groundedTags(n.id, ref, n.rawText, model, answer, n.captureMethod, context = ctx, prior = prior)

internal fun maskFirstNewCard(ctx: NoteContext, ref: SourceRef): NoteContext {
    val tentative = ctx.tentative.indexOfFirst { card -> card.evidence.any { it.source == ref } }
    if (tentative >= 0) return ctx.copy(tentative = ctx.tentative.filterIndexed { i, _ -> i != tentative })
    val regular = ctx.profile.indexOfFirst { card -> card.evidence.any { it.source == ref } }
    return if (regular >= 0) ctx.copy(profile = ctx.profile.filterIndexed { i, _ -> i != regular }) else ctx
}

internal fun profileFields(t: RecordTag) = t.profile?.let {
    val history = JSONArray()
    for (e in it.historyEvidence.orEmpty()) history.put(JSONObject().put("source", JSONObject()
        .put("id", e.source.sourceId).put("version", e.source.sourceVersion)).put("quote", e.quote))
    JSONObject().put("dimension", it.dimension).put("scope", it.scope).put("direction", it.direction).put("basis", it.basis)
        .put("mechanism", it.mechanism ?: JSONObject.NULL).put("alternative", it.alternative ?: JSONObject.NULL)
        .put("history_evidence", history)
}
