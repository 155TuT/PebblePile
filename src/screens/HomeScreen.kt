package com.pebblepile.android

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.pebblepile.android.algorithm.NotebookIntelligence
import com.pebblepile.android.algorithm.RelatedNote
import com.pebblepile.android.algorithm.RelatedNoteIndex
import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.service.CoreApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

private enum class InputAssist { Material, VoiceFallback }

@Composable
internal fun HomeEntryScreen(
    api: CoreApi,
    draft: CaptureDraft,
    onDraftChange: (CaptureDraft) -> Unit,
    onOpenRecord: (String) -> Unit,
    onMessage: (String, PebbleFeedbackState) -> Unit,
    onSaved: (String) -> Unit,
    inferenceAssistEnabled: Boolean = true,
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    val modelEnabled = remember(context) { ModelConnectionStore(context).read().enabled }
    var saving by remember { mutableStateOf(false) }
    var saveError by rememberSaveable { mutableStateOf<String?>(null) }
    var readAttempt by remember { mutableIntStateOf(0) }
    val notebook = rememberNotebookRecords(api, readAttempt)
    var menuOpen by remember { mutableStateOf(false) }
    var assist by rememberSaveable { mutableStateOf<InputAssist?>(null) }
    var assistText by rememberSaveable { mutableStateOf("") }
    val tooLong = remember(draft.text) { draft.text.codePointCount(0, draft.text.length) > 10_000 }
    val stream = rememberLazyListState()
    var scrollToId by remember { mutableStateOf<String?>(null) }
    val pendingReplies = remember { mutableStateMapOf<String, Boolean>() }
    val replyErrors = remember { mutableStateMapOf<String, String>() }

    fun requestReply(id: String) {
        if (pendingReplies[id] == true) return
        pendingReplies[id] = true
        replyErrors.remove(id)
        scope.launch {
            try {
                api.requestNoteReply(id)?.let { replyErrors[id] = it }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                replyErrors[id] = "模型暂时无法回应"
            } finally {
                pendingReplies.remove(id)
            }
        }
    }

    fun editDraft(text: String) {
        if (text != draft.text) {
            saveError = null
            onDraftChange(draft.edit(text))
        }
    }

    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
                ?.trim()?.takeIf { it.isNotEmpty() }?.let { editDraft(appendDraft(draft.text, it)) }
        }
    }

    fun launchVoiceInput() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "说出要记下的内容")
        }
        try {
            voiceLauncher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            assistText = ""
            assist = InputAssist.VoiceFallback
        }
    }

    fun submit() {
        if (saving || tooLong || draft.text.isBlank()) return
        val submitted = draft
        saving = true
        saveError = null
        scope.launch {
            try {
                val receipt = withContext(Dispatchers.IO) {
                    api.recordExperience(submitted.text, submitted.captureMethod, submitted.operationId)
                }
                val id = receipt.recordId
                if (receipt.success && id != null) {
                    onSaved(id)
                    focus.clearFocus()
                    scrollToId = id
                    if (modelEnabled) requestReply(id)
                } else {
                    saveError = receipt.message.ifBlank { "保存失败，请重试" }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                saveError = "保存失败，请重试"
            } finally {
                saving = false
            }
        }
    }

    val records = (notebook as? NotebookRecords.Ready)?.records.orEmpty()
    var relatedIndex by remember(inferenceAssistEnabled, records) { mutableStateOf<RelatedNoteIndex?>(null) }
    LaunchedEffect(inferenceAssistEnabled, records) {
        if (inferenceAssistEnabled && records.size > 1) relatedIndex = withContext(Dispatchers.Default) { RelatedNoteIndex(records) }
    }
    LaunchedEffect(records.firstOrNull()?.id, scrollToId) {
        val index = records.indexOfFirst { it.id == scrollToId }
        if (index >= 0) {
            stream.scrollToItem(index)
            scrollToId = null
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = PebbleVisuals.pageMargin)) {
        when {
            notebook is NotebookRecords.Failed -> Box(Modifier.weight(1f)) {
                PebbleBanner("记录读取失败", PebbleGlyph.Warning) {
                    PebbleButton("重新读取", { readAttempt++ }, style = PebbleButtonStyle.Secondary)
                }
            }
            notebook is NotebookRecords.Ready && records.isEmpty() -> Column(
                Modifier.weight(1f).fillMaxWidth().padding(top = 40.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val today = LocalDate.now()
                PebbleText("${today.monthValue} 月 ${today.dayOfMonth} 日", color = PebbleVisuals.Muted)
                PebbleText("今天想记下什么？", style = MaterialTheme.typography.headlineSmall)
            }
            else -> LazyColumn(
                Modifier.weight(1f).fillMaxWidth().testTag("note_stream"), state = stream, reverseLayout = true,
                contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                items(records, key = { it.id }) { record ->
                    val index = relatedIndex
                    var matches by remember(index, record.id) { mutableStateOf(emptyList<RelatedNote>()) }
                    LaunchedEffect(index, record.id) {
                        if (index != null) matches = withContext(Dispatchers.Default) { index.forRecord(record.id) }
                    }
                    NoteTurn(record, pendingReplies[record.id] == true, replyErrors[record.id], modelEnabled,
                        matches, onOpenRecord, onReply = { requestReply(record.id) })
                }
            }
        }
        saveError?.let {
            PebbleFeedback(PebbleFeedbackState.FAILED, detail = it, onRetry = ::submit)
        }
        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            PebbleComposer(draft.text, ::editDraft, ::submit, onAdd = { menuOpen = true },
                onVoice = ::launchVoiceInput, submitting = saving, enabled = !saving,
                error = if (tooLong) "正文最多 10000 个字符" else null)
            PebbleMenu(menuOpen, { menuOpen = false }, listOf(
                PebbleMenuAction("添加材料", { menuOpen = false; assistText = ""; assist = InputAssist.Material }, PebbleGlyph.Sources),
            ))
        }
    }
    assist?.let { mode ->
        PebbleDialog(
            title = if (mode == InputAssist.Material) "添加材料" else "语音输入不可用",
            onDismiss = { assist = null }, confirmLabel = "添加到草稿", confirmEnabled = assistText.isNotBlank(),
            onConfirm = { editDraft(appendDraft(draft.text, assistText.trim())); assist = null },
        ) {
            PebbleInput(assistText, { assistText = it },
                if (mode == InputAssist.Material) "补充材料" else "手动转写文字")
        }
    }
}

@Composable
private fun NoteTurn(record: PebbleRecord, pending: Boolean, error: String?, modelEnabled: Boolean,
                     matches: List<RelatedNote>, onOpen: (String) -> Unit, onReply: () -> Unit) {
    val corner = 16.dp
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.align(Alignment.End).testTag("note_${record.id}").fillMaxWidth(.88f).pebbleSurface(Relief.Flat, corner, PebbleVisuals.MossSoft)
            .clip(RoundedCornerShape(corner)).clickable(role = Role.Button, onClickLabel = "打开记录", onClick = { onOpen(record.id) })
            .padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            PebbleText(record.capturedAt.take(16).replace('T', ' '), color = PebbleVisuals.Muted,
                style = MaterialTheme.typography.labelMedium)
            if (record.title.isNotBlank()) PebbleText(record.title, style = MaterialTheme.typography.titleMedium)
            PebbleText(record.rawText)
        }
        Column(Modifier.fillMaxWidth(.88f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val reply = record.modelReply
            val summary = remember(record.rawText) { NotebookIntelligence.summary(record.rawText) }
            if (reply != null) {
                PebbleText("模型回应 · ${reply.model}", color = PebbleVisuals.Muted, style = MaterialTheme.typography.labelMedium)
                PebbleText(reply.text)
            } else if (summary == record.rawText.trim().trimEnd('。', '！', '？', '!', '?').trimEnd()) {
                val topics = record.tags.filterNot { it.excluded }.map { it.name }.distinct()
                PebbleText((listOf("已记下") + topics).joinToString(" · "), color = PebbleVisuals.Muted,
                    style = MaterialTheme.typography.bodyMedium)
            } else {
                PebbleText("本地提要", color = PebbleVisuals.Muted, style = MaterialTheme.typography.labelMedium)
                PebbleText(summary)
            }
            when {
                pending -> PebbleText("正在回应…", color = PebbleVisuals.Muted)
                error != null -> {
                    PebbleText(error, color = PebbleVisuals.Danger)
                    PebbleLink("重试回应", onReply)
                }
                modelEnabled && record.modelReply == null -> PebbleLink("生成模型回应", onReply)
            }
            for (match in matches) {
                Column {
                    PebbleText(match.reason, style = MaterialTheme.typography.labelMedium, color = PebbleVisuals.Muted)
                    PebbleLink(match.title.notePreview(36), { onOpen(match.recordId) },
                        modifier = Modifier.testTag("related_${record.id}_${match.recordId}"), actionLabel = "打开相关笔记")
                }
            }
        }
    }
}

private fun appendDraft(draft: String, addition: String): String =
    if (draft.isBlank()) addition else "${draft.trimEnd()}\n$addition"
