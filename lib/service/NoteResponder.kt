package com.pebblepile.android.service

import com.pebblepile.android.algorithm.NoteAnswer
import com.pebblepile.android.algorithm.CaptureMetadata
import com.pebblepile.android.algorithm.NoteContext
import com.pebblepile.android.algorithm.NotebookIntelligence
import com.pebblepile.android.model.NoteReply
import com.pebblepile.android.model.MemoryStage
import com.pebblepile.android.model.ResponseStage
import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.model.SourceRef
import com.pebblepile.android.model.TitleOrigin
import com.pebblepile.android.model.CoreTask
import com.pebblepile.android.model.TaskKind
import com.pebblepile.android.model.TurnProcessing
import com.pebblepile.android.repository.CoreWriter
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
    fun title(note: String): String? = null
    /** The Android connection holds its configuration lock through this short local commit. */
    fun ifCurrent(block: () -> Unit): Boolean
}

internal class NoteResponder(
    private val repository: CoreRepository,
    private val connection: () -> NotebookModel?,
    private val onTaskQueued: (CoreTask) -> Unit = {},
) {
    private val locks = Array(16) { Mutex() }

    suspend fun respond(id: String, expectedSource: SourceRef? = null): String? = withContext(Dispatchers.IO) {
        locks[Math.floorMod(id.hashCode(), locks.size)].withLock {
            val record = repository.write { tx ->
                val existing = tx.record(id) ?: return@write null
                if (expectedSource != null && existing.bodySource != expectedSource) return@write null
                if (existing.processing != null) return@write existing
                // Material added through the source API joins the same workflow on its first reply.
                val state = if (existing.modelReply == null) TurnProcessing(existing.conversationId)
                    else TurnProcessing(existing.conversationId, ResponseStage.RECEIVED, MemoryStage.WRITTEN)
                existing.copy(processing = state).also { tx.putRecord(it); tx.advanceRevision() }
            } ?: return@withLock null
            processTurn(record, explicit = expectedSource == null)
        }
    }

    /** Each publication checks the source again. An edit can commit while the HTTPS request is in flight. */
    private fun processTurn(record: PebbleRecord, explicit: Boolean): String? {
        val source = record.bodySource ?: repository.read { tx ->
            tx.sources(record.id).lastOrNull { it.recordId == record.id && it.text == record.rawText }?.ref
        } ?: return "这条记录的原文已移除"
        fun update(after: (CoreWriter, PebbleRecord) -> Unit = { _, _ -> }, block: (PebbleRecord) -> PebbleRecord): Boolean = repository.write { tx ->
            val current = tx.record(record.id) ?: return@write false
            if (current.bodySource != record.bodySource || current.rawText != record.rawText ||
                tx.sources(record.id).none { it.ref == source }) return@write false
            val updated = block(current)
            if (updated != current) { tx.putRecord(updated); after(tx, updated); tx.advanceRevision() }
            true
        }
        fun failure(message: String, memory: Boolean): String {
            update { it.copy(processing = it.processing!!.let { stage ->
                if (memory) stage.copy(memory = MemoryStage.FAILED, error = message)
                else stage.copy(response = ResponseStage.FAILED, error = message)
            }) }
            return message
        }
        var memoryPhase = false
        try {
            val needsResponse = record.modelReply == null && (record.responseStage == ResponseStage.PENDING ||
                record.responseStage == ResponseStage.SENDING || explicit)
            if (needsResponse) {
                val client = connection()
                if (client == null) {
                    if (!update { it.copy(processing = it.processing!!.copy(response = ResponseStage.LOCAL_ONLY, error = null)) }) return null
                } else {
                    if (!update { it.copy(processing = it.processing!!.copy(response = ResponseStage.SENDING, memory = MemoryStage.WAITING, error = null)) }) return null
                    val condition = repository.read { it.futureCondition }
                    val answer = client.complete(NotebookIntelligence.context(record.rawText, condition))
                    if (answer.text.isBlank()) return failure("模型返回了空回应，可以重试", false)
                    val reply = NoteReply(NotebookIntelligence.head(answer.text.trim(), 10_000), client.model, source,
                        NotebookIntelligence.PROMPT_VERSION, NotebookIntelligence.groundedTags(record.id, source, record.rawText, client.model, answer),
                        condition?.recordId, condition?.revision)
                    var published = false
                    client.ifCurrent {
                        repository.write { tx ->
                            val current = tx.record(record.id) ?: return@write
                            if (current.bodySource != record.bodySource || current.rawText != record.rawText ||
                                tx.sources(record.id).none { it.ref == source } || tx.futureCondition != condition) return@write
                            tx.putRecord(current.copy(processing = current.processing!!.copy(response = ResponseStage.RECEIVED, memory = MemoryStage.WAITING)))
                            tx.putNoteReply(current.id, reply)
                            tx.advanceRevision()
                            published = true
                        }
                    }
                    if (!published) return failure("原文、长期条件或模型接入已更新，可以重新回应", false)
                }
            } else if (record.responseStage == ResponseStage.FAILED) return record.processingError
            memoryPhase = true
            val current = repository.read { it.record(record.id) } ?: return null
            if (current.memoryStage != MemoryStage.WRITTEN) {
                if (!update { it.copy(processing = it.processing!!.copy(memory = MemoryStage.PROCESSING, error = null)) }) return null
                var queued: CoreTask? = null
                if (!update(after = { tx, note ->
                    if (CaptureMetadata.usesBundledScene(note.rawText)) {
                        val key = "turn-organize-${source.sourceId}-${source.sourceVersion}"
                        if (tx.task(key) == null) {
                            tx.enableOrganizing(note.id, source)
                            val task = CoreTask(key, note.id, TaskKind.ORGANIZE, note.revision)
                            tx.putTask(task)
                            queued = task
                        }
                    }
                }) { note ->
                    val metadata = CaptureMetadata.apply(note, source)
                    val fresh = metadata.tags.filter { candidate -> note.tags.none { it.id == candidate.id || it.name == candidate.name } }
                    note.copy(people = metadata.people, tags = note.tags + fresh,
                        processing = note.processing!!.copy(memory = MemoryStage.WRITTEN, error = null))
                }) return null
                queued?.let(onTaskQueued)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ModelRequestException) {
            return failure(error.message ?: "模型请求失败，可以重试", memoryPhase)
        } catch (_: IOException) {
            return failure("暂时无法连接模型，笔记已保存在本机", memoryPhase)
        } catch (_: Exception) {
            return failure(if (memoryPhase) "记忆暂时无法写入，可以重试" else "回应暂时无法保存，可以重试", memoryPhase)
        }
        nameConversation(record, source)
        return null
    }

    private fun nameConversation(record: PebbleRecord, source: SourceRef) {
        val eligible = repository.read { tx -> tx.conversation(record.conversationId)?.let {
            it.titleOrigin == TitleOrigin.FIRST_NOTE && it.titleRecordId == record.id && tx.record(record.id)?.modelReply?.source == source
        } } == true
        if (!eligible) return
        try {
            val client = connection() ?: return
            val title = client.title(NotebookIntelligence.context(record.rawText, null).note)?.lineSequence()
                ?.map(String::trim)?.firstOrNull(String::isNotEmpty)?.takeIf { it.none(Char::isISOControl) } ?: return
            client.ifCurrent {
                repository.write { tx ->
                    val thread = tx.conversation(record.conversationId) ?: return@write
                    if (thread.titleOrigin != TitleOrigin.FIRST_NOTE || thread.titleRecordId != record.id ||
                        tx.record(record.id)?.modelReply?.source != source) return@write
                    tx.putConversation(thread.copy(title = NotebookIntelligence.head(title, 48), titleOrigin = TitleOrigin.MODEL,
                        revision = thread.revision + 1))
                    tx.advanceRevision()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The saved first line already names the conversation. A later retry can refine it.
        }
    }
}

internal class ModelRequestException(message: String) : Exception(message)
