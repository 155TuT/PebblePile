package com.pebblepile.android.service

import com.pebblepile.android.algorithm.NoteAnswer
import com.pebblepile.android.algorithm.NoteContext
import com.pebblepile.android.algorithm.NotebookIntelligence
import com.pebblepile.android.model.NoteReply
import com.pebblepile.android.repository.CoreRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

internal interface NotebookModel {
    val model: String
    fun complete(context: NoteContext): NoteAnswer
    /** The Android connection holds its configuration lock through this short local commit. */
    fun ifCurrent(block: () -> Unit): Boolean
}

internal class NoteResponder(
    private val repository: CoreRepository,
    private val connection: () -> NotebookModel?,
    private val organize: () -> Boolean = { true },
) {
    private val sending = Mutex()

    suspend fun respond(id: String): String? = withContext(Dispatchers.IO) {
        sending.withLock {
            try {
                val client = connection() ?: return@withLock null
                val input = repository.read { tx ->
                    val record = tx.record(id) ?: return@read null
                    val source = tx.sources(id).filter { it.recordId == id && it.text == record.rawText }
                        .let { rows -> rows.find { it.ref == record.bodySource } ?: rows.maxByOrNull { it.ref.sourceVersion } }
                        ?: return@read null
                    Triple(record, source, tx.futureCondition)
                } ?: return@withLock "这条笔记的原文已移除"
                val (record, source, condition) = input
                if (record.modelReply != null) return@withLock null
                val answer = client.complete(NotebookIntelligence.context(source.text, condition))
                if (answer.text.isBlank()) return@withLock "模型返回了空回应，可以重试"
                val response = NoteReply(NotebookIntelligence.head(answer.text.trim(), 2000), client.model, source.ref,
                    NotebookIntelligence.PROMPT_VERSION, NotebookIntelligence.groundedTags(id, source.ref, source.text, client.model, answer),
                    condition?.recordId, condition?.revision)
                var accepted = false
                val configured = client.ifCurrent {
                    repository.write { tx ->
                        val current = tx.record(id) ?: return@write
                        if (current.bodySource != record.bodySource || current.rawText != source.text ||
                            tx.sources(id).none { it.ref == source.ref } || tx.futureCondition != condition) return@write
                        if (current.modelReply == null) {
                            tx.putNoteReply(id, if (organize()) response else response.copy(tags = emptyList()))
                            tx.advanceRevision()
                        }
                        accepted = true
                    }
                }
                when {
                    !configured -> "模型接入已更改，请重新请求"
                    !accepted -> "笔记或长期条件已更新，请重新请求"
                    else -> null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ModelRequestException) {
                error.message
            } catch (_: IOException) {
                "暂时无法连接模型，笔记已保存在本机"
            } catch (_: Exception) {
                "回应暂时无法保存，请重试"
            }
        }
    }
}

internal class ModelRequestException(message: String) : Exception(message)
