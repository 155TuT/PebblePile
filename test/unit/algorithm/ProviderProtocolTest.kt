package com.pebblepile.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pebblepile.android.algorithm.HistoryEntry
import com.pebblepile.android.algorithm.NotebookIntelligence
import com.pebblepile.android.algorithm.ProfileQuote
import com.pebblepile.android.algorithm.ProfileSignal
import com.pebblepile.android.model.SourceRef
import com.pebblepile.android.service.ModelRequestException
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
class ProviderProtocolTest {
    @Test fun presetsResolveBothWireFormatsAndKeepLegacyDestinations() {
        for (provider in ModelProvider.entries.filter { it != ModelProvider.CUSTOM }) {
            for (format in ModelProtocol.entries) {
                val base = provider.base(format)
                val suffix = if (format == ModelProtocol.OPENAI) "/chat/completions" else "/v1/messages"
                val endpoint = ModelConnectionStore.endpointUri(base, format)
                assertEquals(base + suffix, endpoint.toString())
                assertEquals(endpoint, ModelConnectionStore.endpointUri(endpoint.toString(), format))
            }
        }
        val custom = "https://example.invalid/tenant-a"
        assertEquals(custom, ModelConnectionStore.endpointUri(custom, legacy = true).toString())
        assertEquals("$custom/chat/completions", ModelConnectionStore.endpointUri(custom).toString())
        val connection = ModelConnection(custom, "model", true, true)
        assertTrue(connection.sameDestination(ModelProvider.CUSTOM, ModelProtocol.OPENAI, "$custom/chat/completions"))
        assertFalse(connection.sameDestination(ModelProvider.CUSTOM, ModelProtocol.OPENAI, "https://example.invalid/tenant-b"))
        assertFalse(connection.sameDestination(ModelProvider.CUSTOM, ModelProtocol.CLAUDE, custom))
        assertFalse(connection.sameDestination(ModelProvider.QWEN, ModelProtocol.OPENAI, custom))
    }

    @Test fun claudeUsesItsOwnEnvelopeAndPublishesOnlyTheVerifiedText() {
        val output = ByteArrayOutputStream()
        lateinit var wire: HttpsURLConnection
        var reply = """{"content":[{"type":"thinking","thinking":"internal"},{"type":"text","text":"反馈"}]}"""
        var status = 200
        val target = URL(null, "https://example.invalid/v1/messages", object : URLStreamHandler() {
            override fun openConnection(url: URL): HttpsURLConnection = object : HttpsURLConnection(url) {
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
                override fun getCipherSuite() = "test"
                override fun getLocalCertificates(): Array<Certificate>? = null
                override fun getServerCertificates(): Array<Certificate> = emptyArray()
                override fun getResponseCode() = status
                override fun getOutputStream() = output
                override fun getInputStream() = ByteArrayInputStream(reply.toByteArray())
            }.also { wire = it }
        })
        val source = SourceRef("fixture-history", 3)
        val history = HistoryEntry("earlier", source, "2026-04-02", "练习前我先看例题。", emptyList(), "app_home_record")
        val quote = ProfileQuote(source, "先看例题")
        val signal = ProfileSignal("学习", "练习前", "prefer", "先看例题", "confirmed", 100, listOf(quote), listOf(source))
        val clue = signal.copy(name = "用例题核对思路", status = "tentative", score = 20)
        val input = NotebookIntelligence.context("完成练习", null).copy(history = listOf(history),
            profile = listOf(signal), tentative = listOf(clue))
        val client = ClaudeMessagesClient(target, "test-key", useBearer = false)
        assertEquals("反馈", client.complete("m", input).text)
        assertEquals("2023-06-01", wire.getRequestProperty("anthropic-version"))
        assertEquals("test-key", wire.getRequestProperty("x-api-key"))
        assertNull(wire.getRequestProperty("Authorization"))
        assertFalse(wire.instanceFollowRedirects)
        val payload = JSONObject(output.toString("UTF-8"))
        assertEquals(NotebookIntelligence.SYSTEM_PROMPT, payload.getString("system"))
        assertTrue(payload.getInt("max_tokens") > 0)
        assertEquals(1, payload.getJSONArray("messages").length())
        val user = payload.getJSONArray("messages").getJSONObject(0)
        assertEquals("user", user.getString("role"))
        val material = JSONObject(user.getString("content"))
        assertEquals(input.note, material.getString("note"))
        assertEquals(history.text, material.getJSONArray("history").getJSONObject(0).getString("text"))
        assertEquals(signal.name, material.getJSONArray("profile").getJSONObject(0).getString("name"))
        assertEquals(clue.name, material.getJSONArray("tentative").getJSONObject(0).getString("name"))

        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("pebblepile_model", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("enabled", true).putBoolean("profile_context_v1", false)
            .putString("endpoint", "https://example.invalid").putString("model", "old-openai").commit()
        val store = ModelConnectionStore(context)
        val legacy = requireNotNull(store.session { target })
        assertTrue(legacy.includeHistory && legacy.includeTentative)
        reply = """{"choices":[{"message":{"content":"反馈"}}]}"""
        output.reset()
        assertEquals("反馈", legacy.complete(input).text)
        val openAiMessages = JSONObject(output.toString("UTF-8")).getJSONArray("messages")
        assertEquals(NotebookIntelligence.SYSTEM_PROMPT, openAiMessages.getJSONObject(0).getString("content"))
        assertEquals(material.toString(), openAiMessages.getJSONObject(1).getString("content"))
        output.reset()
        legacy.title(input.note)
        val openAiTitle = JSONObject(output.toString("UTF-8")).getJSONArray("messages")
        assertEquals(NotebookIntelligence.TITLE_PROMPT, openAiTitle.getJSONObject(0).getString("content"))
        assertEquals(setOf("note"), JSONObject(openAiTitle.getJSONObject(1).getString("content")).keys().asSequence().toSet())
        reply = """{"content":[{"type":"text","text":"反馈"}]}"""
        val provider = ModelProvider.MINIMAX
        assertThrows(IllegalArgumentException::class.java) {
            store.connect(provider.base(ModelProtocol.CLAUDE), "feedback", null, "names", provider, ModelProtocol.CLAUDE)
        }
        store.connect(provider.base(ModelProtocol.CLAUDE), "feedback", null, "names", ModelProvider.CUSTOM, ModelProtocol.CLAUDE)
        val session = requireNotNull(store.session { uri ->
            assertEquals("/anthropic/v1/messages", uri.path)
            target
        })
        assertTrue(session.includeHistory && session.includeTentative)
        output.reset()
        assertEquals("反馈", session.complete(input).text)
        val claudeUser = JSONObject(output.toString("UTF-8")).getJSONArray("messages").getJSONObject(0)
        assertEquals(material.toString(), claudeUser.getString("content"))
        output.reset()
        session.title(input.note)
        val title = JSONObject(output.toString("UTF-8"))
        assertEquals("names", title.getString("model"))
        assertEquals(NotebookIntelligence.TITLE_PROMPT, title.getString("system"))
        assertEquals(setOf("note"), JSONObject(title.getJSONArray("messages").getJSONObject(0)
            .getString("content")).keys().asSequence().toSet())
        reply = """{"content":[{"type":"thinking","thinking":"internal"}]}"""
        assertThrows(ModelRequestException::class.java) { client.complete("m", input) }
        status = 302
        assertThrows(ModelRequestException::class.java) { client.title("m", input.note) }
    }
}
