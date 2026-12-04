package com.pebblepile.android

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pebblepile.android.service.CaptureRequest
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecordDrawerTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun dateTreeRenamesAndDeletesTheChosenNote() {
        val app = ApplicationProvider.getApplicationContext<PebblePileApplication>()
        val api = app.coreApi
        val token = UUID.randomUUID().toString().take(8)
        val date = "2099-03-07"
        val first = requireNotNull(api.recordExperience(CaptureRequest("交回展览图册 $token", "app_home_record",
            "drawing-$token", capturedAt = "${date}T12:00:00")).recordId)
        val other = requireNotNull(api.recordExperience(CaptureRequest("保存装订样张 $token", "app_home_record",
            "binding-$token", capturedAt = "${date}T11:00:00")).recordId)
        val title = "展览归档 $token"
        ActivityScenario.launch(MainActivity::class.java).use {
            ui.onNodeWithContentDescription("打开记录侧栏").performClick()
            val drawer = ui.onNodeWithTag("record_drawer")
            val width = app.resources.configuration.screenWidthDp
            val bounds = drawer.getUnclippedBoundsInRoot()
            assertEquals(width * .75f, (bounds.right - bounds.left).value, 2f)
            val tree = ui.onNodeWithTag("record_tree")
            val row = ui.onNodeWithTag("tree_record_$first")
            val dateNode = ui.onNode(hasText(date) and hasAnyAncestor(hasTestTag("record_tree")))
            ui.waitUntil(10_000) { ui.onAllNodesWithTag("tree_record_$first").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(true, row.getUnclippedBoundsInRoot().top < ui.onNodeWithTag("tree_record_$other").getUnclippedBoundsInRoot().top)
            dateNode.performClick()
            row.assertDoesNotExist()
            dateNode.performClick()
            tree.performScrollToKey(first)
            row.performTouchInput { longClick() }
            ui.onNodeWithText("改名").performClick()
            ui.onNodeWithContentDescription("名称").performTextReplacement(title)
            Espresso.closeSoftKeyboard()
            ui.onNodeWithText("保存名称").performClick()
            ui.waitUntil(10_000) { api.getRecordDetail(first)?.record?.title == title }
            row.assertTextContains(title)
            row.performSemanticsAction(SemanticsActions.OnLongClick)
            ui.onNodeWithText("删除").performClick()
            ui.onNodeWithText("取消").performClick()
            assertNotNull(api.getRecordDetail(first))
            row.performSemanticsAction(SemanticsActions.OnLongClick)
            ui.onNodeWithText("删除").performClick()
            ui.waitUntil(10_000) { ui.onAllNodes(hasText("确认删除") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("确认删除").performClick()
            ui.waitUntil(10_000) { api.getRecordDetail(first) == null }
            row.assertDoesNotExist()
            assertNotNull(api.getRecordDetail(other))
        }
    }
}
