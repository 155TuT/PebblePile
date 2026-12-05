package com.pebblepile.android

import com.pebblepile.android.algorithm.NoteAnswer
import com.pebblepile.android.algorithm.NoteContext
import com.pebblepile.android.algorithm.NotebookIntelligence
import com.pebblepile.android.algorithm.SuggestedTag
import com.pebblepile.android.algorithm.ProfileSignal
import com.pebblepile.android.model.ProfileClaim
import com.pebblepile.android.model.ClaimEvidence
import com.pebblepile.android.model.SourceRef
import com.pebblepile.android.service.ModelRequestException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal object NoteHttpClient {
    internal fun payload(model: String, context: NoteContext): JSONObject {
        fun ref(source: SourceRef) = JSONObject().put("id", source.sourceId).put("version", source.sourceVersion)
        val history = JSONArray()
        for (e in context.history) history.put(JSONObject().put("record", e.id).put("source", ref(e.source))
            .put("date", e.date).put("origin", e.origin).put("text", e.text).put("topics", JSONArray(e.topics))
            .put("confirmed_topics", JSONArray(e.confirmedTopics)))
        fun cards(signals: List<ProfileSignal>): JSONArray {
            val result = JSONArray()
            for (p in signals) {
                val evidence = JSONArray()
                for (e in p.evidence) evidence.put(JSONObject().put("source", ref(e.source)).put("quote", e.quote))
                result.put(JSONObject().put("name", p.name).put("dimension", p.dimension).put("scope", p.scope)
                    .put("direction", p.direction).put("status", p.status).put("score", p.score).put("evidence", evidence)
                    .put("mechanism", p.mechanism).put("alternative", p.alternative))
            }
            return result
        }
        val material = JSONObject().put("note", context.note).put("origin", context.captureMethod)
            .put("confirmed_condition", context.condition ?: JSONObject.NULL).put("history", history).put("profile", cards(context.profile))
        if (context.tentative.isNotEmpty()) material.put("tentative", cards(context.tentative))
        return messages(model, NotebookIntelligence.SYSTEM_PROMPT, material)
    }

    private fun messages(model: String, instruction: String, data: JSONObject): JSONObject {
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", instruction))
            .put(JSONObject().put("role", "user").put("content", data.toString()))
        return JSONObject().put("model", model).put("messages", messages).put("stream", false)
    }

    fun complete(address: URL, model: String, key: String?, context: NoteContext): NoteAnswer =
        parse(post(address, key, payload(model, context)))

    fun title(address: URL, model: String, key: String?, note: String): String =
        content(post(address, key, messages(model, NotebookIntelligence.TITLE_PROMPT, JSONObject().put("note", note))))

    private fun post(address: URL, key: String?, payload: JSONObject): String {
        val request = address.openConnection() as HttpsURLConnection
        try {
            request.requestMethod = "POST"
            request.connectTimeout = 10_000
            request.readTimeout = 45_000
            request.instanceFollowRedirects = false
            request.useCaches = false
            request.doOutput = true
            request.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            request.setRequestProperty("Accept", "application/json")
            if (key != null) request.setRequestProperty("Authorization", "Bearer $key")
            val body = payload.toString().toByteArray(Charsets.UTF_8)
            request.setFixedLengthStreamingMode(body.size)
            request.outputStream.use { it.write(body) }
            val code = request.responseCode
            if (code !in 200..299) throw ModelRequestException(when (code) {
                401, 403 -> "服务拒绝了接入，请核对 API 密钥和模型权限"
                404 -> "服务未找到接口或模型，请核对接入设置"
                429 -> "模型服务正忙，请稍后重试"
                else -> "模型服务返回 HTTP $code，请核对接入设置或稍后重试"
            })
            val bodyText = request.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val chars = CharArray(2048)
                buildString {
                    while (true) {
                        val count = reader.read(chars)
                        if (count < 0) break
                        if (length + count > 65_536) throw ModelRequestException("模型回应过长，请重试")
                        append(chars, 0, count)
                    }
                }
            }
            return bodyText
        } finally {
            request.disconnect()
        }
    }

    private fun content(body: String): String = try {
        val value = JSONObject(body).getJSONArray("choices").getJSONObject(0).getJSONObject("message").opt("content")
        (value as? String ?: throw JSONException("content")).trim()
    } catch (_: JSONException) { throw ModelRequestException("模型服务返回的格式无法读取，请核对接口") }

    internal fun parse(body: String): NoteAnswer {
        try {
            val raw = content(body)
            val text = if (raw.startsWith("```json") && raw.endsWith("```")) raw.removePrefix("```json").removeSuffix("```").trim() else raw
            if (!text.startsWith('{')) return NoteAnswer(raw)
            val answer = JSONObject(text)
            val reply = answer.opt("reply") as? String ?: throw JSONException("reply")
            val tags = answer.optJSONArray("tags")
            return NoteAnswer(reply, buildList {
                for (i in 0 until minOf(tags?.length() ?: 0, 12)) {
                    val tag = tags?.optJSONObject(i) ?: continue
                    val name = tag.opt("name") as? String ?: continue
                    val quote = tag.opt("quote") as? String ?: continue
                    if (tag.has("history_evidence") && !tag.has("profile")) continue
                    val profile = if (tag.has("profile")) {
                        val p = tag.optJSONObject("profile") ?: continue
                        parseProfile(p, tag) ?: continue
                    } else null
                    add(SuggestedTag(name, quote, profile))
                }
            })
        } catch (_: JSONException) {
            throw ModelRequestException("模型服务返回的格式无法读取，请核对接口")
        }
    }

    private fun parseProfile(p: JSONObject, tag: JSONObject): ProfileClaim? {
        val mechanism = if (p.isNull("mechanism")) null else p.opt("mechanism") as? String ?: return null
        val alternative = if (p.isNull("alternative")) null else p.opt("alternative") as? String ?: return null
        if (tag.has("history_evidence") && (p.has("history_evidence") || mechanism.isNullOrBlank())) return null
        val container = if (tag.has("history_evidence")) tag else p
        val refs = if (container.isNull("history_evidence")) null else {
            val arr = container.optJSONArray("history_evidence") ?: return null
            if (arr.length() !in 1..3) return null
            (0 until arr.length()).mapNotNull { i -> parseEvidence(arr.optJSONObject(i)) }.ifEmpty { return null }
        }
        return ProfileClaim(p.opt("dimension") as? String ?: return null, p.opt("scope") as? String ?: return null,
            p.opt("direction") as? String ?: return null, p.opt("basis") as? String ?: return null,
            mechanism, alternative, refs)
    }

    private fun parseEvidence(item: JSONObject?): ClaimEvidence? {
        val source = item?.optJSONObject("source") ?: return null
        val id = source.opt("id") as? String ?: return null
        val version = when (val number = source.opt("version")) {
            is Int -> number.toLong()
            is Long -> number
            else -> return null
        }
        if (id.isBlank() || version < 1) return null
        val quote = item.opt("quote") as? String ?: return null
        return ClaimEvidence(SourceRef(id, version), quote)
    }
}
