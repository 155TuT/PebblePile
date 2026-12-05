package com.pebblepile.android

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pebblepile.android.db.SnapshotCoreRepository
import com.pebblepile.android.service.LocalCoreApi
import com.pebblepile.android.service.NoteResponder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ConnectionSettingsFlowTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<PebblePileApplication>()

    private fun waitText(text: String) {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun openApi() {
        ui.onNodeWithContentDescription("设置").performClick()
        ui.onNodeWithText("API 接入").performScrollTo().performClick()
    }

    @Test fun matchingNotesOpenTheEarlierSourceFromTheCurrentTurn() {
        var timestamp = "2026-12-01T10:00"
        val repository = SnapshotCoreRepository()
        val api = LocalCoreApi(repository, clock = { timestamp })
        val responder = NoteResponder(repository, { null })
        fun note(text: String, conversation: String? = null) = requireNotNull(
            api.recordTurn(text, "app_home_record", UUID.randomUUID().toString(), conversation).recordId)
        val older = note("和 @小林 复习数学")
        val conversation = api.queryConversations().single().id
        timestamp = "2026-12-02T10:00"
        val newer = note("和 @小林 复习电路", conversation)
        runBlocking {
            responder.respond(older)
            responder.respond(newer)
        }
        var opened: String? = null
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            activity.onActivity {
                it.setContent {
                    PebbleComponentTheme {
                        HomeEntryScreen(api, CaptureDraft(), {}, { opened = it }, { _, _ -> }, { _, _ -> }, conversation)
                    }
                }
            }
            val tag = "related_${newer}_${older}"
            val memory = "memory_${newer}"
            ui.waitUntil(10_000) { ui.onAllNodesWithTag(memory).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithTag(memory).performScrollTo().performClick()
            ui.onNodeWithText("相关笔记").performClick()
            ui.waitUntil(10_000) { ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithTag(tag).performScrollTo().performClick()
            ui.runOnIdle { assertEquals(older, opened) }
        }
    }

    @Test fun fontSliderFollowsTheAppearanceLayoutAndAboutShowsProjectAndLicenses() {
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            activity.onActivity {
                it.setContent {
                    PebbleComponentTheme {
                        var settings by remember { mutableStateOf(PebbleSettings()) }
                        SettingsHomeScreen(settings, { settings = it }, {}, {}, {}, {}, {})
                    }
                }
            }
            val slider = ui.onNodeWithTag("text_scale_slider")
            slider.performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
            slider.assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "特大"))
            val label = ui.onNodeWithText("文字大小").fetchSemanticsNode().boundsInRoot
            val track = ui.onNodeWithTag("text_scale_slider_track", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val modeLabel = ui.onNodeWithText("颜色模式").fetchSemanticsNode().boundsInRoot
            val modeTrack = ui.onNodeWithTag("color_mode_track", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertEquals("两条轨道的左端", modeTrack.left, track.left, 1f)
            assertEquals("两条轨道的右端", modeTrack.right, track.right, 1f)
            if (modeLabel.bottom <= modeTrack.top) {
                assertTrue("窄屏滑杆排在标题下方", label.bottom <= track.top)
            } else {
                assertTrue("同一行的滑杆排在标题右侧", label.right <= track.left &&
                    label.top < track.bottom && track.top < label.bottom)
            }
            ui.onNodeWithText("自动整理").assertDoesNotExist()
            ui.onNodeWithText("推断辅助").assertDoesNotExist()
            ui.onNodeWithText("https://github.com/155TuT/PebblePile").performScrollTo().assertHasClickAction()
            ui.onNodeWithText("SIL OFL 1.1", substring = true).performScrollTo().assertIsDisplayed()
        }
    }

    @Test fun savingCompleteCredentialsConnectsAndRemovingThemReturnsToLocalNotes() {
        val store = ModelConnectionStore(app)
        store.disconnect()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                openApi()
                ui.onNodeWithText("保存接入设置").assertIsNotEnabled()
                ui.onNodeWithText("DeepSeek").performScrollTo().performClick()
                ui.onNodeWithText("自定义供应商").performClick()
                ui.onNodeWithContentDescription("API 地址").performTextReplacement("https://example.invalid/v1")
                ui.onNodeWithContentDescription("回应模型").performScrollTo().performTextReplacement("test-notebook")
                ui.onNodeWithContentDescription("标题模型").performScrollTo().performTextReplacement("test-titles")
                ui.onNodeWithContentDescription("API 密钥（选填）").performScrollTo().performTextReplacement("synthetic-device-key")
                assertFalse(store.responseEnabled())
                ui.onNodeWithText("保存接入设置").performScrollTo().performClick()
                waitText("接入设置已保存")
                assertTrue(store.read().enabled)
                assertEquals("test-titles", store.read().titleModel)
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                openApi()
                ui.onNodeWithContentDescription("回应模型").assertTextContains("test-notebook")
                ui.onNodeWithContentDescription("标题模型").assertTextContains("test-titles")
                ui.onNodeWithText("移除接入").performScrollTo().performClick()
                ui.onNodeWithText("移除").performClick()
                waitText("已移除接入")
                assertFalse(store.read().enabled)
                assertFalse(store.read().hasKey)
            }
        } finally {
            store.disconnect()
        }
    }

    @Test fun connectorWritesThePreviewToTheChosenDestinationAndRefusesAChangedSnapshot() {
        val text = "周五复习第六章 ${UUID.randomUUID()}"
        val api = LocalCoreApi(SnapshotCoreRepository())
        val receipt = runBlocking { api.recordExperience(text, "app_home_record", UUID.randomUUID().toString()) }
        assertTrue(receipt.success)
        val document = api.exportMemoryMarkdown()
        assertTrue(document.contains(text))
        val file = File.createTempFile("agent-memory-", ".md", app.cacheDir)
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                                             input: I, options: ActivityOptionsCompat?) {
                    assertTrue(contract is ActivityResultContracts.CreateDocument)
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
                }
            }
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity {
                    it.setContent {
                        CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                            PebbleComponentTheme { ConnectorSettingsScreen(api) }
                        }
                    }
                }
                ui.waitUntil(10_000) { ui.onAllNodesWithTag("memory_preview").fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText("最近笔记的原文摘录").performScrollTo().performClick()
                ui.onNodeWithTag("memory_markdown").assertTextContains(text, substring = true)
                ui.onNodeWithText("导出 Markdown").performScrollTo().performClick()
                waitText("文档已导出")
                assertEquals(document, file.readText())
                assertThrows(IllegalArgumentException::class.java) {
                    writeReviewedMemory(app.contentResolver, Uri.fromFile(file), "changed", markdownDigest(document))
                }
                assertEquals(document, file.readText())
            }
        } finally {
            file.delete()
        }
    }
}
