package com.pebblepile.android.algorithm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pebblepile.android.ModelConnectionStore
import com.pebblepile.android.NoteHttpClient
import com.pebblepile.android.model.ConditionSetting
import com.pebblepile.android.service.ModelRequestException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URL
import java.net.URLStreamHandler
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotebookContextTest {
    private fun response(content: String): String = JSONObject().put("choices",
        JSONArray().put(JSONObject().put("message", JSONObject().put("content", content)))).toString()

    @Test fun materialHasABudgetAndCannotCreateNewMessageRoles() {
        val note = "第一段\n".plus("📖".repeat(4700)).plus("结尾")
        val input = NotebookIntelligence.context(note, ConditionSetting("条件".repeat(300), "owner", 2))
        assertTrue(input.note.startsWith("第一段"))
        assertTrue(input.note.endsWith("结尾"))
        assertTrue(input.note.contains("中段略"))
        assertFalse(input.note.contains('\uFFFD'))
        assertTrue(input.note.codePointCount(0, input.note.length) <= 4096)
        assertEquals(512, input.condition!!.length)
        val messages = NoteHttpClient.payload("chosen-model", input).getJSONArray("messages")
        assertEquals(2, messages.length())
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertEquals("user", messages.getJSONObject(1).getString("role"))
        assertEquals(input.note, JSONObject(messages.getJSONObject(1).getString("content")).getString("note"))
        assertEquals("第一段", NotebookIntelligence.summary(note))
    }

    @Test fun completionAcceptsStructuredRepliesAndPlainTextServices() {
        val result = NoteHttpClient.parse(response("""{"reply":"回顾本次练习","tags":[{"name":"练习","quote":"本次练习"}]}"""))
        assertEquals(NoteAnswer("回顾本次练习", listOf(SuggestedTag("练习", "本次练习"))), result)
        assertEquals("纯文字回应", NoteHttpClient.parse(response("纯文字回应")).text)
        assertThrows(ModelRequestException::class.java) { NoteHttpClient.parse("""{"error":"private server detail"}""") }
        assertThrows(ModelRequestException::class.java) { NoteHttpClient.parse("""{"choices":[{"message":{"content":null}}]}""") }
    }

    @Test fun httpsAdapterWritesTheSelectedModelAndNeverFollowsRedirectsWithTheKey() {
        val sent = ByteArrayOutputStream()
        var status = 200
        lateinit var request: HttpsURLConnection
        val target = URL(null, "https://example.invalid/v1/chat/completions", object : URLStreamHandler() {
            override fun openConnection(url: URL): HttpsURLConnection = object : HttpsURLConnection(url) {
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
                override fun getCipherSuite() = "test"
                override fun getLocalCertificates(): Array<Certificate>? = null
                override fun getServerCertificates(): Array<Certificate> = emptyArray()
                override fun getResponseCode() = status
                override fun getOutputStream() = sent
                override fun getInputStream() = ByteArrayInputStream(response("已经整理。").toByteArray())
            }.also { request = it }
        })
        val input = NotebookIntelligence.context("去图书馆还书", null)
        assertEquals("已经整理。", NoteHttpClient.complete(target, "chosen", "invented-token", input).text)
        assertEquals("POST", request.requestMethod)
        assertEquals("Bearer invented-token", request.getRequestProperty("Authorization"))
        assertFalse(request.instanceFollowRedirects)
        assertEquals("chosen", JSONObject(sent.toString("UTF-8")).getString("model"))
        sent.reset()
        val store = ModelConnectionStore(ApplicationProvider.getApplicationContext())
        store.save("https://example.invalid/v1", "feedback", "", true, titleModel = "titles")
        val session = requireNotNull(store.session { target })
        session.complete(input)
        val feedback = JSONObject(sent.toString("UTF-8"))
        assertEquals("feedback", feedback.getString("model"))
        assertEquals(NotebookIntelligence.SYSTEM_PROMPT, feedback.getJSONArray("messages").getJSONObject(0).getString("content"))
        sent.reset()
        session.title(input.note)
        val title = JSONObject(sent.toString("UTF-8"))
        val messages = title.getJSONArray("messages")
        assertEquals("titles", title.getString("model"))
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertEquals(NotebookIntelligence.TITLE_PROMPT, messages.getJSONObject(0).getString("content"))
        assertEquals(setOf("note"), JSONObject(messages.getJSONObject(1).getString("content")).keys().asSequence().toSet())
        sent.reset()
        status = 302
        assertThrows(ModelRequestException::class.java) { NoteHttpClient.complete(target, "chosen", null, input) }
        assertFalse(request.instanceFollowRedirects)
    }

    @Test fun configValidatesDestinationsAndRevokesAnExistingSession() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("pebblepile_model", Context.MODE_PRIVATE).edit().clear().commit()
        val store = ModelConnectionStore(context)
        assertNull(store.session())
        assertThrows(IllegalArgumentException::class.java) { store.save("http://example.invalid", "note", null, true) }
        assertThrows(IllegalArgumentException::class.java) { store.save("https://example.invalid?key=test", "note", null, true) }
        assertEquals("/v1/chat/completions", ModelConnectionStore.endpointUri("https://example.invalid/v1/").path)
        store.save("https://example.invalid/v1", "note", null, true)
        val session = requireNotNull(store.session())
        assertTrue(session.ifCurrent { })
        store.save("https://example.invalid/v1", "note", null, false)
        assertNull(store.session())
        assertFalse(session.ifCurrent { fail("revoked connection allowed publication") })
        assertFalse(store.read().hasKey)
    }
}
