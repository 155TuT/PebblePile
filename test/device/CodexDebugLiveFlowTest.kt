package com.pebblepile.android

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pebblepile.android.model.MemoryStage
import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.model.ResponseStage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Explicit opt-in. Use an empty disposable emulator and an already running local Codex bridge. */
@RunWith(AndroidJUnit4::class)
class CodexDebugLiveFlowTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<PebblePileApplication>()
    private val output get() = File(app.filesDir, "codex-live-evidence").apply { mkdirs() }

    private fun touch(node: SemanticsNodeInteraction) {
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed().performTouchInput { click() }
    }

    private fun screenshot(name: String) {
        ui.waitForIdle()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.waitForIdle(400, 5_000)
        val bitmap = automation.takeScreenshot()
        requireNotNull(bitmap)
        try {
            File(output, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun send(note: String): PebbleRecord {
        ui.onNode(hasSetTextAction()).performTextReplacement(note)
        Espresso.closeSoftKeyboard()
        touch(ui.onNodeWithContentDescription("发送"))
        var record: PebbleRecord? = null
        ui.waitUntil(180_000) {
            record = app.coreApi.queryRecords().records.singleOrNull { it.rawText == note }
            record?.let { it.responseStage == ResponseStage.FAILED || it.memoryStage == MemoryStage.FAILED ||
                it.responseStage == ResponseStage.RECEIVED && it.memoryStage == MemoryStage.WRITTEN } == true
        }
        val saved = requireNotNull(record)
        assertEquals(saved.processingError, ResponseStage.RECEIVED, saved.responseStage)
        assertEquals(saved.processingError, MemoryStage.WRITTEN, saved.memoryStage)
        assertEquals("gpt-6.2-sol", saved.modelReply?.model)
        return saved
    }

    private fun describe(record: PebbleRecord): JSONObject {
        val reply = requireNotNull(record.modelReply)
        val candidates = JSONArray()
        for (tag in record.tags) {
            val claim = tag.profile ?: continue
            val earlier = JSONArray()
            for (e in claim.historyEvidence.orEmpty()) earlier.put(JSONObject()
                .put("source", e.source.sourceId).put("version", e.source.sourceVersion).put("quote", e.quote))
            candidates.put(JSONObject().put("name", tag.name).put("state", tag.reviewState.name)
                .put("quote", tag.sourceQuote).put("mechanism", claim.mechanism)
                .put("alternative", claim.alternative).put("earlier", earlier))
        }
        return JSONObject().put("source", reply.source.sourceId).put("version", reply.source.sourceVersion)
            .put("note", record.rawText).put("reply", reply.text).put("model", reply.model)
            .put("prompt", reply.promptVersion).put("candidates", candidates)
    }

    private fun showTurn(record: PebbleRecord) {
        // Room can finish the write while the conversation's lazy list is still updating.
        val stream = ui.onNodeWithTag("note_stream")
        ui.waitUntil(12_000) {
            runCatching { stream.performScrollToKey(record.id) }.isSuccess
        }
        stream.performScrollToNode(hasTestTag("memory_${record.id}"))
    }

    @Test fun recordReviewAndTransferUsingPairedCodex() {
        val pairing = InstrumentationRegistry.getArguments().getString("pebbleDebugPair").orEmpty()
        assumeTrue("Only run with a paired Codex debug bridge", pairing.isNotBlank())
        check(app.coreApi.queryRecords().records.isEmpty()) { "Use an empty, disposable emulator notebook." }
        ActivityScenario.launch(MainActivity::class.java).use {
            touch(ui.onNodeWithContentDescription("设置"))
            touch(ui.onNodeWithText("API 接入"))
            touch(ui.onNodeWithText("本机 Codex 调试"))
            val field = ui.onNodeWithContentDescription("配对口令")
            field.performScrollTo().performTextReplacement(pairing)
            Espresso.closeSoftKeyboard()
            touch(ui.onNodeWithText("启用 Codex 调试"))
            ui.waitUntil(10_000) { ui.onAllNodesWithText("已启用本机 Codex 调试").fetchSemanticsNodes().isNotEmpty() }
            touch(ui.onNodeWithContentDescription("返回"))
            touch(ui.onNodeWithContentDescription("返回"))

            val journal = JSONArray()
            fun submit(raw: String): PebbleRecord = send(raw).also { record ->
                journal.put(describe(record))
                File(output, "turns.json").writeText(journal.toString(2))
            }
            submit("我在纸坊把两张纸各印了一次。我把两张印样并排放好，选了笔画更清楚的那张。")
            val second = submit("我在装帧课把两块封面布各试了一次。我把两本做好的样册放在一起，选了翻开时更平整的那本。")
            showTurn(second)
            ui.onNodeWithText("重试保存").assertDoesNotExist()
            touch(ui.onNodeWithTag("memory_${second.id}"))
            screenshot("02-memory")
            val card = second.tags.firstOrNull { !it.profile?.historyEvidence.isNullOrEmpty() }
            if (card != null) {
                touch(ui.onNodeWithTag("record_tag_${card.id}"))
                val source = ui.onAllNodesWithText("查看较早原文").onFirst()
                source.performScrollTo().assertIsDisplayed()
                screenshot("02-card")
                val claim = requireNotNull(card.profile)
                ui.onNodeWithText(requireNotNull(claim.mechanism)).performScrollTo().assertIsDisplayed()
                claim.alternative?.let { ui.onNodeWithText(it).performScrollTo().assertIsDisplayed() }
                screenshot("02-reason")
                touch(source)
                ui.onNodeWithText("依据原文").assertIsDisplayed()
                screenshot("02-original")
                touch(ui.onNodeWithText("返回判断依据"))
                touch(ui.onNodeWithContentDescription("关闭"))
            }
            val third = submit("要给路线图挑字体，印厂明天只送一页。要他们寄两段风格说明，还是用同一排站名印出两种字样？帮我选一个，说说缘由。")
            showTurn(third)
            ui.onNodeWithText("重试保存").assertDoesNotExist()
            ui.onNodeWithTag("memory_${third.id}").performScrollTo()
            screenshot("03-transfer")
            assertEquals(3, journal.length())
        }
    }
}
