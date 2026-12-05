package com.pebblepile.android.db

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import com.pebblepile.android.CaptureDraft
import com.pebblepile.android.CaptureDraftStore
import com.pebblepile.android.NoteAttachmentFiles
import com.pebblepile.android.model.*
import com.pebblepile.android.repository.RepositoryWriteException
import com.pebblepile.android.service.LocalCoreApi
import com.pebblepile.android.service.NoteResponder
import com.pebblepile.android.service.NotebookModel
import com.pebblepile.android.service.ModelRequestException
import com.pebblepile.android.algorithm.NoteAnswer
import com.pebblepile.android.algorithm.NoteContext
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NoteAttachmentContractTest {
    @Test fun versionEightNotesKeepTheirTextAndAcceptNewAttachmentsInTheSameConversation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "attachment-upgrade"
        val worker = Executors.newSingleThreadExecutor()
        try { worker.submit {
            val original = PebbleDatabase.build(context, name)
            val old = LocalCoreApi(RoomCoreRepository(original)).recordTurn("实验课安排", "home", "old")
            val sql = original.openHelper.writableDatabase
            sql.execSQL("DROP TABLE note_attachments")
            sql.version = 8
            original.close()
            val upgraded = PebbleDatabase.build(context, name)
            try {
                val api = LocalCoreApi(RoomCoreRepository(upgraded))
                val note = api.getRecordDetail(requireNotNull(old.recordId))!!.record
                assertEquals("实验课安排", note.rawText)
                assertTrue(note.noteAttachments.isEmpty())
                assertFalse(api.editRecord(note.id, note.revision, "", "", "empty").success)
                val attachment = NoteAttachmentEntity(UUID.randomUUID().toString(), "讲义.pdf", "application/pdf", 3, "abc")
                upgraded.attachmentDao().insert(attachment)
                val next = api.recordTurn("", "home", "new", old.conversationId, listOf(attachment.metadata()))
                assertTrue(next.success)
                val offline = NoteResponder(RoomCoreRepository(upgraded), { error("离线提交不得在启用接入后自动发送") })
                runBlocking { assertNull(offline.respond(requireNotNull(next.recordId), next.source)) }
                assertEquals(ResponseStage.LOCAL_ONLY, api.getRecordDetail(requireNotNull(next.recordId))!!.record.responseStage)
                assertEquals(listOf(note.id, next.recordId), api.conversationRecords(requireNotNull(old.conversationId)).map { it.id })
            } finally { upgraded.close() }
        }.get() } finally { worker.shutdownNow(); context.deleteDatabase(name) }
    }

    @Test fun pickedFilesSurviveDraftRecoverySaveReplayAndDeletion() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val picks = File(context.cacheDir, "picker").apply { mkdirs() }
        val original = File(picks, "课程安排.txt").apply { writeText("周三下午") }
        val second = File(picks, "车票.txt").apply { writeText("周六早班") }
        val bad = File(picks, "truncated.txt").apply { writeText("partial") }
        fun uri(file: File): Uri = Uri.Builder().scheme("content").authority("notebook.picker").appendPath(file.name).build()
        val picker = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "text/plain"
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?) =
                MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
                    val source = File(picks, uri.lastPathSegment!!)
                    addRow(arrayOf(source.name, source.length() + if (source == bad) 1 else 0))
                }
            override fun openFile(uri: Uri, mode: String) = ParcelFileDescriptor.open(File(picks, uri.lastPathSegment!!), ParcelFileDescriptor.MODE_READ_ONLY)
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
        }
        picker.attachInfo(context, android.content.pm.ProviderInfo().apply { authority = "notebook.picker" })
        ShadowContentResolver.registerProviderInternal("notebook.picker", picker)
        val worker = Executors.newSingleThreadExecutor()
        try { worker.submit {
            val drafts = CaptureDraftStore(context)
            val database = RoomStore.database(context)
            val dao = database.attachmentDao()
            val files = NoteAttachmentFiles(context)
            val core = LocalCoreApi(RoomCoreRepository(database), attachmentDestination = { "test" })
            drafts.save(CaptureDraft("本周"), "origin")
            assertThrows(IOException::class.java) { drafts.importAttachments("origin", listOf(uri(original), uri(bad))) }
            assertTrue(dao.pending().isEmpty())
            assertTrue(drafts.load("origin").attachments.isEmpty())
            drafts.importAttachments("origin", listOf(uri(original), uri(second)))
            drafts.importAttachments("origin", emptyList())
            drafts.recoverConversation("origin")
            val stored = CaptureDraftStore(context).load()
            assertEquals("本周", stored.text)
            assertEquals(listOf(original.name, second.name), stored.attachments.map { it.name })
            assertTrue(original.delete())
            val (first, other) = stored.attachments
            val privateDir = File(context.filesDir, "note-attachments")
            val firstFile = File(privateDir, first.id)
            assertEquals("周三下午", firstFile.readText())
            assertEquals(64, dao.get(first.id)!!.sha256.length)
            drafts.removeAttachment(null, other.id)
            assertFalse(File(privateDir, other.id).exists())
            assertNull(dao.get(other.id))
            val detached = File(privateDir, UUID.randomUUID().toString()).apply { writeText("partial") }
            files.import(uri(second)) // process death between registering a completed copy and publishing its draft
            drafts.recoverFiles()
            assertFalse(detached.exists())
            assertEquals(listOf(first.id), dao.pending())
            val attachments = listOf(first)
            val failed = LocalCoreApi(RoomCoreRepository(database) { throw RepositoryWriteException() })
            assertFalse(failed.recordTurn("", "home", "try", null, attachments).success)
            assertEquals(listOf(first.id), dao.pending())
            val saved = core.recordTurn("", "home", "save", null, attachments)
            assertTrue(saved.success)
            val id = requireNotNull(saved.recordId)
            assertEquals(saved, core.recordTurn("", "home", "save", null, attachments))
            assertFalse(core.recordTurn("", "home", "save", null, listOf(other)).success)
            assertFalse(core.recordTurn("", "home", "reuse", null, attachments).success)
            assertEquals(id, dao.get(first.id)!!.recordId)
            assertEquals(attachments, core.getRecordDetail(id)!!.record.noteAttachments)
            assertEquals(ResponseStage.PENDING, core.getRecordDetail(id)!!.record.responseStage)
            val repository = RoomCoreRepository(database)
            val textOnly = object : NotebookModel {
                override val model = "text"
                override fun complete(context: NoteContext): NoteAnswer = error("不支持附件时不能静默按正文发送")
                override fun ifCurrent(block: () -> Unit): Boolean { block(); return true }
            }
            val changed = runBlocking { NoteResponder(repository, { textOnly }).respond(id, saved.source) }
            assertTrue(changed.orEmpty().contains("接入已更改"))
            runBlocking { assertNull(NoteResponder(repository, { null }).respond(id)) }
            assertEquals(ResponseStage.LOCAL_ONLY, core.getRecordDetail(id)!!.record.responseStage)
            val unsupported = runBlocking { NoteResponder(repository, { textOnly }).respond(id) }
            assertTrue(unsupported.orEmpty().contains("无法读取附件"))
            assertEquals(ResponseStage.FAILED, core.getRecordDetail(id)!!.record.responseStage)
            assertEquals(listOf(first), core.getRecordDetail(id)!!.record.noteAttachments)
            assertTrue(firstFile.exists())
            val client = object : NotebookModel {
                override val model = "test"
                override fun ifCurrent(block: () -> Unit): Boolean { block(); return true }
                override fun complete(context: NoteContext): NoteAnswer = error("附件需要单独传入")
                override fun complete(context: NoteContext, attachments: List<NoteAttachment>): NoteAnswer {
                    assertEquals("", context.note)
                    assertEquals(listOf(first), attachments)
                    assertEquals("周三下午", files.openForModel(attachments.single()).bufferedReader().use { it.readText() })
                    return NoteAnswer("材料写的是周三下午。")
                }
                override fun title(note: String): String = error("纯附件记录保留本地名称")
            }
            runBlocking { assertNull(NoteResponder(repository, { client }).respond(id)) }
            val answered = core.getRecordDetail(id)!!.record
            assertEquals("材料写的是周三下午。", answered.modelReply!!.text)
            assertEquals(listOf(first.id), answered.modelReply!!.inputAttachmentIds)
            assertTrue(answered.rawText.isEmpty() && answered.tags.isEmpty())
            assertTrue(core.recordTurn("领取课表", "home", "continue", saved.conversationId).success)
            assertEquals("领取课表", core.queryConversations().single().title)
            val updated = core.editRecord(id, saved.revision!!, "", "下周再看", "edit")
            assertTrue(core.editRecord(id, updated.revision!!, "", "", "clear-text").success)
            assertEquals(attachments, core.getRecordDetail(id)!!.record.noteAttachments)
            val sent = drafts.load()
            drafts.saveText(sent.edit("下一条草稿"), null)
            drafts.clearSubmitted(null, sent.operationId, attachments)
            assertEquals("下一条草稿", drafts.load().text)
            assertTrue(drafts.load().attachments.isEmpty())
            drafts.recoverFiles()
            assertTrue(firstFile.exists())
            val target = DeleteTarget(DeleteTargetType.CONVERSATION, requireNotNull(saved.conversationId))
            var cleanupId: String? = null
            val late = object : NotebookModel by client {
                override fun complete(context: NoteContext, attachments: List<NoteAttachment>): NoteAnswer {
                    val preview = core.previewDeleteMemory(target).deletePreview!!
                    assertEquals(1, preview.impact.remove["attachment"])
                    val deletion = core.deleteMemory(DeleteRequest(target, preview.previewId, preview.baseRevision, "delete"))
                    cleanupId = requireNotNull(deletion.jobId)
                    return NoteAnswer("在删除前已经发送的请求返回了回应")
                }
            }
            runBlocking { NoteResponder(repository, { late }).respond(id) }
            assertNull(core.getRecordDetail(id))
            assertNull(database.noteResponseDao().forRecord(id))
            assertNull(dao.visible(first.id))
            assertThrows(ModelRequestException::class.java) { files.openForModel(first) }
            val runner = RoomCleanupRunner(database, files::purge)
            while (!runner.advance(requireNotNull(cleanupId))) { }
            assertFalse(firstFile.exists())
            assertNull(dao.get(first.id))
        }.get() } finally { worker.shutdownNow() }
    }
}
