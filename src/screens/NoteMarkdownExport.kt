package com.pebblepile.android

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.service.CoreApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keep the picker registration at page level while the selected record or its version can change. */
@Composable
internal fun rememberNoteExport(api: CoreApi, onMessage: (String, PebbleFeedbackState) -> Unit): (PebbleRecord?) -> Unit {
    val resolver = LocalContext.current.contentResolver
    val external = LocalExternalLaunch.current
    val scope = rememberCoroutineScope()
    var waiting by rememberSaveable { mutableStateOf(false) }
    var sourceId by rememberSaveable { mutableStateOf<String?>(null) }
    var writing by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        val expected = waiting
        val id = sourceId
        waiting = false
        sourceId = null
        if (uri != null && expected) {
            writing = true
            scope.launch {
                try {
                    val written = withContext(Dispatchers.IO) {
                        val markdown = api.exportNotesMarkdown(id) ?: return@withContext false
                        writeMarkdownFile(resolver, uri, markdown)
                        true
                    }
                    if (written) onMessage("笔记已导出", PebbleFeedbackState.SAVED)
                    else onMessage("所选笔记已移除", PebbleFeedbackState.FAILED)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    onMessage("写入失败，请重新选择保存位置", PebbleFeedbackState.FAILED)
                } finally { writing = false }
            }
        }
    }
    return { record ->
        if (!waiting && !writing) {
            sourceId = record?.id
            waiting = true
            try {
                val name = record?.let {
                    it.title.ifBlank { "笔记-${it.capturedAt.take(10)}" }.notePreview(48)
                        .replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "-").trim().trimEnd('.')
                }.orEmpty().ifBlank { "叠石笔记" }
                external.launch { picker.launch("$name.md") }
            } catch (_: ActivityNotFoundException) {
                waiting = false
                sourceId = null
                onMessage("找不到可保存文档的应用", PebbleFeedbackState.FAILED)
            }
        }
    }
}
