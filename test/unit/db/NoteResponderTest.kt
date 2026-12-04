package com.pebblepile.android.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pebblepile.android.AndroidCoreApi
import com.pebblepile.android.algorithm.NoteAnswer
import com.pebblepile.android.algorithm.NoteContext
import com.pebblepile.android.algorithm.SuggestedTag
import com.pebblepile.android.model.CorrectionScope
import com.pebblepile.android.model.DeleteRequest
import com.pebblepile.android.model.DeleteTarget
import com.pebblepile.android.model.DeleteTargetType
import com.pebblepile.android.model.TagAction
import com.pebblepile.android.service.CaptureRequest
import com.pebblepile.android.service.NotebookModel
import com.pebblepile.android.service.NoteResponder
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NoteResponderTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "note-response-test"
    private fun open() = Room.databaseBuilder(context, PebbleDatabase::class.java, name).allowMainThreadQueries().build()
    private var db = open()
    private var beforeReturn: () -> Unit = {}
    private var enabled = true
    private var organize = true
    private var calls = 0
    private var input: NoteContext? = null
    private val client = object : NotebookModel {
        override val model = "test-model"
        override fun complete(context: NoteContext): NoteAnswer {
            input = context
            calls++
            beforeReturn()
            return NoteAnswer("可以提前留出十分钟。", listOf(SuggestedTag("还书", "周五还书"), SuggestedTag("海边", "周末去海边")))
        }
        override fun ifCurrent(block: () -> Unit): Boolean = enabled.also { if (it) block() }
    }
    private fun core(): AndroidCoreApi {
        val repository = RoomCoreRepository(db)
        val responder = NoteResponder(repository, { client.takeIf { enabled } }, { organize })
        return AndroidCoreApi(repository, responder = responder)
    }

    @After fun close() {
        db.close()
        context.deleteDatabase(name)
    }

    @Test fun separateResponseSurvivesRestartAndRenameThenFollowsTheEditedSource() = runBlocking {
        val api = core()
        val saved = api.recordExperience(CaptureRequest("周五还书", "app_home_record", "a"))
        val id = requireNotNull(saved.recordId)
        api.requestNoteReply(id)
        val record = api.getRecordDetail(id)!!.record
        assertEquals(saved.revision, record.revision)
        assertEquals(saved.source, record.modelReply!!.source)
        assertEquals(listOf("还书"), record.tags.map { it.name })
        assertEquals(null, api.requestNoteReply(id))
        assertEquals(1, calls)
        assertTrue(api.updateRecordTitle(id, record.revision, "图书馆", "rename").success)
        db.close()
        db = open()
        val reopened = core()
        val read = reopened.getRecordDetail(id)!!.record
        assertEquals(record.modelReply, read.modelReply)
        val tag = read.tags.single()
        val confirmed = reopened.reviseTag(id, read.revision, tag.id, TagAction.MODIFY, "归还", "confirm")
        val markdown = reopened.exportMemoryMarkdown()
        assertTrue(markdown.substringAfter("## 用户确认的标签和依据").substringBefore("## 最近笔记").contains("归还"))
        assertTrue(markdown.contains(saved.source!!.sourceId))
        assertFalse(markdown.contains("可以提前留出十分钟"))
        assertTrue(reopened.editRecord(id, confirmed.revision!!, "图书馆", "周末还书", "edit").success)
        val edited = reopened.getRecordDetail(id)!!.record
        assertNull(edited.modelReply)
        assertNull(db.noteResponseDao().forRecord(id))
        assertEquals("归还", edited.tags.single().name)
        assertEquals(saved.source, edited.tags.single().sourceRef)
        val target = DeleteTarget(DeleteTargetType.RECORD, id)
        val preview = reopened.previewDeleteMemory(target).deletePreview!!
        assertTrue(reopened.deleteMemory(DeleteRequest(target, preview.previewId, preview.baseRevision, "delete")).success)
        assertFalse(reopened.exportMemoryMarkdown().contains("还书"))
    }

    @Test fun changedInputAndRevokedConnectionRejectInFlightPublications() = runBlocking {
        val api = core()
        val saved = api.recordExperience(CaptureRequest("周五还书", "app_home_record", "b"))
        val id = saved.recordId!!
        beforeReturn = { api.editRecord(id, saved.revision!!, "", "周末还书", "edit") }
        assertNotNull(api.requestNoteReply(id))
        assertNull(db.noteResponseDao().forRecord(id))
        beforeReturn = { enabled = false }
        assertNotNull(api.requestNoteReply(id))
        assertNull(db.noteResponseDao().forRecord(id))
        assertNull(api.requestNoteReply(id))
        assertEquals(2, calls)
    }

    @Test fun previewAndDeleteWithdrawRepliesUsingAnExplicitCondition() = runBlocking {
        val api = core()
        val owner = api.recordExperience(CaptureRequest("我的出行安排", "app_home_record", "owner"))
        val ownerId = requireNotNull(owner.recordId)
        val first = api.reviseMemory(ownerId, owner.revision!!, "出行时优先步行", CorrectionScope.FUTURE, "condition", 0)
        val note = api.recordExperience(CaptureRequest("周五还书", "app_home_record", "c"))
        val id = note.recordId!!
        assertNull(api.requestNoteReply(id))
        assertEquals("出行时优先步行", input?.condition)
        assertTrue(api.exportMemoryMarkdown().contains("出行时优先步行"))
        assertTrue(api.reviseMemory(ownerId, first.revision!!, "雨天改乘地铁", CorrectionScope.FUTURE, "revise", first.libraryRevision).success)
        assertNull(api.getRecordDetail(id)!!.record.modelReply)
        organize = false
        assertNull(api.requestNoteReply(id))
        assertEquals("雨天改乘地铁", input?.condition)
        assertTrue(api.getRecordDetail(id)!!.record.tags.isEmpty())
        val target = DeleteTarget(DeleteTargetType.RECORD, ownerId)
        val preview = api.previewDeleteMemory(target).deletePreview!!
        assertTrue(id in preview.impact.affectedRecordIds)
        assertTrue(api.deleteMemory(DeleteRequest(target, preview.previewId, preview.baseRevision, "erase")).success)
        assertNull(db.noteResponseDao().forRecord(id))
        assertEquals("周五还书", api.getRecordDetail(id)!!.record.rawText)
        assertFalse(api.exportMemoryMarkdown().contains("雨天改乘地铁"))
    }
}
