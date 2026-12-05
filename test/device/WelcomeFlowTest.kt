package com.pebblepile.android

import android.content.ContentValues
import android.content.Context
import android.content.pm.PermissionInfo
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class WelcomeFlowTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<PebblePileApplication>()

    @Test fun shortDraftViewportKeepsTheFirstSuggestionVisible() {
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            activity.onActivity { host -> host.setContent {
                PebbleComponentTheme {
                    Box(Modifier.fillMaxSize()) {
                        WelcomeSuggestions(app.coreApi, {}, Modifier.height(120.dp), rotate = false)
                    }
                }
            } }
            val cards = hasTestTagPrefix("welcome_event_")
            ui.waitUntil(10_000) { ui.onAllNodes(cards).fetchSemanticsNodes().size == 2 }
            ui.onAllNodes(cards)[0].assertIsDisplayed()
            val first = ui.onAllNodes(cards)[0].getUnclippedBoundsInRoot()
            val viewport = ui.onNodeWithTag("welcome").getUnclippedBoundsInRoot()
            assertTrue(first.top >= viewport.top && first.bottom <= viewport.bottom)
            ui.onNodeWithText("今天想记下什么？").assertDoesNotExist()
            ui.onAllNodes(cards)[1].performScrollTo().assertIsDisplayed()
        }
    }

    @Test fun setupClosesAndKeepsChoicesWhilePromptOpensAnEditableDraft() {
        val prefs = app.getSharedPreferences("pebble_welcome", Context.MODE_PRIVATE)
        val previous = prefs.all
        val drafts = CaptureDraftStore(app)
        val originalDraft = drafts.load()
        try {
            check(prefs.edit().clear().putBoolean("guide_finished", false).putString("data_mode", "LOCAL_ONLY").commit())
            drafts.save(CaptureDraft())
            ActivityScenario.launch(MainActivity::class.java).use {
                ui.onNodeWithTag("setup_guide").assertExists()
                ui.onNodeWithText("接入模型").assertDoesNotExist()
                ui.onNodeWithText("跳过").performClick()
                ui.onNodeWithText("接入模型").assertExists()
                ui.onNodeWithText("保存并完成").assertExists()
                androidx.test.espresso.Espresso.pressBack()
                ui.onNodeWithText("你想用叠石做什么？").assertExists()
                ui.onNodeWithText("回顾与复盘").performScrollTo().performClick()
                ui.onNodeWithText("下一步").performClick()
                ui.onNodeWithContentDescription("上一步").performClick()
                ui.onNodeWithText("回顾与复盘").assertIsSelected()
                ui.onNodeWithText("下一步").performClick()
                ui.onNodeWithText("接入模型").assertExists()
                ui.onNodeWithContentDescription("关闭配置帮助").performClick()
                ui.onNodeWithTag("welcome").assertExists()
                ui.onNodeWithContentDescription("设置").performClick()
                ui.onNodeWithText("配置向导").performScrollTo().performClick()
                ui.onNodeWithText("回顾与复盘").assertIsSelected()
                ui.onNodeWithText("跳过").performClick()
                ui.onNodeWithText("跳过").performClick()
                ui.onNodeWithTag("setup_guide").assertDoesNotExist()
                ui.onNodeWithText("配置向导").assertExists()
            }
            assertEquals(WelcomeSettings(true, UsePurpose.REFLECT), WelcomeSettingsStore(app).read())
            ActivityScenario.launch(MainActivity::class.java).use {
                val cards = hasTestTagPrefix("welcome_event_")
                ui.waitUntil(10_000) { ui.onAllNodes(cards).fetchSemanticsNodes().isNotEmpty() }
                val count = app.coreApi.queryRecords().records.size
                ui.onAllNodes(cards)[0].performClick()
                val draft = drafts.load().text
                assertTrue(draft.isNotBlank())
                val composer = ui.onNodeWithContentDescription("记录原话")
                composer.assertIsFocused().assertTextContains(draft)
                composer.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(draft.length)))
                ui.onAllNodes(cards).assertCountEquals(2)
                composer.performTextInput("我想补一句")
                composer.assertTextContains(draft + "我想补一句")
                ui.onAllNodes(cards)[0].performClick()
                val appended = drafts.load().text
                assertTrue(appended.startsWith(draft + "我想补一句\n"))
                ui.onAllNodes(cards)[0].performClick()
                assertEquals(appended, drafts.load().text)
                composer.assertIsFocused().assert(SemanticsMatcher.expectValue(
                    SemanticsProperties.TextSelectionRange, TextRange(appended.length)))
                ui.onAllNodes(cards).assertCountEquals(2)
                ui.onNodeWithContentDescription("发送").assertIsEnabled()
                assertEquals(count, app.coreApi.queryRecords().records.size)
                ui.onNodeWithContentDescription("发送").performClick()
                ui.waitUntil(10_000) { app.coreApi.queryRecords().records.size == count + 1 }
                ui.onNodeWithTag("note_stream").assertExists()
                ui.onAllNodes(cards).assertCountEquals(0)
            }
        } finally {
            drafts.save(originalDraft)
            prefs.edit().clear().apply {
                previous.forEach { (key, value) -> when (value) {
                    is Boolean -> putBoolean(key, value)
                    is String -> putString(key, value)
                } }
            }.commit()
        }
    }

    @Test fun signedCatalogSupportsCreateReadPatchDeleteAndProtectsItsAuthority() {
        val collection = welcomeEventsUri(app)
        val manager = app.packageManager
        @Suppress("DEPRECATION")
        val provider = requireNotNull(manager.resolveContentProvider(collection.authority!!, 0))
        val permission = "${app.packageName}.permission.MANAGE_WELCOME_EVENTS"
        assertEquals(permission, provider.readPermission)
        assertEquals(permission, provider.writePermission)
        @Suppress("DEPRECATION")
        assertEquals(PermissionInfo.PROTECTION_SIGNATURE,
            manager.getPermissionInfo(permission, 0).protectionLevel and PermissionInfo.PROTECTION_MASK_BASE)
        val id = "test-${UUID.randomUUID()}"
        val row = Uri.withAppendedPath(collection, id)
        val resolver = app.contentResolver
        try {
            assertEquals(row, resolver.insert(collection, ContentValues().apply {
                put("id", id); put("title", "近期片段"); put("prompt", "我想记下"); put("icon", "timeline"); put("position", 99)
            }))
            assertEquals(1, resolver.update(row, ContentValues().apply { put("title", "重新回顾") }, null, null))
            assertEquals("重新回顾", readWelcomeEvents(app).single { it.id == id }.title)
        } finally {
            resolver.delete(row, null, null)
        }
        assertFalse(readWelcomeEvents(app).any { it.id == id })
    }

    private fun hasTestTagPrefix(prefix: String) = SemanticsMatcher("test tag starts with $prefix") { node ->
        node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { "" }.startsWith(prefix)
    }
}
