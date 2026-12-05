package com.pebblepile.android.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.pebblepile.android.AndroidCoreApi
import com.pebblepile.android.ModelConnectionStore
import com.pebblepile.android.model.ApiReceipt
import com.pebblepile.android.algorithm.NoteAnswer
import com.pebblepile.android.algorithm.NoteContext
import com.pebblepile.android.algorithm.SuggestedTag
import com.pebblepile.android.model.ClaimEvidence
import com.pebblepile.android.model.ProfileClaim
import com.pebblepile.android.model.DeleteRequest
import com.pebblepile.android.model.DeleteTarget
import com.pebblepile.android.model.DeleteTargetType
import com.pebblepile.android.model.TagAction
import com.pebblepile.android.model.TagReviewState
import com.pebblepile.android.service.NoteResponder
import com.pebblepile.android.service.NotebookModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProfileTurnContractTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database = Room.inMemoryDatabaseBuilder(context, PebbleDatabase::class.java).allowMainThreadQueries().build()
    private val repository = RoomCoreRepository(database)
    private var titleInput: String? = null
    private var answer = NoteAnswer("收到。")
    private var whileWaiting: () -> Unit = {}
    private lateinit var sent: NoteContext
    private val model = object : NotebookModel {
        override val model = "test"
        override val includeHistory = true
        override val includeTentative = true
        override fun title(note: String): String {
            titleInput = note
            return "练习记录"
        }
        override fun complete(context: NoteContext): NoteAnswer {
            sent = context
            whileWaiting()
            return answer
        }
        override fun ifCurrent(block: () -> Unit): Boolean { block(); return true }
    }
    private val api = AndroidCoreApi(repository, responder = NoteResponder(repository, { model }))
    @After fun close() = database.close()

    private val olderText = "我先拿边角料压了一遍纹路，才敢处理成品。"
    private val currentText = "我先拿废布试了一次针距，接下来就放心了。"
    private val reason = "第一次处理难以返工的材料时，可能想先低成本验证结果。"

    private suspend fun writeLinkedProposal(): Pair<ApiReceipt, ApiReceipt> {
        val first = api.recordTurn(olderText, "app_home_record", "older")
        val second = api.recordTurn(currentText, "app_home_record", "current", first.conversationId)
        val claim = ProfileClaim("动手前检验", "难以返工时", "prefer", "hypothesis", reason,
            "也可能单纯想看看材料颜色。", listOf(ClaimEvidence(first.source!!, olderText)))
        answer = NoteAnswer("上次压纹和这次试针距，都给你留了一次可撤回的尝试。", listOf(
            SuggestedTag("可能倾向先在可舍弃的材料上验证", currentText, claim)))
        assertNull(api.requestNoteReply(second.recordId!!))
        answer = NoteAnswer("收到。")
        val detail = api.getRecordDetail(second.recordId!!)!!
        val stored = detail.record.tags.single { it.profile?.mechanism == reason }
        assertEquals(first.source, stored.profile!!.historyEvidence!!.single().source)
        assertTrue(detail.sources.any { it.ref == first.source && it.text == olderText })
        return first to second
    }

    @Test fun oldScopePreferencesRetireWithoutChangingTheConnectionOrDestination() {
        val prefs = context.getSharedPreferences("pebblepile_model", Context.MODE_PRIVATE)
        for ((history, tentative) in listOf(false to false, true to false, true to true)) {
            prefs.edit().putBoolean("enabled", true).putBoolean("profile_context_v1", history)
                .putBoolean("tentative_context_v1", tentative).putString("endpoint", "https://example.invalid")
                .putString("model", "fixture").commit()
            val store = ModelConnectionStore(context)
            val session = requireNotNull(store.session())
            assertEquals("fixture", session.model)
            assertTrue(session.includeHistory && session.includeTentative)
            assertFalse(prefs.contains("profile_context_v1"))
            assertFalse(prefs.contains("tentative_context_v1"))
            store.disconnect()
            assertNull(store.session())
        }
        prefs.edit().putBoolean("enabled", false).putBoolean("profile_context_v1", true)
            .putString("endpoint", "https://example.invalid").putString("model", "fixture").commit()
        assertNull(ModelConnectionStore(context).session())
    }

    @Test fun rawAndReplyShareARecordAndTheNextTurnReceivesTheTentativeLink() = runBlocking {
        val (first, second) = writeLinkedProposal()
        val transfer = "第一次给纸雕上色，这一步很难返工。"
        val third = api.recordTurn(transfer, "app_home_record", "third", first.conversationId)
        assertNull(api.requestNoteReply(third.recordId!!))
        val signal = sent.tentative.single { it.mechanism == reason }
        assertEquals(setOf(first.source, second.source), signal.evidence.map { it.source }.toSet())
        assertFalse(sent.profile.any { it.mechanism == reason })
        assertEquals(listOf(olderText, currentText), sent.history.map { it.text })
        assertEquals(3, api.queryRecords().records.size)
    }

    @Test fun editingOrUnlinkingEarlierEvidenceRetractsTheReviewedInference() = runBlocking {
        val (first, second) = writeLinkedProposal()
        val oldSource = first.source!!
        val linked = api.getRecordDetail(second.recordId!!)!!.record
        val tag = linked.tags.single { it.profile?.mechanism == reason }
        val confirmed = api.reviseTag(linked.id, linked.revision, tag.id, TagAction.CONFIRM, null, "yes")
        assertTrue(confirmed.success)
        val unlinked = api.removeSourceReference(linked.id, confirmed.revision!!, oldSource, "unlink")
        assertTrue(unlinked.success)
        val restored = api.getRecordDetail(linked.id)!!
        assertNull(restored.record.modelReply)
        assertFalse(restored.record.tags.any { it.profile?.mechanism == reason })
        assertEquals(olderText, api.getRecordDetail(first.recordId!!)!!.record.rawText)
        assertNull(api.requestNoteReply(linked.id))
        assertFalse(sent.history.any { it.source == oldSource })

        val newRecord = api.recordTurn(currentText, "app_home_record", "again", first.conversationId)
        answer = NoteAnswer("先小范围试。", listOf(SuggestedTag(tag.name, currentText, tag.profile)))
        assertNull(api.requestNoteReply(newRecord.recordId!!))
        val newer = api.getRecordDetail(newRecord.recordId!!)!!.record
        val tag2 = newer.tags.single { it.profile?.mechanism == reason }
        assertTrue(api.reviseTag(newer.id, newer.revision, tag2.id, TagAction.CONFIRM, null, "again-yes").success)
        val owner = api.getRecordDetail(first.recordId!!)!!.record
        assertTrue(api.editRecord(owner.id, owner.revision, "", "原来只是别人的演示。", "edit-history").success)
        val afterEdit = api.getRecordDetail(newer.id)!!.record
        assertNull(afterEdit.modelReply)
        assertFalse(afterEdit.tags.any { it.profile?.historyEvidence.orEmpty().any { e -> e.source == oldSource } })
        assertEquals(currentText, afterEdit.rawText)
    }

    @Test fun deletingOldMaterialRetractsTheLinkedJudgmentAndPreservesTheLaterRawNote() = runBlocking {
        val (first, second) = writeLinkedProposal()
        val linked = api.getRecordDetail(second.recordId!!)!!.record
        val tag = linked.tags.single { it.profile?.mechanism == reason }
        assertTrue(api.reviseTag(linked.id, linked.revision, tag.id, TagAction.CONFIRM, null, "confirmed-before-delete").success)
        val target = DeleteTarget(DeleteTargetType.RECORD, first.recordId!!)
        val preview = api.previewDeleteMemory(target).deletePreview!!
        assertTrue(linked.id in preview.impact.affectedRecordIds)
        assertTrue(api.deleteMemory(DeleteRequest(target, preview.previewId, preview.baseRevision, "remove-old")).success)
        val remaining = api.getRecordDetail(linked.id)!!
        assertEquals(currentText, remaining.record.rawText)
        assertNull(remaining.record.modelReply)
        assertTrue(remaining.sources.none { it.ref == first.source })
        assertTrue(remaining.record.tags.none { it.id == tag.id })
        assertFalse(api.exportMemoryMarkdown().contains(reason))
    }

    @Test fun manualClaimIsBoundToCurrentQuoteAndSurvivesReadThenIsWithdrawnFromNextInput() = runBlocking {
        val first = api.recordTurn("复习时，我把提醒全关了。", "app_home_record", "one")
        val id = first.recordId!!
        val source = first.source!!
        assertNull(api.requestNoteReply(id))
        suspend fun save(quote: String, op: String) = api.saveProfileTag(id, source, null, "复习时喜欢减少打扰",
            quote, "学习环境", "复习", "prefer", first.revision!!, op)
        assertFalse(save("不存在的原话", "bad").success)
        val saved = save("把提醒全关了", "manual")
        assertTrue(saved.success)
        assertEquals(saved, save("把提醒全关了", "manual"))
        val reviewed = api.getRecordDetail(id)!!.record.tags.single { it.userReviewed }
        assertEquals(TagReviewState.CONFIRMED, reviewed.reviewState)
        assertEquals("学习环境", reviewed.profile!!.dimension)
        val second = api.recordTurn("明天又要复习。", "app_home_record", "two")
        assertNull(api.requestNoteReply(second.recordId!!))
        assertTrue(source in sent.usedSources)
        assertTrue("复习时喜欢减少打扰" in sent.toString())
        assertTrue(api.reviseTag(id, saved.revision!!, reviewed.id, TagAction.EXCLUDE, null, "exclude").success)
        assertNull(api.getRecordDetail(second.recordId!!)!!.record.modelReply)
        assertNull(api.requestNoteReply(second.recordId!!))
        assertFalse("复习时喜欢减少打扰" in sent.toString())
    }

    @Test fun editDuringCallAndDeletionAfterPublicationRevokeReadersButKeepTheirOwnNotes() = runBlocking {
        val a = api.recordTurn("我把自己的学习材料放在窗边。", "app_home_record", "a")
        val b = api.recordTurn("想延续上次的安排。", "app_home_record", "b")
        whileWaiting = {
            assertTrue(api.editRecord(a.recordId!!, a.revision!!, "", "现在材料在桌上。", "edit").success)
        }
        assertNotNull(api.requestNoteReply(b.recordId!!))
        assertNull(api.getRecordDetail(b.recordId!!)!!.record.modelReply)
        whileWaiting = {}
        assertNull(api.requestNoteReply(b.recordId!!))
        val current = api.getRecordDetail(a.recordId!!)!!.record.bodySource!!
        assertTrue(current in sent.usedSources)
        val target = DeleteTarget(DeleteTargetType.RECORD, a.recordId!!)
        val preview = api.previewDeleteMemory(target).deletePreview!!
        assertTrue(b.recordId in preview.impact.affectedRecordIds)
        assertTrue(api.deleteMemory(DeleteRequest(target, preview.previewId, preview.baseRevision, "delete")).success)
        val remaining = api.getRecordDetail(b.recordId!!)!!.record
        assertEquals("想延续上次的安排。", remaining.rawText)
        assertNull(remaining.modelReply)
        assertNull(api.requestNoteReply(b.recordId!!))
        assertTrue(sent.usedSources.isEmpty())
    }

    @Test fun retryUsesOnlyEarlierPersonalSources() = runBlocking {
        val past = api.recordTurn("过去的记录。", "app_home_record", "past")
        val shared = api.recordTurn("转载的一段材料。", "android_share", "share")
        val now = api.recordTurn("目前的问题。", "app_home_record", "now")
        val future = api.recordTurn("之后才写的事。", "app_home_record", "future")
        assertNull(api.requestNoteReply(now.recordId!!))
        assertEquals(listOf(past.source), sent.usedSources)
        assertNull(api.requestNoteReply(shared.recordId!!))
        assertTrue(past.source in sent.usedSources)
        assertFalse(now.source in sent.usedSources)
        assertFalse(future.source in sent.usedSources)
        assertNull(api.requestNoteReply(future.recordId!!))
        assertFalse(shared.source in sent.usedSources)
    }

    @Test fun feedbackReadsTheFullNoteAndNamingUsesOnlyItsBoundedExcerpt() = runBlocking {
        val raw = "前".repeat(3500) + "只在中间" + "后".repeat(3500)
        val long = api.recordTurn(raw, "app_home_record", "long")
        assertNull(api.requestNoteReply(long.recordId!!))
        assertEquals(raw, sent.note)
        val nameMaterial = requireNotNull(titleInput)
        assertTrue(nameMaterial.startsWith("前".repeat(3072)))
        assertTrue(nameMaterial.endsWith("后".repeat(1000)))
        assertFalse("只在中间" in nameMaterial)
    }

    @Test fun networkFailureStillSavesLocalEvidence() = runBlocking {
        whileWaiting = { throw java.io.IOException("offline fixture") }
        val preference = api.recordTurn("我希望先看结论。", "app_home_record", "preference")
        assertNotNull(api.requestNoteReply(preference.recordId!!))
        val local = api.getRecordDetail(preference.recordId!!)!!.record
        assertNull(local.modelReply)
        assertTrue(local.tags.any { it.profile != null && it.sourceQuote.contains("先看结论") })
    }
}
