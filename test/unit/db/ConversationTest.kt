package com.pebblepile.android.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pebblepile.android.AndroidCoreApi
import com.pebblepile.android.algorithm.*
import com.pebblepile.android.model.*
import com.pebblepile.android.service.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConversationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "conversation-contract"
    private fun open() = Room.databaseBuilder(context, PebbleDatabase::class.java, name).allowMainThreadQueries().build()
    private var database = open()
    private var connection: NotebookModel? = null
    private fun core(): AndroidCoreApi {
        val storage = RoomCoreRepository(database)
        return AndroidCoreApi(storage, responder = NoteResponder(storage, { connection }))
    }
    @After fun close() { database.close(); context.deleteDatabase(name) }

    @Test fun versionSevenPreservesEachNoteItsTitleAndItsSourceVersions() {
        val api = core()
        val first = api.recordExperience(CaptureRequest("每周复习", "share", "legacy-a"))
        val second = api.recordExperience(CaptureRequest("个人日记", "home", "legacy-b"))
        val id = first.recordId!!
        api.editRecord(id, first.revision!!, "学期计划", "每周两次复习", "edit")
        val sql = database.openHelper.writableDatabase
        sql.execSQL("DROP TABLE conversation_turns")
        sql.execSQL("DROP TABLE conversations")
        sql.version = 7
        database.close()
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            worker.submit {
                val upgraded = PebbleDatabase.build(context, name)
                try {
                    val after = AndroidCoreApi(RoomCoreRepository(upgraded))
                    assertEquals(2, after.queryConversations().size)
                    val thread = after.queryConversations().single { it.title == "学期计划" }
                    val note = after.conversationRecords(thread.id).single()
                    assertEquals(id, note.id)
                    assertEquals(ResponseStage.LOCAL_ONLY, note.responseStage)
                    assertEquals(MemoryStage.WRITTEN, note.memoryStage)
                    assertEquals(2, after.getRecordDetail(id)!!.sources.size)
                    val edit = after.editRecord(id, note.revision, note.title, "期末复习", "edit-after-upgrade")
                    assertTrue(edit.success)
                    assertEquals(ResponseStage.PENDING, after.getRecordDetail(id)!!.record.responseStage)
                    assertEquals(MemoryStage.WAITING, after.getRecordDetail(id)!!.record.memoryStage)
                    assertEquals(3, after.getRecordDetail(id)!!.sources.size)
                    val appended = after.recordTurn("期末再过一遍", "home", "resume", thread.id)
                    assertEquals(listOf(id, appended.recordId), after.conversationRecords(thread.id).map { it.id })
                    assertNotEquals(thread.id, after.getRecordDetail(second.recordId!!)!!.record.conversationId)
                } finally { upgraded.close() }
            }.get()
        } finally { worker.shutdownNow(); database = open() }
    }

    @Test fun deletingNamingSourceReplacesOnlyAnAutomaticTitle() {
        val api = core()
        fun remove(id: String) {
            val target = DeleteTarget(DeleteTargetType.RECORD, id)
            val preview = api.previewDeleteMemory(target).deletePreview!!
            assertTrue(api.deleteMemory(DeleteRequest(target, preview.previewId, preview.baseRevision, "delete-$id")).success)
        }
        val a = api.recordTurn("首条原文", "home", "a")
        val b = api.recordTurn("后续原文", "home", "b", a.conversationId)
        remove(a.recordId!!)
        val thread = api.queryConversations().single()
        assertEquals("后续原文", thread.title)
        assertEquals(b.recordId, thread.titleRecordId)
        val renamed = api.renameConversation(thread.id, thread.revision, "手工命名", "rename")
        assertTrue(renamed.success)
        api.recordTurn("下一条", "home", "c", thread.id)
        remove(b.recordId!!)
        assertEquals("手工命名", api.queryConversations().single().title)
    }

    @Test fun conversationsOwnDistinctOrderedTurnsAndDeleteTogether() = runBlocking {
        val api = core()
        val a = api.recordTurn("周二学游泳", "home", "a")
        val thread = a.conversationId!!
        assertEquals(a, api.recordTurn("周二学游泳", "home", "a"))
        val b = api.recordTurn("记下泳池地址", "home", "b", thread)
        val separate = api.recordTurn("项目周会", "home", "c")
        assertNotEquals(thread, separate.conversationId)
        assertEquals(listOf(a.recordId, b.recordId), api.conversationRecords(thread).map { it.id })
        val before = api.conversationRecords(thread).first()
        assertEquals(ResponseStage.PENDING, before.responseStage)
        assertEquals(MemoryStage.WAITING, before.memoryStage)
        assertTrue(before.tags.isEmpty())
        assertNull(api.requestNoteReply(before.id))
        val processed = api.getRecord(before.id)!!
        assertEquals(ResponseStage.LOCAL_ONLY, processed.responseStage)
        assertEquals(MemoryStage.WRITTEN, processed.memoryStage)
        assertEquals(listOf("运动"), processed.tags.map { it.name })
        assertEquals(a.revision, processed.revision)
        val target = DeleteTarget(DeleteTargetType.CONVERSATION, thread)
        val preview = api.previewDeleteMemory(target).deletePreview!!
        assertEquals(2, preview.impact.remove["record"])
        val deletion = api.deleteMemory(DeleteRequest(target, preview.previewId, preview.baseRevision, "delete"))
        assertTrue(deletion.success)
        assertEquals(listOf(separate.conversationId), api.queryConversations().map { it.id })
        assertTrue(api.conversationRecords(thread).isEmpty())
        assertFalse(api.recordTurn("继续记录", "home", "late", thread).success)
        assertFalse(api.exportMemoryMarkdown().contains("泳池"))
        val cleanup = RoomCleanupRunner(database)
        while (!cleanup.advance(deletion.jobId!!)) { }
        database.close()
        database = open()
        assertEquals("项目周会", core().conversationRecords(separate.conversationId!!).single().rawText)
    }

    @Test fun responseAndTitleUseTheirRolesAndManualNameSurvivesAnInFlightTitle() = runBlocking {
        val api = core()
        val saved = api.recordTurn("在归还期限前还书", "home", "first")
        val id = saved.recordId!!
        val thread = saved.conversationId!!
        var replies = 0
        var titles = 0
        var fail = true
        connection = object : NotebookModel {
            override val model = "feedback"
            override fun ifCurrent(block: () -> Unit): Boolean { block(); return true }
            override fun complete(context: NoteContext): NoteAnswer {
                replies++
                assertEquals(ResponseStage.SENDING, api.getRecordDetail(id)!!.record.responseStage)
                assertEquals(MemoryStage.WAITING, api.getRecordDetail(id)!!.record.memoryStage)
                if (fail) throw java.io.IOException()
                return NoteAnswer("记下了借阅安排。", listOf(SuggestedTag("还书", "期限前还书"), SuggestedTag("旅游", "周末旅游")))
            }
            override fun title(note: String): String {
                titles++
                val current = api.queryConversations().single()
                assertTrue(api.renameConversation(thread, current.revision, "借阅清单", "manual").success)
                return "模型命名"
            }
        }
        assertNotNull(api.requestNoteReply(id))
        assertEquals(ResponseStage.FAILED, api.getRecord(id)!!.responseStage)
        fail = false
        assertNull(api.requestNoteReply(id))
        val result = api.getRecord(id)!!
        assertEquals(ResponseStage.RECEIVED, result.responseStage)
        assertEquals(MemoryStage.WRITTEN, result.memoryStage)
        assertEquals(listOf("还书"), result.tags.map { it.name })
        assertEquals("借阅清单", api.queryConversations().single().title)
        assertNull(api.requestNoteReply(id))
        assertEquals(2, replies)
        assertEquals(1, titles)
        val edit = api.editRecord(id, result.revision, "", "已经归还", "edit")
        assertTrue(edit.success)
        val updated = api.getRecord(id)!!
        assertNull(updated.modelReply)
        assertTrue(updated.tags.isEmpty())
        assertEquals(ResponseStage.PENDING, updated.responseStage)
        api.resumeTurn(id, saved.source!!)
        assertEquals(2, replies)
    }

    @Test fun restartAfterPublishingReplyResumesMemoryWithoutResendingText() = runBlocking {
        val api = core()
        val saved = api.recordTurn("去图书馆复习", "home", "capture")
        val id = saved.recordId!!
        val source = saved.source!!
        val storage = RoomCoreRepository(database)
        storage.write { tx ->
            val record = tx.record(id)!!
            tx.putRecord(record.copy(processing = record.processing!!.copy(response = ResponseStage.RECEIVED)))
            val candidate = RecordTag("model-library", "图书馆", "去图书馆", "test-model", sourceRef = source)
            tx.putNoteReply(id, NoteReply("留出了学习时间。", "feedback", source, "test", listOf(candidate), null, null))
            tx.advanceRevision()
        }
        assertTrue(api.getRecord(id)!!.tags.isEmpty())
        database.close()
        database = open()
        connection = object : NotebookModel {
            override val model = "feedback"
            override fun complete(context: NoteContext): NoteAnswer = error("持久化的回应应当直接复用")
            override fun title(note: String): String { assertEquals("去图书馆复习", note); return "图书馆复习计划" }
            override fun ifCurrent(block: () -> Unit): Boolean { block(); return true }
        }
        val reopened = core()
        assertNull(reopened.resumeTurn(id, source))
        val final = reopened.getRecord(id)!!
        assertEquals(MemoryStage.WRITTEN, final.memoryStage)
        assertEquals(setOf("学习", "图书馆"), final.tags.map { it.name }.toSet())
        val thread = reopened.queryConversations().single()
        assertEquals(TitleOrigin.MODEL, thread.titleOrigin)
        assertEquals("图书馆复习计划", thread.title)
    }
}
