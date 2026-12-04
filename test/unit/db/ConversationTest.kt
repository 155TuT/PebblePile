package com.pebblepile.android.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pebblepile.android.AndroidCoreApi
import com.pebblepile.android.model.*
import com.pebblepile.android.service.*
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
    private fun core(): AndroidCoreApi {
        val storage = RoomCoreRepository(database)
        return AndroidCoreApi(storage)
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
}
