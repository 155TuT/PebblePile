package com.pebblepile.android

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pebblepile.android.db.DemoLibraryStore
import com.pebblepile.android.db.PebbleDatabase
import com.pebblepile.android.db.RoomCoreRepository
import com.pebblepile.android.model.CapturedSource
import com.pebblepile.android.model.ClaimEvidence
import com.pebblepile.android.model.NoteReply
import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.model.ProfileClaim
import com.pebblepile.android.model.RecordTag
import com.pebblepile.android.model.SourceRef
import com.pebblepile.android.model.TagReviewState
import com.pebblepile.android.repository.CoreRepository
import com.pebblepile.android.service.LocalCoreApi
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ProfileReviewFlowTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val api get() = ApplicationProvider.getApplicationContext<PebblePileApplication>().coreApi

    private val earlier = PebbleRecord("kiln", "分窑时我在托盘边放了色卡。之后把釉料盒收起来了。", "2026-04-01", "笔记",
        bodySource = SourceRef("kiln-note", 1))
    private val current = PebbleRecord("tray", "装托盘前我先把色卡摆在台面。收尾时擦了桌面。", "2026-04-06", "笔记",
        bodySource = SourceRef("tray-note", 2))
    private val claim = ProfileClaim("手工·色卡", "装盘时", "prefer", "hypothesis",
        mechanism = "色卡可能帮你在装盘前核对釉色。",
        alternative = "也可能是工作室要求把色卡摆在台面。",
        historyEvidence = listOf(ClaimEvidence(earlier.bodySource!!, "我在托盘边放了色卡")))
    private val candidate = RecordTag("glaze-claim", "装盘时可能习惯用色卡核色", "我先把色卡摆在台面",
        "fixture", reviewState = TagReviewState.NEEDS_REVIEW, sourceRef = current.bodySource, profile = claim)

    private fun seed(repository: CoreRepository, separateReply: Boolean) {
        repository.write { writer ->
            for (record in listOf(earlier, current)) {
                writer.putRecord(if (record == current && !separateReply) record.copy(tags = listOf(candidate)) else record)
                writer.putSource(CapturedSource(record.bodySource!!, record.id, record.rawText,
                    record.captureMethod, record.capturedAt))
            }
            if (separateReply) writer.putNoteReply(current.id, NoteReply("已记录", "fixture", current.bodySource!!,
                "fixture", listOf(candidate), null, null, listOf(earlier.bodySource!!)))
            writer.advanceRevision()
        }
    }

    private fun tap(label: String) {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(label).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
    }

    @Test fun oldAndNewProfileFieldsSurviveDemoSnapshotReload() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "profile-snapshot-${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            fun reopen() = DemoLibraryStore(prefs).repository()
            seed(reopen(), separateReply = false)
            assertEquals(claim, reopen().read { it.record(current.id)!!.tags.single().profile })
            assertEquals(2, LocalCoreApi(reopen()).queryNotebookData().sourceVersionCount)
            val records = JSONArray(prefs.getString("records", null)!!)
            val row = (0 until records.length()).map(records::getJSONObject).single { it.getString("id") == current.id }
            val oldProfile = row.getJSONArray("tags").getJSONObject(0).getJSONObject("profile")
            for (field in listOf("mechanism", "alternative", "historyEvidence")) oldProfile.remove(field)
            assertTrue(prefs.edit().putString("records", records.toString()).commit())
            assertEquals(claim.copy(mechanism = null, alternative = null, historyEvidence = null),
                reopen().read { it.record(current.id)!!.tags.single().profile })
        } finally {
            context.deleteSharedPreferences(name)
        }
    }

    @Test fun readBothOriginalsConfirmThenReplaceCrossNoteJudgmentAfterRoomReopen() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "cross-note-review-${UUID.randomUUID()}.db"
        fun reopen() = RoomCoreRepository(PebbleDatabase.build(context, name))
        val writer = reopen()
        try { seed(writer, separateReply = true) } finally { writer.close() }
        val repo = reopen()
        try {
            val local = LocalCoreApi(repo)
            assertEquals(2, local.getRecordDetail(current.id)!!.sources.size)
            assertEquals(2, local.queryNotebookData().sourceVersionCount)
            fun savedTag() = local.getRecordDetail(current.id)!!.record.tags.single()
            assertEquals(claim, savedTag().profile)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity {
                    it.setContent { PebbleComponentTheme { ScrollableRecordMemory(local, current.id) } }
                }
                fun openTag() {
                    ui.waitUntil(10_000) {
                        ui.onAllNodesWithText("核实画像判断").fetchSemanticsNodes().isEmpty() &&
                            ui.onAllNodesWithTag("record_tag_${candidate.id}").fetchSemanticsNodes().isNotEmpty()
                    }
                    ui.onNodeWithTag("record_tag_${candidate.id}").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
                }
                openTag()
                for ((link, note) in listOf("查看本条原文" to current, "查看较早原文" to earlier)) {
                    tap(link)
                    ui.onNodeWithText(note.rawText).performScrollTo().assertIsDisplayed()
                    tap("返回判断依据")
                }
                val inReviewSheet = hasAnyAncestor(isDialog())
                ui.onNode(hasText(claim.mechanism!!) and inReviewSheet).assertExists()
                ui.onNode(hasText(claim.alternative!!) and inReviewSheet).assertExists()
                tap("确认")
                ui.waitUntil(10_000) { savedTag().reviewState == TagReviewState.CONFIRMED }
                assertEquals(claim, savedTag().profile)
                openTag()
                tap("修改")
                ui.onNodeWithContentDescription("对我的判断").performTextReplacement("按工位要求摆放色卡")
                Espresso.closeSoftKeyboard()
                tap("保存并确认")
                ui.waitUntil(10_000) { savedTag().name == "按工位要求摆放色卡" }
                openTag()
                ui.waitUntil(10_000) { ui.onAllNodesWithText("查看本条原文").fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText("查看较早原文").assertDoesNotExist()
                ui.onNodeWithText(claim.mechanism!!).assertDoesNotExist()
                ui.onNodeWithText(claim.alternative!!).assertDoesNotExist()
            }
        } finally {
            repo.close()
        }
        val finalRead = reopen()
        try {
            val manual = finalRead.read { it.record(current.id)!!.tags.single() }
            assertEquals(TagReviewState.CONFIRMED, manual.reviewState)
            assertEquals(ProfileClaim(claim.dimension, claim.scope, claim.direction, "explicit"), manual.profile)
        } finally {
            finalRead.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun reviewEditExcludeRestoreAndAddAClaimFromAnOrdinaryTurn() {
        val raw = "我喜欢先看结论。工作室样本 ${UUID.randomUUID()}"
        ActivityScenario.launch(MainActivity::class.java).use {
            ui.waitUntil(10_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            ui.onNode(hasSetTextAction()).performTextReplacement(raw)
            Espresso.closeSoftKeyboard()
            ui.onNodeWithContentDescription("发送").performClick()
            ui.waitUntil(20_000) {
                api.queryRecords().records.any { record -> record.rawText == raw && record.tags.any { t -> t.profile != null } }
            }
            val record = api.queryRecords().records.single { it.rawText == raw }
            val original = record.tags.first { tag -> tag.profile != null }
            fun currentTag() = api.getRecordDetail(record.id)!!.record.tags.single { tag -> tag.id == original.id }
            fun openTag() {
                ui.waitUntil(10_000) {
                    ui.onAllNodesWithText("核实画像判断").fetchSemanticsNodes().isEmpty() &&
                        ui.onAllNodesWithTag("record_tag_${original.id}").fetchSemanticsNodes().isNotEmpty()
                }
                ui.onNodeWithTag("record_tag_${original.id}").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            }
            ui.openTurnSettings("核对标签")
            openTag()
            tap("确认")
            ui.waitUntil(10_000) { currentTag().reviewState == TagReviewState.CONFIRMED }
            openTag()
            tap("修改")
            ui.onNodeWithContentDescription("适用条件").performTextReplacement("周一汇报")
            Espresso.closeSoftKeyboard()
            tap("保存并确认")
            ui.waitUntil(10_000) { currentTag().profile?.scope == "周一汇报" }
            openTag()
            tap("重新核对")
            ui.waitUntil(10_000) { currentTag().reviewState == TagReviewState.NEEDS_REVIEW }
            openTag()
            tap("排除")
            ui.waitUntil(10_000) { currentTag().excluded }
            openTag()
            tap("恢复")
            ui.waitUntil(10_000) { !currentTag().excluded }
            tap("补充画像判断")
            ui.onNodeWithContentDescription("对我的判断").performTextReplacement("喜欢看简报")
            ui.onNodeWithContentDescription("画像维度").performTextReplacement("沟通·简报")
            ui.onNodeWithContentDescription("依据原话").performTextReplacement("没有写下的话")
            ui.onNodeWithText("保存并确认").assertIsNotEnabled()
            ui.onNodeWithContentDescription("依据原话").performTextReplacement("我喜欢先看结论")
            Espresso.closeSoftKeyboard()
            tap("保存并确认")
            ui.waitUntil(10_000) { api.getRecordDetail(record.id)!!.record.tags.any { tag -> tag.name == "喜欢看简报" } }
            val saved = api.getRecordDetail(record.id)!!.record.tags.single { tag -> tag.name == "喜欢看简报" }
            assertEquals(record.bodySource, saved.sourceRef)
            assertEquals("沟通·简报", saved.profile?.dimension)
            assertEquals(TagReviewState.CONFIRMED, saved.reviewState)
            ui.onNodeWithContentDescription("返回").performClick()
            ui.onNodeWithContentDescription("设置").performClick()
            tap("记忆与偏好")
            ui.waitUntil(10_000) {
                runCatching { ui.onNodeWithTag("notebook_dashboard").performScrollToNode(hasText("喜欢看简报")) }.isSuccess
            }
            ui.onNodeWithText("喜欢看简报").performScrollTo().assertIsDisplayed()
            tap("我喜欢先看结论")
            ui.waitUntil(10_000) { ui.onAllNodesWithTag("note_${record.id}").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription("设置").performClick()
            tap("API 接入")
            ui.onNodeWithContentDescription("回应模型").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("发送范围").assertDoesNotExist()
        }
    }
}
