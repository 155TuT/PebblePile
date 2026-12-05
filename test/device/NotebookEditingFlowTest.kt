package com.pebblepile.android

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import com.pebblepile.android.model.*
import com.pebblepile.android.algorithm.RelatedNoteIndex
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.espresso.Espresso
import com.pebblepile.android.service.CaptureRequest
import com.pebblepile.android.db.RoomStore
import com.pebblepile.android.service.LocalCoreApi
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NotebookEditingFlowTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<PebblePileApplication>()

    private fun waitFor(text: String) = ui.waitUntil(10_000) {
        ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun responseAndMemoryStagesFollowTheirSeparateReceipts() {
        val source = SourceRef("local-source", 1)
        val pending = PebbleRecord("note", "**原话**", "2026-12-03T08:00:00", "app_home_record",
            bodySource = source, processing = TurnProcessing("thread"))
        val state = mutableStateOf(pending)
        val index = lazy { RelatedNoteIndex(listOf(pending)) }
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            activity.onActivity { it.setContent {
                PebbleComponentTheme { Column { NoteTurn(app.coreApi, state.value, index, {}, { _, _ -> }, false) } }
            } }
            waitFor("回应 · 等待发送")
            ui.onNodeWithText("记忆 · 等待回应").assertExists()
            ui.runOnIdle { state.value = pending.copy(processing = TurnProcessing("thread", ResponseStage.SENDING)) }
            waitFor("回应 · 正在回应")
            ui.runOnIdle {
                state.value = pending.copy(processing = TurnProcessing("thread", ResponseStage.RECEIVED, MemoryStage.PROCESSING),
                    modelReply = NoteReply("**收到你的记录**", "示例模型", source, "test", emptyList(), null, null))
            }
            waitFor("收到你的记录")
            ui.onNode(hasText("回应 · 示例模型") and hasStateDescription("已完成")).assertExists()
            ui.onNodeWithText("记忆 · 正在整理").assertExists()
            ui.runOnIdle { state.value = state.value.copy(processing =
                TurnProcessing("thread", ResponseStage.RECEIVED, MemoryStage.FAILED, "写入失败")) }
            waitFor("重试整理")
            ui.onNodeWithText("收到你的记录").assertExists()
            ui.onNodeWithText("重试回应").assertDoesNotExist()
        }
    }

    @Test fun editRecreateCancelPreviewAndDeleteFromAnOrdinaryNote() {
        val key = UUID.randomUUID().toString()
        val original = "备用钥匙放在玄关 $key"
        val revised = "**备用钥匙🔑**\n放到了书桌抽屉 $key"
        val displayed = "备用钥匙🔑\n放到了书桌抽屉 $key"
        val intent = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_SEND)
            .setType("text/plain").putExtra(Intent.EXTRA_TEXT, original)
        val core = app.coreApi
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            waitFor("确认保存")
            ui.onNodeWithText("确认保存").performScrollTo().performClick()
            waitFor(original)
            val id = core.queryRecords().records.single { it.rawText == original }.id
            ui.onNodeWithTag("note_$id").performTouchInput { longClick() }
            ui.onNodeWithContentDescription("正文").performTextReplacement(revised)
            Espresso.closeSoftKeyboard()
            scenario.recreate()
            waitFor("保存修改")
            ui.onNodeWithContentDescription("正文").assertTextContains(revised)
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            waitFor("今天想记下什么？")
            val thread = requireNotNull(core.getRecordDetail(id)).record.conversationId
            ui.onNodeWithContentDescription("打开对话侧栏").performClick()
            ui.waitUntil(10_000) { runCatching { ui.onNodeWithTag("record_tree").performScrollToKey(thread) }.isSuccess }
            ui.onNodeWithTag("tree_conversation_$thread").performClick()
            waitFor("保存修改")
            ui.onNodeWithContentDescription("正文").assertTextContains(revised)
            ui.onNodeWithText("保存修改").performScrollTo().performClick()
            waitFor(displayed)
            ui.onNodeWithContentDescription("复制原文").performClick()
            scenario.onActivity { activity ->
                val clipboard = activity.getSystemService(android.content.ClipboardManager::class.java)
                assertEquals(revised, clipboard.primaryClip?.getItemAt(0)?.text.toString())
            }
            val saved = requireNotNull(core.getRecordDetail(id))
            assertNull(RecordEditDrafts.drafts.value[id])
            assertFalse(saved.record.isGoal)
            assertEquals(2L, saved.record.bodySource?.sourceVersion)
            ui.onNodeWithContentDescription("编辑记录").performClick()
            ui.onNodeWithContentDescription("正文").performTextReplacement("不保存")
            Espresso.closeSoftKeyboard()
            ui.onNodeWithText("取消").performScrollTo().performClick()
            assertEquals(revised, core.getRecordDetail(id)?.record?.rawText)
            assertNull(RecordEditDrafts.drafts.value[id])

            ui.openTurnSettings()
            ui.onNodeWithText("查看全部 2 个版本").performScrollTo().performClick()
            ui.onNodeWithText("原文 v1").performScrollTo().performClick()
            ui.onNode(hasText(original) and hasAnyAncestor(isDialog())).assertExists()
            ui.onNodeWithText("关闭").performScrollTo().performClick()
            ui.onNodeWithText("删除记录").performScrollTo().performClick()
            waitFor("确认删除")
            ui.onNodeWithText("取消").performClick()
            assertNotNull(core.getRecordDetail(id))
            ui.onNodeWithText("删除记录").performScrollTo().performClick()
            val confirm = ui.onNodeWithText("确认删除")
            ui.waitUntil(10_000) { ui.onAllNodes(hasText("确认删除") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            // A concurrent local save expires the displayed authorization. It takes another explicit confirmation.
            val other = LocalCoreApi(RoomStore.repository(app), autoOrganize = false)
                .recordExperience(CaptureRequest("仪器在二号柜 $key", "app_home_record", UUID.randomUUID().toString()))
            confirm.performClick()
            waitFor("重新预览")
            RecordEditDrafts.begin(saved.record)
            assertNotNull(core.getRecordDetail(id))
            ui.onNodeWithText("重新预览").performClick()
            ui.waitUntil(10_000) { ui.onAllNodes(hasText("确认删除") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            confirm.performClick()
            ui.waitUntil(10_000) { core.getRecordDetail(id) == null }
            ui.onNodeWithTag("notebook_dashboard").performScrollToNode(hasText("本地笔记"))
            ui.onNodeWithContentDescription("返回").performClick()
            assertNull(RecordEditDrafts.drafts.value[id])
            assertNotNull(core.getRecordDetail(requireNotNull(other.recordId)))
            scenario.recreate()
            ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("打开对话侧栏").fetchSemanticsNodes().isNotEmpty() }
            assertTrue(core.queryRecords().records.none { it.id == id })
        }
    }
}
