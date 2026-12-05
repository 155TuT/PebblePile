package com.pebblepile.android.benchmark

import com.pebblepile.android.algorithm.*
import com.pebblepile.android.model.*
import org.json.JSONObject

internal fun makeContext(n: PebbleRecord, prior: List<PebbleRecord>) =
    NotebookIntelligence.context(n.rawText, null, prior, 12000, n.captureMethod)
internal fun grounded(n: PebbleRecord, ref: SourceRef, model: String, answer: NoteAnswer, ctx: NoteContext, prior: List<PebbleRecord>) =
    NotebookIntelligence.groundedTags(n.id, ref, n.rawText, model, answer, n.captureMethod)
internal fun maskFirstNewCard(ctx: NoteContext, ref: SourceRef): NoteContext = error("No v2 ablation")
internal fun profileFields(t: RecordTag) = t.profile?.let { JSONObject().put("dimension", it.dimension)
    .put("scope", it.scope).put("direction", it.direction).put("basis", it.basis) }
