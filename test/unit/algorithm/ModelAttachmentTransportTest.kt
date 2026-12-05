package com.pebblepile.android

import com.pebblepile.android.algorithm.NotebookIntelligence
import com.pebblepile.android.model.NoteAttachment
import com.pebblepile.android.service.ModelRequestException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.net.URL
import java.net.URLStreamHandler
import java.security.cert.Certificate
import java.util.Base64
import javax.net.ssl.HttpsURLConnection

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ModelAttachmentTransportTest {
    private val originals = mutableMapOf<String, ByteArray>()
    private fun file(name: String, mime: String, data: ByteArray): NoteAttachment {
        originals[name] = data
        return NoteAttachment(name, name, mime, data.size.toLong())
    }
    private val input = NotebookIntelligence.context("请读附件", null)
    private data class Request(val method: String, val url: URL, val headers: Map<String, List<String>>, val body: ByteArray) {
        fun json() = JSONObject(body.toString(Charsets.UTF_8))
    }
    private val calls = mutableListOf<Request>()
    private var respond: (Request) -> Pair<Int,String> = { request ->
        when {
            request.method == "DELETE" -> 200 to """{"deleted":true}"""
            request.url.path.endsWith("/files") -> 200 to """{"id":"file-${calls.size}"}"""
            request.url.path.endsWith("/messages") -> 200 to """{"content":[{"type":"text","text":"已阅原件"}]}"""
            else -> 200 to """{"choices":[{"message":{"content":"已阅原件"}}]}"""
        }
    }
    private fun transport(provider: ModelProvider, protocol: ModelProtocol, model: String, current: () -> Boolean = { true }): ModelAttachmentTransport {
        val base = provider.base(protocol).ifEmpty { "https://example.invalid/proxy/v1" }
        val endpoint = ModelConnectionStore.endpointUri(base, protocol).toString()
        val address = URL(null, endpoint, object : URLStreamHandler() {
            override fun openConnection(url: URL) = object : HttpsURLConnection(url) {
                private val data = ByteArrayOutputStream()
                private var reply = ""
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
                override fun getCipherSuite() = "fixture"
                override fun getLocalCertificates(): Array<Certificate>? = null
                override fun getServerCertificates(): Array<Certificate> = emptyArray()
                override fun getOutputStream() = data
                override fun getResponseCode(): Int {
                    assertFalse(instanceFollowRedirects)
                    if (doOutput) assertEquals(fixedContentLengthLong, data.size().toLong())
                    val request = Request(requestMethod, url, requestProperties, data.toByteArray())
                    calls += request
                    val result = respond(request)
                    reply = result.second
                    return result.first
                }
                override fun getInputStream() = reply.byteInputStream()
                override fun getErrorStream() = reply.byteInputStream()
            }
        })
        return ModelAttachmentTransport(ModelConnection(base, model, true, true, provider = provider, protocol = protocol),
            address, "synthetic-fixture", { originals.getValue(it.id).inputStream() }, current, waitForParsing = {})
    }

    @Test fun deepSeekUploadsOriginalsAndUsesItsNativeFileIdsInBothProtocols() {
        val doc = file("计划.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", byteArrayOf(80,75,3,4,-8,0,33))
        val text = file("备忘.md", "text/markdown", "明天一起看计划。".toByteArray())
        for (protocol in ModelProtocol.entries) {
            calls.clear()
            val result = transport(ModelProvider.DEEPSEEK, protocol, "deepseek-flash").complete(input,listOf(doc,text))
            assertEquals("已阅原件", result.text)
            assertEquals(listOf("POST","POST","POST","DELETE","DELETE"), calls.map { it.method })
            assertTrue(calls.all { it.url.host == "api.deepseek.com" })
            val first = calls[0].body.toString(Charsets.ISO_8859_1)
            assertTrue(first.indexOf("rich_layout_recognition") in 0 until first.indexOf("name=\"file\""))
            assertTrue(first.contains(originals.getValue(doc.id).toString(Charsets.ISO_8859_1)))
            assertTrue(first.contains("expires_after[seconds]"))
            assertTrue(calls[1].body.toString(Charsets.UTF_8).contains("明天一起看计划。"))
            val outgoing = calls[2].json().getJSONArray("messages")
            val blocks = outgoing.getJSONObject(outgoing.length()-1).getJSONArray("content")
            assertEquals("请读附件", JSONObject(blocks.getJSONObject(0).getString("text")).getString("note"))
            for (i in 1..2) {
                val part = blocks.getJSONObject(i)
                if (protocol == ModelProtocol.OPENAI) {
                    assertEquals("file", part.getString("type"))
                    assertEquals("file-$i", part.getString("file_id"))
                } else {
                    assertEquals("document", part.getString("type"))
                    assertEquals("file-$i", part.getJSONObject("source").getString("file_id"))
                }
            }
            assertEquals(listOf("/files/file-1","/files/file-2"), calls.takeLast(2).map { it.url.path })
        }
    }

    @Test fun qwenLongUsesASecondSystemMessageContainingOnlyUploadedIds() {
        val doc = file("说明.pdf","application/pdf","%PDF-1.4".toByteArray())
        val text = file("表格.csv","text/csv","a,b".toByteArray())
        transport(ModelProvider.QWEN, ModelProtocol.OPENAI, "qwen-long").complete(input,listOf(doc,text))
        val messages = calls[2].json().getJSONArray("messages")
        val instruction = messages.getJSONObject(0).getString("content")
        assertTrue(instruction.startsWith(NotebookIntelligence.SYSTEM_PROMPT))
        assertTrue("个人画像的逐字依据限本人写下的本条正文或较早笔记" in instruction)
        assertEquals("fileid://file-1,fileid://file-2", messages.getJSONObject(1).getString("content"))
        assertTrue(calls[0].body.toString(Charsets.UTF_8).contains("file-extract"))
        assertEquals("/compatible-mode/v1/files", calls.first().url.path)
        assertEquals("user",messages.getJSONObject(2).getString("role"))
        assertTrue(calls.takeLast(2).all { it.method == "DELETE" })
    }

    @Test fun qwenRetriesTheSameParsedFileIdAndUploadsTheFileOnlyOnce() {
        val standard = respond
        var chatCount = 0
        respond = { req ->
            if (req.url.path.endsWith("/completions") && ++chatCount == 1) 400 to """{"error":{"message":"File parsing in progress"}}"""
            else standard(req)
        }
        val doc = file("说明.pdf", "application/pdf", "%PDF 数据".toByteArray())
        transport(ModelProvider.QWEN, ModelProtocol.OPENAI, "qwen-long").complete(input, listOf(doc))
        assertEquals(4, calls.size)
        assertEquals(calls[1].json().toString(), calls[2].json().toString())
        assertEquals("/compatible-mode/v1/files/file-1", calls.last().url.path)
    }

    @Test fun domesticVisionModelsReceiveOriginalImageBytesAndTextOnlyModelsRejectTheBatch() {
        val photo = file("图片.png", "image/png", byteArrayOf(-119,80,78,71,31,2,7))
        val models = mapOf(ModelProvider.ZHIPU to "glm-4.6v", ModelProvider.MINIMAX to "MiniMax-M3.1-Flash",
            ModelProvider.QWEN to "qwen3-vl-plus")
        for ((provider, model) in models) for (protocol in ModelProtocol.entries) {
            calls.clear()
            transport(provider, protocol, model).complete(input, listOf(photo))
            val messages = calls.single().json().getJSONArray("messages")
            val image = messages.getJSONObject(messages.length()-1).getJSONArray("content").getJSONObject(1)
            val encoded = if (protocol == ModelProtocol.CLAUDE) image.getJSONObject("source").getString("data")
                else image.getJSONObject("image_url").getString("url").substringAfter(',')
            assertArrayEquals(originals.getValue(photo.id), Base64.getDecoder().decode(encoded))
        }
        calls.clear()
        assertThrows(ModelRequestException::class.java) {
            transport(ModelProvider.ZHIPU, ModelProtocol.OPENAI, "glm-4.7").complete(input,listOf(photo))
        }
        assertTrue(calls.isEmpty())
    }

    @Test fun inlineContentIsOrderedAndDecodesToTheActualPdfImageAndUtf8Bytes() {
        val doc = file("笔记.pdf","application/pdf",byteArrayOf(37,80,68,70,0,17,-1))
        val image = file("图.png","image/png",byteArrayOf(-119,80,78,71,3,2,1))
        val text = file("原文.txt","text/plain",("字".repeat(8191)+"🌿\n\"试验\"\\").toByteArray())
        for (protocol in ModelProtocol.entries) {
            calls.clear()
            transport(ModelProvider.CUSTOM,protocol,"model").complete(input,listOf(doc,image,text))
            val messages = calls.single().json().getJSONArray("messages")
            val blocks = messages.getJSONObject(messages.length()-1).getJSONArray("content")
            val pdf = blocks.getJSONObject(1)
            val photo = blocks.getJSONObject(2)
            val pdfBytes: String
            val imgBytes: String
            if (protocol == ModelProtocol.CLAUDE) {
                assertEquals("document",pdf.getString("type"))
                pdfBytes=pdf.getJSONObject("source").getString("data")
                imgBytes=photo.getJSONObject("source").getString("data")
            } else {
                assertEquals("file",pdf.getString("type"))
                pdfBytes=pdf.getJSONObject("file").getString("file_data").substringAfter(',')
                imgBytes=photo.getJSONObject("image_url").getString("url").substringAfter(',')
            }
            assertArrayEquals(originals.getValue(doc.id), Base64.getDecoder().decode(pdfBytes))
            assertArrayEquals(originals.getValue(image.id), Base64.getDecoder().decode(imgBytes))
            assertArrayEquals(originals.getValue(text.id), blocks.getJSONObject(3).getString("text").toByteArray())
        }
    }

    @Test fun unsupportedWholeBatchIsRejectedBeforeUploadAndFailedTurnDeletesUploadedFiles() {
        val doc = file("资料.docx","application/vnd.openxmlformats-officedocument.wordprocessingml.document","合成".toByteArray())
        val invalid = file("压缩包.zip","application/zip",byteArrayOf(1))
        val client=transport(ModelProvider.DEEPSEEK,ModelProtocol.OPENAI,"deepseek-flash")
        assertThrows(ModelRequestException::class.java) { client.complete(input,listOf(doc,invalid)) }
        assertTrue(calls.isEmpty())
        val standard = respond
        respond = { req -> if (req.url.path.endsWith("completions")) 400 to "{}" else standard(req) }
        assertThrows(ModelRequestException::class.java) { client.complete(input,listOf(doc)) }
        assertEquals(listOf("POST","POST","DELETE"),calls.map { it.method })
        calls.clear()
        val revoked = transport(ModelProvider.DEEPSEEK,ModelProtocol.OPENAI,"deepseek-flash") { calls.isEmpty() }
        assertThrows(ModelRequestException::class.java) { revoked.complete(input,listOf(doc)) }
        assertEquals(listOf("POST","DELETE"),calls.map { it.method })
    }

    @Test fun cleanupFailureRetriesEachRemoteFileAndReportsThatTheReplyWasNotSaved() {
        val standard = respond
        respond = { req -> if (req.method == "DELETE" && req.url.path.endsWith("file-1")) 503 to "{}" else standard(req) }
        val client = transport(ModelProvider.DEEPSEEK, ModelProtocol.OPENAI, "deepseek-flash")
        val a = file("一.txt","text/plain","a".toByteArray())
        val b = file("二.txt","text/plain","b".toByteArray())
        val error = assertThrows(ModelRequestException::class.java) { client.complete(input, listOf(a,b)) }
        assertTrue("临时文件清理失败" in error.message.orEmpty())
        assertTrue("回应尚未保存" in error.message.orEmpty())
        assertEquals(listOf("/files/file-1","/files/file-1","/files/file-2"), calls.filter { it.method == "DELETE" }.map { it.url.path })
    }
}
