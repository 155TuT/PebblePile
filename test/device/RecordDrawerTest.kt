package com.pebblepile.android

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pebblepile.android.model.captureInstant
import java.time.ZoneId
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecordDrawerTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun dateTreeRenamesAndDeletesOnlyTheSelectedConversation() {
        val app = ApplicationProvider.getApplicationContext<PebblePileApplication>()
        val api = app.coreApi
        val token = UUID.randomUUID().toString().take(8)
        val otherReceipt = api.recordTurn("保存装订样张 $token", "app_home_record", "binding-$token")
        val other = requireNotNull(otherReceipt.recordId)
        val otherThread = requireNotNull(otherReceipt.conversationId)
        val firstReceipt = api.recordTurn("交回展览图册 $token", "app_home_record", "drawing-$token")
        val first = requireNotNull(firstReceipt.recordId)
        val thread = requireNotNull(firstReceipt.conversationId)
        val second = requireNotNull(api.recordTurn("补记材料 $token", "app_home_record", "material-$token", thread).recordId)
        val updated = api.queryConversations().single { it.id == thread }.updatedAt
        val date = requireNotNull(captureInstant(updated)).atZone(ZoneId.systemDefault()).toLocalDate().toString()
        val title = "展览归档 $token"
        ActivityScenario.launch(MainActivity::class.java).use {
            ui.onNodeWithContentDescription("打开对话侧栏").performClick()
            val drawer = ui.onNodeWithTag("record_drawer")
            val width = app.resources.configuration.screenWidthDp
            val bounds = drawer.getUnclippedBoundsInRoot()
            assertEquals(width * .75f, (bounds.right - bounds.left).value, 2f)
            val tree = ui.onNodeWithTag("record_tree")
            val row = ui.onNodeWithTag("tree_conversation_$thread")
            val dateNode = ui.onNode(hasText(date) and hasAnyAncestor(hasTestTag("record_tree")))
            ui.waitUntil(10_000) { runCatching { tree.performScrollToKey("date_$date") }.isSuccess }
            val ordered = api.queryConversations().map { it.id }
            assertEquals(true, ordered.indexOf(thread) < ordered.indexOf(otherThread))
            dateNode.performClick()
            row.assertDoesNotExist()
            dateNode.performClick()
            tree.performScrollToKey(thread)
            row.performTouchInput { longClick() }
            ui.onNodeWithText("改名").performClick()
            ui.onNodeWithContentDescription("名称").performTextReplacement(title)
            Espresso.closeSoftKeyboard()
            ui.onNodeWithText("保存名称").performClick()
            ui.waitUntil(10_000) { api.queryConversations().single { it.id == thread }.title == title }
            row.assertTextContains(title)
            assertEquals("交回展览图册 $token", api.getRecordDetail(first)?.record?.rawText)
            row.performSemanticsAction(SemanticsActions.OnLongClick)
            ui.onNodeWithText("删除").performClick()
            ui.onNodeWithText("取消").performClick()
            assertNotNull(api.getRecordDetail(first))
            row.performSemanticsAction(SemanticsActions.OnLongClick)
            ui.onNodeWithText("删除").performClick()
            ui.waitUntil(10_000) { ui.onAllNodes(hasText("确认删除") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("确认删除").performClick()
            ui.waitUntil(10_000) { api.getRecordDetail(first) == null && api.getRecordDetail(second) == null }
            row.assertDoesNotExist()
            assertNotNull(api.getRecordDetail(other))
        }
    }
}
