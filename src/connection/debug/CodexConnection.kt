package com.pebblepile.android

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.pebblepile.android.algorithm.NotebookIntelligence
import com.pebblepile.android.service.ModelRequestException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

@Composable
internal fun CodexConnectionSettings(store: ModelConnectionStore): Boolean {
    var paired by remember(store) { mutableStateOf(store.debugPaired()) }
    var expanded by rememberSaveable { mutableStateOf(paired) }
    if (!expanded) {
        PebbleLink("本机 Codex 调试", { expanded = true })
        return false
    }
    var pair by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun update(value: String?) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { store.setDebugPair(value) }
                paired = value != null
                expanded = paired
                pair = ""
                error = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "配对设置保存失败"
            } finally {
                saving = false
            }
        }
    }
    PebbleText(if (paired) "已启用本机 Codex 调试" else "本机 Codex 调试")
    PebbleText("笔记将通过 adb reverse 交给电脑上已登录的 Codex。回应可读取本条笔记、较早本人笔记、可复用画像、最近待核实的跨笔记线索与长期条件，标题只读取首条笔记。", color = PebbleVisuals.Muted)
    PebbleInput(pair, { pair = it; error = null }, "配对口令", kind = PebbleFieldKind.SingleLine,
        enabled = !saving, placeholder = if (paired) "更换调试桥时重新填写" else "电脑上的调试桥口令",
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = PasswordVisualTransformation())
    PebbleButton(if (paired) "更新配对口令" else "启用 Codex 调试", { update(pair) },
        enabled = pair.isNotBlank(), busy = saving, busyLabel = "正在保存")
    if (paired) {
        PebbleText(if (store.read().enabled) "停用后恢复已保存的 API 接入。" else "停用后恢复本地记录。", color = PebbleVisuals.Muted)
        PebbleLink("停用 Codex 调试", { update(null) }, enabled = !saving)
    } else {
        PebbleLink("返回 API 接入设置", { expanded = false }, enabled = !saving)
    }
    error?.let { PebbleText(it, color = PebbleVisuals.Danger) }
    return true
}
