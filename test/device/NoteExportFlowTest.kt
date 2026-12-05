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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pebblepile.android.db.SnapshotCoreRepository
import com.pebblepile.android.service.LocalCoreApi
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class NoteExportFlowTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun exportAllThenOneNoteKeepsSourceMarkdownAndCancellationLeavesFileAlone() {
        val app = ApplicationProvider.getApplicationContext<PebblePileApplication>()
        val file = File.createTempFile("note-export-", ".md", app.cacheDir)
        val messages = CopyOnWriteArrayList<String>()
        var cancel = false
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                    input: I, options: ActivityOptionsCompat?) {
                    assertTrue(contract is ActivityResultContracts.CreateDocument)
                    val intent = contract.createIntent(app, input)
                    assertEquals("text/markdown", intent.type)
                    assertTrue(intent.getStringExtra(Intent.EXTRA_TITLE).orEmpty().endsWith(".md"))
                    dispatchResult(requestCode, if (cancel) Activity.RESULT_CANCELED else Activity.RESULT_OK,
                        if (cancel) null else Intent().setData(Uri.fromFile(file)))
                }
            }
        }
        var date = "2026-12-05T11:30:00"
        val api = LocalCoreApi(SnapshotCoreRepository(), clock = { date })
        val later = "- [ ] 还书\n\n**索引**"
        val earlier = "## 原稿\n\n    x + y\n\n行末保留  \n下一行"
        val id = requireNotNull(api.recordTurn(later, "app_home_record", UUID.randomUUID().toString()).recordId)
        date = "2026-12-04T08:30:00"
        api.recordTurn(earlier, "app_home_record", UUID.randomUUID().toString())
        api.recordTurn("同一刻的第二条\n", "app_home_record", UUID.randomUUID().toString())
        val record = requireNotNull(api.getRecordDetail(id)).record
        assertTrue(api.updateRecordTitle(id, record.revision, "还书清单", UUID.randomUUID().toString()).success)
        assertNull(api.exportNotesMarkdown("missing"))
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.setContent {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                        PebbleComponentTheme { DataManagementScreen(api, onMessage = { text, _ -> messages.add(text) }) }
                    }
                } }
                fun export(label: String) {
                    ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty() }
                    ui.onNodeWithContentDescription(label).performSemanticsAction(SemanticsActions.OnClick)
                }
                export("导出全部笔记")
                ui.waitUntil(10_000) { messages.size == 1 }
                assertEquals("# 叠石笔记\n\n## 2026-12-04T08:30:00\n\n$earlier\n\n" +
                    "## 2026-12-04T08:30:00\n\n同一刻的第二条\n\n\n## 2026-12-05T11:30:00 · 还书清单\n\n$later", file.readText())
                ui.onNodeWithTag("notebook_dashboard").performScrollToNode(hasText("还书清单"))
                ui.onNodeWithText("还书清单").performSemanticsAction(SemanticsActions.OnClick)
                export("导出这条笔记")
                ui.waitUntil(10_000) { messages.size == 2 }
                val single = "# 2026-12-05T11:30:00 · 还书清单\n\n$later"
                assertEquals(single, file.readText())
                cancel = true
                export("导出这条笔记")
                ui.waitForIdle()
                assertEquals(2, messages.size)
                assertEquals(single, file.readText())
            }
        } finally { file.delete() }
    }
}
