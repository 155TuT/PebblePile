package com.pebblepile.android

import android.content.Intent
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

    @Test fun editRecreateCancelPreviewAndDeleteFromAnOrdinaryNote() {
        val key = UUID.randomUUID().toString()
        val original = "备用钥匙放在玄关 $key"
        val revised = "备用钥匙🔑\n放到了书桌抽屉 $key"
        val intent = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_SEND)
            .setType("text/plain").putExtra(Intent.EXTRA_TEXT, original)
        val core = app.coreApi
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            waitFor("确认保存")
            ui.onNodeWithText("确认保存").performScrollTo().performClick()
            waitFor("编辑记录")
            val id = core.queryRecords().records.single { it.rawText == original }.id
            ui.onNodeWithText("编辑记录").performClick()
            ui.onNodeWithContentDescription("正文").performTextReplacement(revised)
            Espresso.closeSoftKeyboard()
            scenario.recreate()
            waitFor("保存修改")
            ui.onNodeWithContentDescription("正文").assertTextContains(revised)
            ui.onNodeWithContentDescription("标题（选填）").performTextReplacement("钥匙位置")
            Espresso.closeSoftKeyboard()
            ui.onNodeWithText("保存修改").performScrollTo().performClick()
            waitFor(revised)
            val saved = requireNotNull(core.getRecordDetail(id))
            assertEquals("钥匙位置", saved.record.title)
            assertFalse(saved.record.isGoal)
            assertEquals(2L, saved.record.bodySource?.sourceVersion)
            ui.onNodeWithText("编辑记录").performClick()
            ui.onNodeWithContentDescription("正文").performTextReplacement("不保存")
            Espresso.closeSoftKeyboard()
            ui.onNodeWithText("取消").performScrollTo().performClick()
            assertEquals(revised, core.getRecordDetail(id)?.record?.rawText)

            ui.onNodeWithText("删除记录").performClick()
            waitFor("确认删除")
            ui.onNodeWithText("取消").performClick()
            assertNotNull(core.getRecordDetail(id))
            ui.onNodeWithText("删除记录").performClick()
            val confirm = ui.onNodeWithText("确认删除")
            ui.waitUntil(10_000) { ui.onAllNodes(hasText("确认删除") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            // A concurrent local save expires the displayed authorization. It takes another explicit confirmation.
            val other = LocalCoreApi(RoomStore.repository(app), autoOrganize = false)
                .recordExperience(CaptureRequest("仪器在二号柜 $key", "app_home_record", UUID.randomUUID().toString()))
            confirm.performClick()
            waitFor("重新预览")
            assertNotNull(core.getRecordDetail(id))
            ui.onNodeWithText("重新预览").performClick()
            ui.waitUntil(10_000) { ui.onAllNodes(hasText("确认删除") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            confirm.performClick()
            ui.waitUntil(10_000) { core.getRecordDetail(id) == null }
            ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("打开记录侧栏").fetchSemanticsNodes().isNotEmpty() }
            assertNotNull(core.getRecordDetail(requireNotNull(other.recordId)))
            scenario.recreate()
            ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("打开记录侧栏").fetchSemanticsNodes().isNotEmpty() }
            assertTrue(core.queryRecords().records.none { it.id == id })
        }
    }
}
