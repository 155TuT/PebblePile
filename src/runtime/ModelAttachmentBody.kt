package com.pebblepile.android

import com.pebblepile.android.model.NoteAttachment
import com.pebblepile.android.service.ModelRequestException
import org.json.JSONObject
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.nio.charset.CharacterCodingException
import java.util.Base64
import java.util.UUID

/** A fixed-length HTTPS body. Files are streamed from private storage, including their Base64 encoding. */
internal class AttachmentBody(val length: Long, val write: (OutputStream) -> Unit) {
    companion object {
        fun text(value: String): AttachmentBody {
            val bytes = value.toByteArray(Charsets.UTF_8)
            return AttachmentBody(bytes.size.toLong()) { it.write(bytes) }
        }

        fun join(parts: List<AttachmentBody>) = AttachmentBody(parts.sumOf { it.length }) { out ->
            parts.forEach { it.write(out) }
        }
    }
}

internal class ModelFileBytes(private val open: (NoteAttachment) -> InputStream) {
    fun raw(file: NoteAttachment) = AttachmentBody(file.sizeBytes) { output ->
        open(file).use { input ->
            if (input.copyTo(output) != file.sizeBytes) throw ModelRequestException("附件大小已变化，请重新选择")
        }
    }

    fun base64(file: NoteAttachment, prefix: String): AttachmentBody {
        val count = 4L * ((file.sizeBytes + 2L) / 3L)
        return AttachmentBody(count + prefix.length + 2L) { out ->
            out.write('"'.code)
            out.write(prefix.toByteArray(Charsets.US_ASCII))
            val stream = object : FilterOutputStream(out) {
                override fun write(bytes: ByteArray, offset: Int, length: Int) = out.write(bytes, offset, length)
                override fun close() = flush()
            }
            Base64.getEncoder().wrap(stream).use { raw(file).write(it) }
            out.write('"'.code)
        }
    }

    /** Validate UTF-8 before contacting the service and measure the escaped JSON without copying a large note into RAM. */
    fun utf8(file: NoteAttachment): AttachmentBody {
        fun writeText(out: OutputStream) {
            val chars = CharArray(8192)
            val writer = out.writer(Charsets.UTF_8)
            writer.write('"'.code)
            try {
                open(file).use { input ->
                    InputStreamReader(input, Charsets.UTF_8.newDecoder()).use { reader ->
                        while (true) {
                            val n = reader.read(chars)
                            if (n < 0) break
                            val quoted = JSONObject.quote(String(chars, 0, n))
                            writer.write(quoted, 1, quoted.length - 2)
                        }
                    }
                }
            } catch (_: CharacterCodingException) {
                throw ModelRequestException("文本附件需要使用 UTF-8 编码，请转换后重试")
            }
            writer.write('"'.code)
            writer.flush()
        }
        var size = 0L
        writeText(object : OutputStream() {
            override fun write(value: Int) { size++ }
            override fun write(bytes: ByteArray, offset: Int, length: Int) { size += length }
        })
        return AttachmentBody(size, ::writeText)
    }
}

/** Replace unique string values from our JSON builder with a quoted, streaming file value. */
internal class AttachmentJson {
    private val values = linkedMapOf<String, AttachmentBody>()
    fun value(body: AttachmentBody): String = UUID.randomUUID().toString().also { values[it] = body }

    fun body(payload: JSONObject): AttachmentBody {
        val json = payload.toString()
        var position = 0
        val parts = mutableListOf<AttachmentBody>()
        for ((index, quoted, value) in values.map { (key, value) ->
            val quoted = JSONObject.quote(key)
            Triple(json.indexOf(quoted), quoted, value)
        }.sortedBy { it.first }) {
            check(index >= position)
            parts += AttachmentBody.text(json.substring(position, index))
            parts += value
            position = index + quoted.length
        }
        parts += AttachmentBody.text(json.substring(position))
        return AttachmentBody.join(parts)
    }
}
