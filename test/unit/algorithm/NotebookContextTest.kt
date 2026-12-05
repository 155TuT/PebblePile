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
        val withinLimit = "📖".repeat(4999) + "中间依据" + "书".repeat(4997)
        assertEquals(withinLimit, NotebookIntelligence.context(withinLimit, null).note)
        val note = "第一段\n".plus("📖".repeat(12_000)).plus("结尾")
        val input = NotebookIntelligence.context(note, ConditionSetting("条件".repeat(300), "owner", 2))
        assertTrue(input.note.startsWith("第一段"))
        assertTrue(input.note.endsWith("结尾"))
        assertTrue(input.note.contains("中段略"))
        assertFalse(input.note.contains('\uFFFD'))
        assertTrue(input.note.codePointCount(0, input.note.length) <= 10_000)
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

    @Test fun profileJsonRequiresAnObjectAndReadsRoleSeparatedHistory() {
        val profile = """{"dimension":"沟通·步骤","scope":"一般","direction":"prefer","basis":"hypothesis"}"""
        val body = """{"reply":"已记下","tags":[{"name":"把环节写下来","quote":"我列出三个步骤。","profile":$profile},{"name":"步骤","quote":"三个步骤","profile":"broken"}]}"""
        val result = NoteHttpClient.parse(response(body))
        assertEquals("hypothesis", result.tags.single().profile?.basis)
        val source = com.pebblepile.android.model.SourceRef("s", 1)
        val input = NoteContext("note", null, listOf(HistoryEntry("n", source, "2026-12-05", "quoted", listOf("流程"), "manual", listOf("流程"))))
        val data = JSONObject(NoteHttpClient.payload("model", input).getJSONArray("messages").getJSONObject(1).getString("content"))
        assertEquals("quoted", data.getJSONArray("history").getJSONObject(0).getString("text"))
        assertEquals("流程", data.getJSONArray("history").getJSONObject(0).getJSONArray("confirmed_topics").getString(0))
        assertEquals(0, data.getJSONArray("profile").length())
    }

    @Test fun mechanismWireFormatSeparatesTentativeCardsAndRejectsMalformedReferences() {
        val oldSource = com.pebblepile.android.model.SourceRef("early", 4)
        val why = "可能在意验证成本"
        val fields = """"dimension":"检查习惯","scope":"一般","direction":"prefer","basis":"hypothesis","mechanism":"$why","alternative":"可能恰好有余料""""
        val link = """{"source":{"id":"early","version":4},"quote":"我试了三张样纸。"}"""
        fun decoded(evidence: String): NoteAnswer {
            val p = """{$fields,"history_evidence":$evidence}"""
            return NoteHttpClient.parse(response("""{"reply":"回应","tags":[{"name":"先小试","quote":"我选了小瓶。","profile":$p}]}"""))
        }
        val claim = decoded("[$link]").tags.single().profile!!
        assertEquals(why, claim.mechanism)
        assertEquals(oldSource, claim.historyEvidence!!.single().source)
        assertTrue(decoded("""[{"source":{"id":"early","version":"4"},"quote":"我试了三张样纸。"}]""").tags.isEmpty())
        val card = ProfileSignal(claim.dimension, claim.scope, claim.direction, "或许先小试", "待核实线索", 20,
            listOf(ProfileQuote(oldSource, "我试了三张样纸。")), listOf(oldSource), why, claim.alternative)
        val data = JSONObject(NoteHttpClient.payload("chosen", NoteContext("下一次", null, tentative = listOf(card)))
            .getJSONArray("messages").getJSONObject(1).getString("content"))
        assertEquals(0, data.getJSONArray("profile").length())
        val weak = data.getJSONArray("tentative").getJSONObject(0)
        assertEquals(why, weak.getString("mechanism"))
        assertEquals("待核实线索", weak.getString("status"))
        assertEquals(4, weak.getJSONArray("evidence").getJSONObject(0).getJSONObject("source").getInt("version"))
    }

    @Test fun aSingleUnambiguousSiblingEvidenceArrayIsNormalizedAndParsedPerItem() {
        val ref = JSONObject().put("source", JSONObject().put("id","folio").put("version",3)).put("quote","我把线头绾了起来。")
        val invalid = JSONObject().put("source", JSONObject().put("id","other").put("version","3")).put("quote","我绾了线。")
        val links = JSONArray().put(invalid).put(ref)
        fun decode(nested: Boolean, sibling: Boolean, mechanism: Boolean = true): List<SuggestedTag> {
            val profile = JSONObject().put("dimension","线装工序").put("scope","一般")
                .put("direction","prefer").put("basis","hypothesis")
            if (mechanism) profile.put("mechanism","可能倾向先整理原料再装订")
            val tag = JSONObject().put("name","备料").put("quote","我换了线。").put("profile",profile)
            if (nested) profile.put("history_evidence", links)
            if (sibling) tag.put("history_evidence", links)
            return NoteHttpClient.parse(response(JSONObject().put("reply","收到").put("tags",JSONArray().put(tag)).toString())).tags
        }
        val expected = com.pebblepile.android.model.SourceRef("folio",3)
        assertEquals(expected, decode(true,false).single().profile!!.historyEvidence!!.single().source)
        assertEquals(expected, decode(false,true).single().profile!!.historyEvidence!!.single().source)
        assertTrue(decode(true,true).isEmpty())
        assertTrue(decode(false,true,mechanism = false).isEmpty())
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
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Previously authorized anonymous custom endpoints keep their grant until disconnected.
        context.getSharedPreferences("pebblepile_model", Context.MODE_PRIVATE).edit()
            .putString("endpoint", "https://example.invalid/v1").putString("model", "feedback")
            .putString("title_model", "titles").putBoolean("enabled", true).commit()
        val store = ModelConnectionStore(context)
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
        assertThrows(IllegalArgumentException::class.java) { store.connect("http://example.invalid", "note", null) }
        assertThrows(IllegalArgumentException::class.java) { store.connect("https://example.invalid?key=test", "note", null) }
        assertEquals("/v1/chat/completions", ModelConnectionStore.endpointUri("https://example.invalid/v1/").path)
        store.connect("https://example.invalid/v1", "note", null)
        val session = requireNotNull(store.session())
        assertTrue(session.ifCurrent { })
        store.disconnect()
        assertNull(store.session())
        assertFalse(session.ifCurrent { fail("revoked connection allowed publication") })
        assertFalse(store.read().hasKey)
    }
}
