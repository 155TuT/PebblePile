package com.pebblepile.android

import com.pebblepile.android.algorithm.NoteAnswer
import com.pebblepile.android.algorithm.NoteContext
import com.pebblepile.android.algorithm.NotebookIntelligence
import com.pebblepile.android.service.ModelRequestException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

enum class ModelProtocol(val label: String) { OPENAI("OpenAI"), CLAUDE("Claude") }

/** Maps the notebook's evaluated message format onto Anthropic Messages. */
internal class ClaudeMessagesClient(private val endpoint: URL, private val key: String?, private val useBearer: Boolean) {
    fun complete(model: String, context: NoteContext): NoteAnswer {
        val messages = NoteHttpClient.payload(model, context).getJSONArray("messages")
        val result = send(model, messages.getJSONObject(0).getString("content"), messages.getJSONObject(1).getString("content"))
        val message = JSONObject().put("content", result)
        val choices = JSONArray().put(JSONObject().put("message", message))
        return NoteHttpClient.parse(JSONObject().put("choices", choices).toString())
    }

    fun title(model: String, note: String): String =
        send(model, NotebookIntelligence.TITLE_PROMPT, JSONObject().put("note", note).toString())

    private fun send(model: String, instruction: String, material: String): String {
        val user = JSONObject().put("role", "user").put("content", material)
        val body = JSONObject().put("model", model).put("system", instruction)
            .put("messages", JSONArray().put(user)).put("max_tokens", 4096).put("stream", false)
            .toString().toByteArray(Charsets.UTF_8)
        val connection = endpoint.openConnection() as HttpsURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 10_000
            connection.readTimeout = 45_000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.doOutput = true
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("anthropic-version", "2023-06-01")
            if (key != null) {
                if (useBearer) connection.setRequestProperty("Authorization", "Bearer $key")
                else connection.setRequestProperty("x-api-key", key)
            }
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            val code = connection.responseCode
            if (code !in 200..299) throw ModelRequestException(when (code) {
                401, 403 -> "服务拒绝了接入，请核对 API 密钥和模型权限"
                404 -> "服务未找到接口或模型，请核对接入设置"
                429 -> "模型服务正忙，请稍后重试"
                else -> "模型服务返回 HTTP $code，请核对接入设置或稍后重试"
            })
            val response = connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val buffer = CharArray(2048)
                buildString {
                    while (true) {
                        val size = reader.read(buffer)
                        if (size < 0) break
                        if (length + size > 65_536) throw ModelRequestException("模型回应过长，请重试")
                        append(buffer, 0, size)
                    }
                }
            }
            return claudeMessageText(response)
        } catch (_: JSONException) {
            throw ModelRequestException("模型服务返回的格式无法读取，请核对接口")
        } finally {
            connection.disconnect()
        }
    }
}

internal fun claudeMessageText(response: String): String {
    val blocks = JSONObject(response).getJSONArray("content")
    return buildString {
        for (index in 0 until blocks.length()) {
            val block = blocks.getJSONObject(index)
            if (block.optString("type") == "text") append(block.getString("text"))
        }
    }.trim().takeIf(String::isNotEmpty) ?: throw JSONException("content")
}
