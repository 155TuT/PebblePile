package com.pebblepile.android

import com.pebblepile.android.algorithm.NoteAnswer
import com.pebblepile.android.algorithm.NoteContext
import com.pebblepile.android.algorithm.NotebookIntelligence
import com.pebblepile.android.algorithm.SuggestedTag
import com.pebblepile.android.service.ModelRequestException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal object NoteHttpClient {
    internal fun payload(model: String, context: NoteContext): JSONObject {
        val material = JSONObject().put("note", context.note).put("confirmed_condition", context.condition ?: JSONObject.NULL)
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", NotebookIntelligence.SYSTEM_PROMPT))
            .put(JSONObject().put("role", "user").put("content", material.toString()))
        return JSONObject().put("model", model).put("messages", messages).put("stream", false)
    }

    fun complete(address: URL, model: String, key: String?, context: NoteContext): NoteAnswer {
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
            val body = payload(model, context).toString().toByteArray(Charsets.UTF_8)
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
            return parse(bodyText)
        } finally {
            request.disconnect()
        }
    }

    internal fun parse(body: String): NoteAnswer {
        try {
            val content = JSONObject(body).getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").opt("content") as? String ?: throw JSONException("content")
            val raw = content.trim()
            val text = raw.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            if (!text.startsWith('{')) return NoteAnswer(text)
            val answer = JSONObject(text)
            val reply = answer.opt("reply") as? String ?: throw JSONException("reply")
            val tags = answer.optJSONArray("tags")
            return NoteAnswer(reply, buildList {
                for (i in 0 until minOf(tags?.length() ?: 0, 12)) {
                    val tag = tags?.optJSONObject(i) ?: continue
                    val name = tag.opt("name") as? String ?: continue
                    val quote = tag.opt("quote") as? String ?: continue
                    add(SuggestedTag(name, quote))
                }
            })
        } catch (_: JSONException) {
            throw ModelRequestException("模型服务返回的格式无法读取，请核对接口")
        }
    }
}
