package com.pebblepile.android.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pebblepile.android.AndroidCoreApi
import com.pebblepile.android.model.DeleteRequest
import com.pebblepile.android.model.DeleteTarget
import com.pebblepile.android.model.DeleteTargetType
import com.pebblepile.android.model.CoreTask
import com.pebblepile.android.model.TaskKind
import com.pebblepile.android.model.TaskState
import com.pebblepile.android.model.ItemStatus
import com.pebblepile.android.model.SourceRef
import com.pebblepile.android.model.TagAction
import com.pebblepile.android.service.CaptureRequest
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomNotebookTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "notebook-${UUID.randomUUID()}"
    private var db = open()
    private val api get() = AndroidCoreApi(RoomCoreRepository(db))
    private fun open() = Room.databaseBuilder(context, PebbleDatabase::class.java, name).allowMainThreadQueries().build()
    private fun reopen() { db.close(); db = open() }

    @After fun close() {
        db.close()
        context.deleteDatabase(name)
    }

    @Test fun editKeepsExactVersionsAndIndependentMaterialsThroughDeleteAndReopen() {
        val core = api.apply { setAutoOrganize(false) }
        val first = core.recordExperience(CaptureRequest("架子第二层有备用钥匙🔑", "android_share", "capture"))
        val id = requireNotNull(first.recordId)
        val original = requireNotNull(first.source)
        val appended = core.recordExperience(CaptureRequest("补充材料", "app_home_record", "append", id, first.revision))
        val base = requireNotNull(appended.revision)
        val text = "备用钥匙🔑\n现在放在书桌抽屉"
        val edit = core.editRecord(id, base, "家里", text, "edit")
        assertTrue(edit.success)
        assertEquals(SourceRef(original.sourceId, 2), edit.source)
        assertNull(edit.jobId)
        assertEquals(edit, core.editRecord(id, base, "家里", text, "edit"))
        assertTrue(core.editRecord(id, base, "覆盖", "旧草稿", "stale").conflict)
        reopen()
        val reopened = api
        val detail = requireNotNull(reopened.getRecordDetail(id))
        assertEquals(text, detail.record.rawText)
        assertEquals("家里", detail.record.title)
        assertFalse(detail.record.isGoal)
        assertEquals("android_share", detail.record.captureMethod)
        assertEquals(detail.sources.single { it.ref == original }.capturedAt, detail.record.capturedAt)
        assertEquals("架子第二层有备用钥匙🔑", detail.sources.single { it.ref == original }.text)
        assertEquals("补充材料", detail.sources.single { it.ref == appended.source }.text)
        val renamed = reopened.editRecord(id, detail.record.revision, "", text, "rename")
        assertTrue(renamed.success)
        assertNull(renamed.source)
        val target = DeleteTarget(DeleteTargetType.RECORD, id)
        val preview = requireNotNull(reopened.previewDeleteMemory(target).deletePreview)
        assertEquals(3, preview.impact.remove["source_version"])
        val deleted = reopened.deleteMemory(DeleteRequest(target, preview.previewId, preview.baseRevision, "delete"))
        assertTrue(deleted.success)
        assertNull(reopened.getRecordDetail(id))
        reopen()
        assertTrue(api.queryRecords().records.isEmpty())
        assertFalse(api.editRecord(id, requireNotNull(renamed.revision), "恢复", text, "late").success)
    }

    @Test fun validationAndWriteFailuresLeaveBothBodyAndRevisionIntact() {
        val initial = api.recordExperience(CaptureRequest("图书馆借书", "app_home_record", "seed"))
        val id = requireNotNull(initial.recordId)
        val base = requireNotNull(initial.revision)
        val before = requireNotNull(api.getRecordDetail(id))
        assertFalse(api.editRecord(id, base, "", " \n", "empty").success)
        assertFalse(api.editRecord(id, base, "", "📖".repeat(10_001), "long").success)
        val failing = AndroidCoreApi(RoomCoreRepository(db) { throw com.pebblepile.android.repository.RepositoryWriteException() })
        assertTrue(failing.editRecord(id, base, "草稿", "周五还书", "edit").retryable)
        assertEquals(before, api.getRecordDetail(id))
        assertTrue(api.editRecord(id, base, "草稿", "📖".repeat(10_000), "edit").success)
    }

    @Test fun changingTheBodyRebindsAutomaticMetadataAndPreservesTheReviewedTag() = runBlocking {
        val core = api
        val saved = core.recordExperience(CaptureRequest("@小许 加班买晚饭", "app_home_record", "capture"))
        val record = requireNotNull(core.getRecordDetail(requireNotNull(saved.recordId))).record
        val tag = record.tags.single { it.name == "饮食" }
        val reviewed = core.reviseTag(record.id, record.revision, tag.id, TagAction.MODIFY, "报销", "manual")
        val edited = core.editRecord(record.id, requireNotNull(reviewed.revision), "", "@小林 留了一张车票", "edit")
        assertTrue(edited.success)
        val result = requireNotNull(core.getRecordDetail(record.id))
        assertFalse(result.record.isGoal)
        assertEquals(listOf("小林"), result.record.people)
        assertTrue(result.record.tags.none { it.name == "加班" })
        assertEquals(tag.sourceRef, result.record.tags.single { it.name == "报销" }.sourceRef)
        val goal = core.updateRecordGoal(record.id, result.record.revision, "周五归还", ItemStatus.OPEN, "goal")
        assertTrue(goal.success)
        assertTrue(requireNotNull(core.getRecordDetail(record.id)).record.isGoal)
    }

    @Test fun upgradeRecognizesAnExplicitOpenGoalAndPreservesOrdinaryNotes() = runBlocking {
        val core = api
        val id = requireNotNull(core.recordExperience(CaptureRequest("校对稿件", "app_home_record", "goal-note")).recordId)
        val plain = requireNotNull(core.recordExperience(CaptureRequest("普通记录", "app_home_record", "plain")).recordId)
        assertTrue(core.updateRecordGoal(id, 1, "校对稿件", ItemStatus.OPEN, "goal").success)
        RoomCoreRepository(db).write { tx ->
            tx.putRecord(requireNotNull(tx.record(id)).copy(goalEnabled = null))
            tx.putTask(CoreTask("old-feedback", plain, TaskKind.APPLY_FEEDBACK, 1))
            tx.putTask(CoreTask("old-context", id, TaskKind.REBUILD_CONTEXT, 2, state = TaskState.WAITING, waitReason = "user_paused"))
        }
        db.openHelper.writableDatabase.version = 5
        db.close()
        val worker = Executors.newSingleThreadExecutor()
        try {
            worker.submit {
                val upgraded = PebbleDatabase.build(context, name)
                try {
                    val store = AndroidCoreApi(RoomCoreRepository(upgraded))
                    assertTrue(requireNotNull(store.getRecordDetail(id)).record.isGoal)
                    assertFalse(requireNotNull(store.getRecordDetail(plain)).record.isGoal)
                    for (taskId in listOf("old-feedback", "old-context")) {
                        val task = requireNotNull(store.getTask(taskId))
                        assertEquals(TaskState.CANCELLED, task.state)
                        assertTrue(task.allowedActions.isEmpty())
                    }
                } finally { upgraded.close() }
            }.get()
        } finally { worker.shutdownNow() }
        db = open()
    }
}
