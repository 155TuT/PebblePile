package com.pebblepile.android

import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertTextContains
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.espresso.Espresso
import com.pebblepile.android.model.ApiReceipt
import com.pebblepile.android.model.ItemStatus
import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.service.CoreApi
import com.pebblepile.android.service.RecordQueryResult
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class PageRecoveryTest {
    @get:Rule val ui = createEmptyComposeRule()

    private val core get() = ApplicationProvider.getApplicationContext<PebblePileApplication>().coreApi

    @Test fun successfulConsecutiveSendsOpenTheRecordedTurnWithoutASaveRetry() {
        val app = ApplicationProvider.getApplicationContext<PebblePileApplication>()
        org.junit.Assume.assumeFalse("Local-only device regression", ModelConnectionStore(app).responseEnabled())
        val run = UUID.randomUUID().toString().take(8)
        val texts = listOf("在纸坊印了样张", "带了两张布样", "比较后选定字样").map { "$it · $run" }
        ActivityScenario.launch(MainActivity::class.java).use {
            for (text in texts) {
                ui.onNode(hasSetTextAction()).performTextReplacement(text)
                Espresso.closeSoftKeyboard()
                ui.onNodeWithContentDescription("发送").performTouchInput { click() }
                ui.waitUntil(10_000) { core.queryRecords().records.count { it.rawText == text } == 1 }
                waitForText(text)
                ui.onNode(hasSetTextAction()).assertTextContains("")
                ui.onNodeWithText("重试保存").assertDoesNotExist()
            }
            val saved = core.queryRecords().records.filter { it.rawText in texts }
            assertEquals(3, saved.size)
            assertEquals(1, saved.map { it.conversationId }.distinct().size)
        }
    }

    @Test fun retryingInterruptedSaveReusesTheRequestAndDraft() {
        val ids = CopyOnWriteArrayList<String>()
        val saved = CopyOnWriteArrayList<String>()
        val draft = CaptureDraft("同一份草稿")
        val recovering = object : CoreApi by core {
            override fun recordTurn(text: String, captureMethod: String, operationId: String,
                conversationId: String?): ApiReceipt {
                ids.add(operationId)
                if (ids.size == 1) throw IOException("读取回执失败")
                return ApiReceipt(true, recordId = "local-record", conversationId = "conversation")
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    PebbleComponentTheme {
                        HomeEntryScreen(recovering, draft, {},
                            onOpenRecord = {}, onMessage = { _, _ -> }, onSaved = { _, record -> saved.add(record) }, conversationId = null)
                    }
                }
            }
            ui.onNodeWithContentDescription("发送").performClick()
            waitForText("重试保存")
            ui.onNode(hasSetTextAction()).assertTextContains("同一份草稿")
            ui.onNodeWithText("重试保存").performSemanticsAction(SemanticsActions.OnClick)
            ui.waitUntil(10_000) { saved.singleOrNull() == "local-record" }
            assertEquals(2, ids.size)
            assertEquals(ids[0], ids[1])
        }
    }

    @Test fun lateReceiptsClearOnlyTheirSubmittedDraftAfterLeavingTheScreen() {
        val app = ApplicationProvider.getApplicationContext<PebblePileApplication>()
        val store = CaptureDraftStore(app)
        for (replace in listOf(false, true)) {
            val origin = UUID.randomUUID().toString()
            val submitted = CaptureDraft("第一稿")
            val newer = CaptureDraft("新草稿")
            val started = CountDownLatch(1)
            val finish = CountDownLatch(1)
            val show = mutableStateOf(true)
            val gate = object : CoreApi by core {
                override fun recordTurn(text: String, captureMethod: String, operationId: String, conversationId: String?): ApiReceipt {
                    started.countDown()
                    check(finish.await(30, TimeUnit.SECONDS))
                    return ApiReceipt(true, recordId = "saved", conversationId = origin)
                }
            }
            store.save(submitted, origin)
            try {
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity { activity -> activity.setContent {
                        val visibleDraft = rememberCaptureDraft(store, origin)
                        PebbleComponentTheme {
                            if (show.value) HomeEntryScreen(gate, visibleDraft, { store.save(it, origin) }, {},
                                { _, _ -> }, { _, _ -> error("旧页面不应导航") }, origin)
                            else PebbleText("恢复草稿 · ${visibleDraft.text}")
                        }
                    } }
                    ui.onNodeWithContentDescription("发送").performClick()
                    ui.waitUntil(5000) { started.count == 0L }
                    ui.runOnIdle { show.value = false }
                    waitForText("恢复草稿 · 第一稿")
                    if (replace) {
                        store.save(newer, origin)
                        waitForText("恢复草稿 · 新草稿")
                    }
                    finish.countDown()
                    if (replace) {
                        store.clearSubmitted(origin, submitted.operationId)
                        waitForText("恢复草稿 · 新草稿")
                    } else {
                        waitForText("恢复草稿 · ")
                    }
                    assertEquals(if (replace) newer.text else "", store.load(origin).text)
                }
            } finally {
                finish.countDown()
                store.save(CaptureDraft(), origin)
            }
        }
    }

    @Test fun retryingLibraryReadClearsAnUnavailableStatusAndShowsTheRecord() {
        val calls = AtomicInteger(0)
        val record = PebbleRecord("id", "记录库重读原话", "2026-11-21T12:00:00", "app_home_record")
        val recovering = object : CoreApi by core {
            override fun queryRecords(tags: Set<String>): RecordQueryResult {
                if (calls.incrementAndGet() == 1) throw IOException("暂时无法读取")
                return RecordQueryResult(listOf(record), 1)
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    var status by remember { mutableStateOf<ItemStatus?>(ItemStatus.WAITING) }
                    PebbleComponentTheme {
                        RecordSearchScreen(recovering, "重读", {}, emptySet(), {},
                            null, {}, status, { status = it }, { _, _ -> }, {})
                    }
                }
            }
            waitForText("重新读取")
            ui.onNodeWithText("重新读取").performSemanticsAction(SemanticsActions.OnClick)
            waitForText(record.rawText)
            ui.onNodeWithText("待开始").assertDoesNotExist()
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(record.rawText))
            assertEquals(2, calls.get())
        }
    }

    private fun waitForText(text: String) {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
}
