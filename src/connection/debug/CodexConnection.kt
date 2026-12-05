package com.pebblepile.android

import com.pebblepile.android.algorithm.NotebookIntelligence
import com.pebblepile.android.service.ModelRequestException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

internal const val debugConnectionAvailable = true
private const val CODEX_MODEL = "gpt-6.2-sol"
private const val BRIDGE_URL = "http://127.0.0.1:8765/v1/chat/completions"

internal fun debugModelCalls(readPair: () -> String): ModelCalls {
    val pair = readPair()
    return ModelCalls(CODEX_MODEL, includeHistory = true, includeTentative = true,
        complete = { NoteHttpClient.parse(postToCodex(NoteHttpClient.payload(CODEX_MODEL, it), pair)) },
        title = { note ->
            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", NotebookIntelligence.TITLE_PROMPT))
                .put(JSONObject().put("role", "user").put("content", JSONObject().put("note", note).toString()))
            val answer = postToCodex(JSONObject().put("model", CODEX_MODEL).put("messages", messages).put("stream", false), pair)
            try { JSONObject(answer).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content") }
            catch (_: JSONException) { throw ModelRequestException("调试桥返回的标题格式无法读取") }
        })
}

private fun postToCodex(payload: JSONObject, pair: String): String {
    val connection = URL(BRIDGE_URL).openConnection(Proxy.NO_PROXY) as HttpURLConnection
    try {
        connection.requestMethod = "POST"
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.doOutput = true
        connection.connectTimeout = 10_000
        connection.readTimeout = 130_000
        connection.setRequestProperty("Authorization", "Bearer $pair")
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        connection.setRequestProperty("Accept", "application/json")
        val bytes = payload.toString().toByteArray(Charsets.UTF_8)
        connection.setFixedLengthStreamingMode(bytes.size)
        connection.outputStream.use { it.write(bytes) }
        val code = connection.responseCode
        if (code !in 200..299) throw ModelRequestException(when (code) {
            401, 403 -> "配对口令已失效，请重新配对"
            429 -> "本机 Codex 正忙，请稍后重试"
            else -> "调试桥返回 HTTP $code，请查看电脑上的桥接状态"
        })
        return connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
            val buffer = CharArray(2048)
            buildString {
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    if (length + count > 65_536) throw ModelRequestException("模型回应过长，请重试")
                    append(buffer, 0, count)
                }
            }
        }
    } catch (_: IOException) {
        throw ModelRequestException("无法连接本机 Codex，请检查调试桥与 adb reverse")
    } finally {
        connection.disconnect()
    }
}
