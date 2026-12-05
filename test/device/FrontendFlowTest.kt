package com.pebblepile.android

import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.test.espresso.Espresso
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pebblepile.android.db.SnapshotCoreRepository
import com.pebblepile.android.model.ItemStatus
import com.pebblepile.android.service.LocalCoreApi
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class FrontendFlowTest {
    @get:Rule val ui = createEmptyComposeRule()

    private val context get() = ApplicationProvider.getApplicationContext<PebblePileApplication>()
    private val api get() = context.coreApi
    private val settingsStore get() = PebbleSettingsStore(context)

    @Before
    fun resetSettings() {
        CaptureDraftStore(context).save(CaptureDraft())
        settingsStore.save(PebbleSettings())
        api.setAutoOrganize(true)
    }

    @After
    fun restoreSettings() {
        CaptureDraftStore(context).save(CaptureDraft())
        settingsStore.save(PebbleSettings())
        api.setAutoOrganize(true)
    }

    private fun waitForText(text: String) {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitForHome() {
        ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("打开对话侧栏").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun scrollLibraryTo(key: String) {
        val list = ui.onNode(hasScrollToIndexAction())
        ui.waitUntil(10_000) {
            // The header is available while the repository loads the record and filter keys.
            try {
                list.performScrollToKey(key)
                true
            } catch (_: AssertionError) {
                false
            } catch (_: IllegalArgumentException) {
                false
            }
        }
    }

    private fun SemanticsNodeInteraction.activate() = performSemanticsAction(SemanticsActions.OnClick)

    @Test fun settingsPersistAndChangeTheVisibleTextScale() {
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            waitForHome()
            ui.onNodeWithContentDescription("设置").activate()
            waitForText("文字大小")
            ui.onNodeWithText("自动整理").assertDoesNotExist()
            ui.onNodeWithText("推断辅助").assertDoesNotExist()
            ui.onNodeWithTag("text_scale_slider").performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
            ui.waitUntil(5_000) { settingsStore.load().textScale == PebbleTextScale.EXTRA_LARGE }
            activity.recreate()
            waitForText("文字大小")
            assertTrue(settingsStore.load().textScale == PebbleTextScale.EXTRA_LARGE)
        }
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun composerGrowsToFiveLinesAndLeavesActionsAtTheBottom() {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForHome()
            val field = ui.onNode(hasSetTextAction())
            val capsule = ui.onNodeWithTag("note_composer")
            val more = ui.onNodeWithContentDescription("添加材料")
            field.performTextReplacement("首行")
            Espresso.closeSoftKeyboard()
            val first = capsule.fetchSemanticsNode().boundsInRoot
            val firstGap = first.bottom - more.fetchSemanticsNode().boundsInRoot.bottom
            field.activate()
            field.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Enter) }
            field.assertTextContains("\n", substring = true)
            ui.onNodeWithTag("welcome").assertExists()
            field.performTextReplacement("甲\n乙\n丙\n丁\n戊")
            Espresso.closeSoftKeyboard()
            val five = capsule.fetchSemanticsNode().boundsInRoot
            assertTrue(five.height > first.height)
            assertEquals(firstGap, five.bottom - more.fetchSemanticsNode().boundsInRoot.bottom, 1f)
            val send = ui.onNodeWithContentDescription("发送")
            assertEquals(more.fetchSemanticsNode().boundsInRoot.bottom, send.fetchSemanticsNode().boundsInRoot.bottom, 1f)
            field.performTextReplacement("甲\n乙\n丙\n丁\n戊\n己\n庚")
            Espresso.closeSoftKeyboard()
            assertEquals(five.height, capsule.fetchSemanticsNode().boundsInRoot.height, 1f)
            field.assertTextContains("庚", substring = true)
            val keyboard = InstrumentationRegistry.getInstrumentation()
            // Enter Android's keyboard navigation mode before setting the starting focus.
            keyboard.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
            field.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
            keyboard.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
            send.assertIsFocused()
            field.assertTextEquals("甲\n乙\n丙\n丁\n戊\n己\n庚")
        }
    }

    @Test fun savedNoteCanBeReopenedFromRecentRecords() {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForHome()
            val text = "下周二带上图书证"
            ui.onNode(hasSetTextAction()).performTextReplacement(text)
            Espresso.closeSoftKeyboard()
            ui.onNodeWithContentDescription("发送").activate()
            ui.waitUntil(10_000) { api.queryRecords().records.any { it.rawText == text } }
            val id = api.queryRecords().records.first { it.rawText == text }.id
            ui.waitUntil(10_000) { ui.onAllNodes(hasTestTag("note_$id")).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription("打开对话侧栏").activate()
            val thread = api.getRecordDetail(id)!!.record.conversationId
            ui.waitUntil(10_000) { runCatching { ui.onNodeWithTag("record_tree").performScrollToKey(thread) }.isSuccess }
            ui.onNodeWithTag("tree_conversation_$thread").activate()
            ui.waitUntil(10_000) { ui.onAllNodes(hasTestTag("note_$id")).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("记录详情").assertDoesNotExist()
            ui.onNodeWithText(text).assertExists()
        }
    }

    @Test fun unfinishedNoteSurvivesClosingAndIsClearedOnlyAfterSave() {
        val text = "周三带两本书去图书馆 " + UUID.randomUUID().toString().take(8)
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForHome()
            ui.onNode(hasSetTextAction()).performTextReplacement(text)
        }
        val requestId = CaptureDraftStore(context).load().operationId
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForHome()
            ui.onNode(hasSetTextAction() and hasText(text)).assertExists()
            org.junit.Assert.assertEquals(requestId, CaptureDraftStore(context).load().operationId)
            ui.onNodeWithContentDescription("发送").activate()
            ui.waitUntil(10_000) { CaptureDraftStore(context).load().text.isEmpty() }
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForHome()
            ui.onNode(hasSetTextAction() and hasText("")).assertExists()
            val record = api.queryRecords().records.single { it.rawText == text }
            ui.onNodeWithTag("welcome").assertExists()
            ui.onNodeWithTag("note_${record.id}").assertDoesNotExist()
            ui.onNodeWithContentDescription("打开对话侧栏").activate()
            ui.waitUntil(10_000) { runCatching { ui.onNodeWithTag("record_tree").performScrollToKey(record.conversationId) }.isSuccess }
            ui.onNodeWithTag("tree_conversation_${record.conversationId}").activate()
            waitForText(text)
        }
    }

    @Test fun returnToAppStartsAtWelcomeAndRestoresTheChosenConversationDraft() {
        val token = UUID.randomUUID().toString().take(8)
        val saved = api.recordTurn("整理展览图册 $token", "app_home_record", "foreground-$token")
        val thread = requireNotNull(saved.conversationId)
        val partial = "还要补一张手稿 $token"
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            waitForHome()
            ui.onNodeWithContentDescription("打开对话侧栏").activate()
            ui.waitUntil(10_000) { runCatching { ui.onNodeWithTag("record_tree").performScrollToKey(thread) }.isSuccess }
            ui.onNodeWithTag("tree_conversation_$thread").activate()
            ui.onNode(hasSetTextAction()).performTextReplacement(partial)
            Espresso.closeSoftKeyboard()
            activity.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            activity.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            waitForText("今天想记下什么？")
            ui.onNode(hasSetTextAction() and hasText("")).assertExists()
            ui.onNodeWithContentDescription("打开对话侧栏").activate()
            ui.waitUntil(10_000) { runCatching { ui.onNodeWithTag("record_tree").performScrollToKey(thread) }.isSuccess }
            ui.onNodeWithTag("tree_conversation_$thread").activate()
            ui.onNode(hasSetTextAction() and hasText(partial)).assertExists()
        }
    }

    @Test fun searchAndCombinedFiltersSurviveOpeningTheRecord() {
        val suffix = UUID.randomUUID().toString().take(8)
        val person = "person$suffix"
        val title = "记录本-$suffix"
        val expectedText = "@$person 今天加班，晚饭想省事一点 $suffix"
        val receipt = runBlocking {
            api.recordExperience(expectedText, "app_home_record", "library-${UUID.randomUUID()}")
        }
        val id = requireNotNull(receipt.recordId)
        val revision = requireNotNull(receipt.revision)
        runBlocking {
            api.updateRecordGoal(id, revision, title, ItemStatus.WAITING, "goal-${UUID.randomUUID()}")
            api.recordExperience("没有人物标记的另一条记录", "app_home_record", "library-${UUID.randomUUID()}")
        }

        ActivityScenario.launch(MainActivity::class.java).use {
            waitForHome()
            ui.onNodeWithContentDescription("打开对话侧栏").activate()
            ui.onNodeWithContentDescription("搜索记录").activate()
            scrollLibraryTo("library_header")
            Espresso.closeSoftKeyboard()
            ui.onNodeWithText("筛选").activate()
            scrollLibraryTo("people_filters")
            ui.onNodeWithTag("filter_person_$person").activate()
            scrollLibraryTo("status_filters")
            ui.onNodeWithTag("filter_status_WAITING").activate()
            scrollLibraryTo("tag_filters")
            ui.onNodeWithTag("filter_tag_饮食").activate()
            scrollLibraryTo("library_header")
            val search = ui.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("library_search")))
            search.performTextReplacement(person)
            search.performImeAction()
            scrollLibraryTo(id)
            ui.onNodeWithTag("library_record_$id").activate()
            ui.waitUntil(10_000) { ui.onAllNodes(hasTestTag("note_$id")).fetchSemanticsNodes().isNotEmpty() }
            Espresso.pressBack()
            scrollLibraryTo("library_header")
            waitForText("搜索")
            ui.onNode(
                hasSetTextAction() and
                    hasAnyAncestor(hasTestTag("library_search")) and
                    hasText(person)
            ).assertExists()
            scrollLibraryTo("people_filters")
            ui.onNodeWithTag("filter_person_$person").assertIsOn()
            scrollLibraryTo("status_filters")
            ui.onNodeWithTag("filter_status_WAITING").assertIsOn()
            scrollLibraryTo("tag_filters")
            ui.onNodeWithTag("filter_tag_饮食").assertIsOn()
        }
    }

    @Test fun taskCanPauseAndContinueWithoutDeletingTheRecord() {
        val text = "需要暂停整理的原话 ${UUID.randomUUID()}"
        // Hold the job in QUEUED so the manual controls can be exercised deterministically.
        val localApi = LocalCoreApi(SnapshotCoreRepository())
        val receipt = runBlocking {
            localApi.recordExperience(text, "app_home_record", "task-${UUID.randomUUID()}")
        }
        val id = requireNotNull(receipt.recordId)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    PebbleComponentTheme {
                        ScrollableRecordMemory(localApi, id)
                    }
                }
            }
            waitForText("整理任务")
            ui.onNodeWithText("暂停").performScrollTo().activate()
            waitForText("继续")
            ui.onNodeWithText("选择“继续”可恢复任务。").assertExists()
            ui.onNodeWithText("继续").performScrollTo().activate()
            waitForText("暂停")
            ui.onNodeWithText("等待开始处理。").assertExists()
            ui.onNodeWithText("取消任务").performScrollTo().activate()
            waitForText("本次任务已取消。")
            assertTrue(runBlocking { localApi.getRecord(id)?.rawText == text })
        }
    }
}
