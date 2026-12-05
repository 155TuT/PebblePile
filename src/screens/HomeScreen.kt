package com.pebblepile.android

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.pebblepile.android.algorithm.RelatedNoteIndex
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
    onSaved: (conversationId: String, recordId: String) -> Unit,
    conversationId: String?,
    focusRecordId: String? = null,
    onFocusHandled: () -> Unit = {},
    onConversationEmpty: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val external = LocalExternalLaunch.current
    val context = LocalContext.current
    val drafts = remember(context) { CaptureDraftStore(context) }
    val connection = remember(context) { ModelConnectionStore(context) }
    var modelEnabled by remember(connection) { mutableStateOf(connection.responseEnabled()) }
    DisposableEffect(connection) { onDispose(connection.observeEnabled { modelEnabled = it }) }
    var saving by remember { mutableStateOf(false) }
    var saveError by rememberSaveable { mutableStateOf<String?>(null) }
    var readAttempt by remember { mutableIntStateOf(0) }
    val notebook = if (conversationId == null) NotebookRecords.Ready(emptyList())
        else rememberNotebookRecords(api, readAttempt, conversationId)
    var menuOpen by remember { mutableStateOf(false) }
    var assist by rememberSaveable { mutableStateOf<InputAssist?>(null) }
    var assistText by rememberSaveable { mutableStateOf("") }
    val tooLong = remember(draft.text) { draft.text.codePointCount(0, draft.text.length) > 10_000 }
    val stream = rememberLazyListState()
    var scrollToId by remember { mutableStateOf<String?>(null) }
    var positioned by rememberSaveable(conversationId) { mutableStateOf(false) }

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
            external.launch { voiceLauncher.launch(intent) }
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
        scope.launch(Dispatchers.Main.immediate) {
            try {
                var draftRetained = false
                val receipt = withContext(Dispatchers.IO) {
                    val saved = try {
                        api.recordTurn(submitted.text, submitted.captureMethod, submitted.operationId, conversationId)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        if (debugConnectionAvailable) android.util.Log.w("PebblePileHome",
                            "Save receipt unavailable (${failure.javaClass.simpleName})")
                        return@withContext null
                    }
                    // Navigation may already have cancelled this screen by the time the write returns.
                    if (saved.success && saved.recordId != null && saved.conversationId != null) {
                        try {
                            drafts.clearSubmitted(conversationId, submitted.operationId)
                        } catch (failure: RuntimeException) {
                            draftRetained = true
                            if (debugConnectionAvailable) android.util.Log.w("PebblePileHome",
                                "Submitted draft retained (${failure.javaClass.simpleName})")
                        }
                    }
                    saved
                }
                val id = receipt?.recordId
                val savedConversation = receipt?.conversationId
                if (receipt?.success == true && id != null && savedConversation != null) {
                    onSaved(savedConversation, id)
                    focus.clearFocus()
                    scrollToId = id
                    if (draftRetained) onMessage("记录已保存，原草稿暂未清除", PebbleFeedbackState.REVIEW)
                } else {
                    saveError = receipt?.message.orEmpty().ifBlank { "保存失败，请重试" }
                }
            } finally {
                saving = false
            }
        }
    }

    val records = (notebook as? NotebookRecords.Ready)?.records.orEmpty()
    val relatedIndex = remember(records) { lazy { RelatedNoteIndex(records) } }
    LaunchedEffect(notebook is NotebookRecords.Ready, records.size, focusRecordId, scrollToId) {
        if (notebook !is NotebookRecords.Ready || conversationId == null) return@LaunchedEffect
        if (records.isEmpty()) {
            onConversationEmpty()
            return@LaunchedEffect
        }
        val target = focusRecordId ?: scrollToId
        if (target != null || !positioned) {
            val index = records.indexOfFirst { it.id == target }
            stream.scrollToItem(if (index >= 0) index else records.lastIndex)
            positioned = true
            if (focusRecordId != null) onFocusHandled()
            if (index >= 0) scrollToId = null
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = PebbleVisuals.pageMargin)) {
        when {
            notebook is NotebookRecords.Failed -> Box(Modifier.weight(1f)) {
                PebbleBanner("记录读取失败", PebbleGlyph.Warning) {
                    PebbleButton("重新读取", { readAttempt++ }, style = PebbleButtonStyle.Secondary)
                }
            }
            conversationId == null -> Column(
                Modifier.weight(1f).fillMaxWidth().testTag("welcome").padding(top = 40.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val today = LocalDate.now()
                PebbleText("${today.monthValue} 月 ${today.dayOfMonth} 日", color = PebbleVisuals.Muted)
                PebbleText("今天想记下什么？", style = MaterialTheme.typography.headlineSmall)
            }
            else -> LazyColumn(
                Modifier.weight(1f).fillMaxWidth().testTag("note_stream"), state = stream,
                contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                items(records, key = { it.id }) { record ->
                    NoteTurn(api, record, relatedIndex, onOpenRecord, onMessage, modelEnabled)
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

private fun appendDraft(draft: String, addition: String): String =
    if (draft.isBlank()) addition else "${draft.trimEnd()}\n$addition"
