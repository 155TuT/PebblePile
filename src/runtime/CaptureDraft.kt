package com.pebblepile.android

import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteException
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.pebblepile.android.db.DbJson
import com.pebblepile.android.model.NoteAttachment
import com.pebblepile.android.repository.RepositoryWriteException
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors

internal data class CaptureDraft(
    val text: String = "",
    val captureMethod: String = "app_home_record",
    val operationId: String = UUID.randomUUID().toString(),
    val attachments: List<NoteAttachment> = emptyList(),
) {
    fun edit(text: String): CaptureDraft = if (text == this.text) this else copy(text = text, operationId = UUID.randomUUID().toString())
}

/** Keep the request ID alongside its text so a cold-start retry replays the same save. */
internal class CaptureDraftStore(context: Context) {
    private companion object {
        val lock = Any()
        val fileLock = Any()
        val fileCleaner = Executors.newSingleThreadExecutor()
    }

    private val preferences = context.getSharedPreferences("pebblepile_capture_draft", Context.MODE_PRIVATE)
    private val files = NoteAttachmentFiles(context.applicationContext)

    // The unscoped keys also restore drafts written on the original welcome screen.
    private fun key(conversationId: String?, name: String) = conversationId?.let { "conversation/$it/$name" } ?: name

    fun load(conversationId: String? = null): CaptureDraft = synchronized(lock) {
        CaptureDraft(
            preferences.getString(key(conversationId, "text"), null).orEmpty(),
            preferences.getString(key(conversationId, "captureMethod"), null)
                ?: if (conversationId == null && preferences.getString("mode", null) == "Chat") "app_home_dialog" else "app_home_record",
            preferences.getString(key(conversationId, "operationId"), null) ?: UUID.randomUUID().toString(),
            DbJson.decode<List<NoteAttachment>>(preferences.getString(key(conversationId, "attachments"), null)).orEmpty(),
        )
    }

    fun save(draft: CaptureDraft, conversationId: String? = null) = synchronized(lock) {
        val removed = load(conversationId).attachments - draft.attachments.toSet()
        edit(preferences.edit(), draft, conversationId).apply()
        if (removed.isNotEmpty()) fileCleaner.execute {
            // The startup recovery worker can retry a temporarily unavailable database or filesystem.
            try { recoverFiles() } catch (_: SQLiteException) { } catch (_: RepositoryWriteException) { }
        }
    }

    fun saveText(draft: CaptureDraft, conversationId: String?) = synchronized(lock) {
        val current = load(conversationId)
        save(draft.copy(attachments = current.attachments), conversationId)
    }

    private fun edit(edit: SharedPreferences.Editor, draft: CaptureDraft, conversationId: String?): SharedPreferences.Editor {
        if (conversationId == null) edit.remove("mode")
        if (draft.text.isEmpty() && draft.attachments.isEmpty()) {
            for (name in listOf("text", "captureMethod", "operationId", "attachments")) edit.remove(key(conversationId, name))
        } else {
            edit.putString(key(conversationId, "text"), draft.text)
                .putString(key(conversationId, "captureMethod"), draft.captureMethod)
                .putString(key(conversationId, "operationId"), draft.operationId)
                .putString(key(conversationId, "attachments"), DbJson.encode(draft.attachments))
        }
        return edit
    }

    fun importAttachments(conversationId: String?, uris: List<Uri>): Unit = synchronized(fileLock) {
        if (uris.isEmpty()) return@synchronized
        val added = mutableListOf<NoteAttachment>()
        try {
            for (uri in uris.distinct()) added.add(files.import(uri))
            synchronized(lock) {
                val old = load(conversationId)
                val updated = old.copy(attachments = old.attachments + added, operationId = UUID.randomUUID().toString())
                if (!edit(preferences.edit(), updated, conversationId).commit()) throw AttachmentImportException("草稿保存失败，请重试")
            }
        } catch (failure: Exception) {
            synchronized(lock) {
                val ids = draftAttachmentIds()
                added.filterNot { it.id in ids }.forEach { files.discard(it.id) }
            }
            if (failure is AttachmentImportException || failure is java.util.concurrent.CancellationException) throw failure
            throw AttachmentImportException("附件读取失败，请重新选择文件", failure)
        }
    }

    fun removeAttachment(conversationId: String?, id: String): Unit = synchronized(fileLock) {
        synchronized(lock) {
            val old = load(conversationId)
            val next = old.attachments.filterNot { it.id == id }
            if (old.attachments != next) {
                val updated = old.copy(attachments = next, operationId = UUID.randomUUID().toString())
                if (!edit(preferences.edit(), updated, conversationId).commit()) throw IOException("草稿保存失败，请重试")
            }
            if (id !in draftAttachmentIds()) files.discard(id)
        }
    }

    fun recoverConversation(origin: String) = synchronized(lock) {
        val source = load(origin)
        if (source.text.isEmpty() && source.attachments.isEmpty()) return@synchronized
        val welcome = load()
        val text = listOf(welcome.text, source.text).filter(String::isNotBlank).joinToString("\n\n")
        val combined = CaptureDraft(text, attachments = (welcome.attachments + source.attachments).distinctBy { it.id })
        val editor = edit(preferences.edit(), combined, null)
        edit(editor, CaptureDraft(), origin).apply()
    }

    private fun draftAttachmentIds() = preferences.all.entries.filter { it.key == "attachments" || it.key.endsWith("/attachments") }
        .flatMap { DbJson.decode<List<NoteAttachment>>(it.value as? String).orEmpty() }.mapTo(mutableSetOf()) { it.id }

    fun recoverFiles() = synchronized(fileLock) {
        val ids = synchronized(lock) { draftAttachmentIds() }
        files.recover(ids)
    }

    fun clearSubmitted(conversationId: String?, operationId: String, submitted: List<NoteAttachment> = emptyList()): Unit = synchronized(lock) {
        val current = load(conversationId)
        if (current.operationId == operationId) {
            save(CaptureDraft(), conversationId)
        } else if (submitted.isNotEmpty()) {
            val remaining = current.attachments - submitted.toSet()
            if (remaining != current.attachments) save(current.copy(attachments = remaining, operationId = UUID.randomUUID().toString()), conversationId)
        }
    }

    fun observe(conversationId: String?, changed: (CaptureDraft) -> Unit): () -> Unit {
        val operationKey = key(conversationId, "operationId")
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == operationKey || key == null) changed(load(conversationId))
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        changed(load(conversationId))
        return { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
}

@Composable
internal fun rememberCaptureDraft(store: CaptureDraftStore, conversationId: String?): CaptureDraft {
    val current = remember(store, conversationId) { mutableStateOf(store.load(conversationId)) }
    DisposableEffect(store, conversationId) {
        val unsubscribe = store.observe(conversationId) { current.value = it }
        onDispose { unsubscribe() }
    }
    return current.value
}
