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
    onManage: (NotebookPanel, String) -> Unit = { _, _ -> },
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
    var picking by rememberSaveable { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var pickingConversation by rememberSaveable { mutableStateOf<String?>(null) }
    var focusRequest by remember { mutableIntStateOf(0) }
    var voiceFallback by rememberSaveable { mutableStateOf(false) }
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
            voiceFallback = true
        }
    }

    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val target = pickingConversation
        picking = false
        if (uris.isNotEmpty()) {
            importing = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { drafts.importAttachments(target, uris.distinct()) }
                    saveError = null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onMessage(e.message ?: "附件读取失败，请重新选择文件", PebbleFeedbackState.FAILED)
                } finally {
                    importing = false
                }
            }
        }
    }
    fun pickAttachments() {
        if (picking || importing || saving) return
        picking = true
        pickingConversation = conversationId
        try {
            external.launch { documents.launch(arrayOf("*/*")) }
        } catch (_: ActivityNotFoundException) {
            picking = false
            onMessage("系统文件选择器不可用", PebbleFeedbackState.FAILED)
        }
    }

    fun submit() {
        if (saving || picking || importing || tooLong || (draft.text.isBlank() && draft.attachments.isEmpty())) return
        val submitted = draft
        saving = true
        saveError = null
        scope.launch(Dispatchers.Main.immediate) {
            try {
                var draftRetained = false
                val receipt = withContext(Dispatchers.IO) {
                    val saved = try {
                        if (submitted.attachments.isEmpty()) {
                            api.recordTurn(submitted.text, submitted.captureMethod, submitted.operationId, conversationId)
                        } else {
                            api.recordTurn(submitted.text, submitted.captureMethod, submitted.operationId,
                                conversationId, submitted.attachments)
                        }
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
                            drafts.clearSubmitted(conversationId, submitted.operationId, submitted.attachments)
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
            conversationId == null -> WelcomeSuggestions(api, { prompt ->
                if (!saving) {
                    val existing = draft.text
                    if (!existing.trimEnd().endsWith(prompt)) {
                        editDraft(if (existing.isBlank()) prompt else existing + (if (existing.endsWith('\n')) "" else "\n") + prompt)
                    }
                    focusRequest++
                }
            }, Modifier.weight(1f), rotate = draft.text.isBlank() && draft.attachments.isEmpty())
            else -> LazyColumn(
                Modifier.weight(1f).fillMaxWidth().testTag("note_stream"), state = stream,
                contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                items(records, key = { it.id }) { record ->
                    NoteTurn(api, record, relatedIndex, onOpenRecord, onMessage, modelEnabled, onManage)
                }
            }
        }
        saveError?.let {
            PebbleFeedback(PebbleFeedbackState.FAILED, detail = it, onRetry = ::submit)
        }
        PebbleComposer(draft.text, ::editDraft, ::submit, onAdd = ::pickAttachments,
            onVoice = ::launchVoiceInput, modifier = Modifier.padding(vertical = 8.dp),
            submitting = saving, enabled = !saving && !importing && !picking,
            error = if (tooLong) "正文最多 10000 个字符" else null,
            hasAttachments = draft.attachments.isNotEmpty(), focusAtEndRequest = focusRequest,
            attachmentContent = {
                NoteAttachmentStrip(draft.attachments, onMessage, onRemove = if (saving || importing) null else { attachment ->
                    importing = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { drafts.removeAttachment(conversationId, attachment.id) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            onMessage("附件移除失败，请重试", PebbleFeedbackState.FAILED)
                        } finally {
                            importing = false
                        }
                    }
                })
            },
        )
    }
    if (voiceFallback) {
        PebbleDialog(title = "语音输入不可用", onDismiss = { voiceFallback = false }, confirmLabel = "添加到草稿",
            confirmEnabled = assistText.isNotBlank(),
            onConfirm = { editDraft(appendDraft(draft.text, assistText.trim())); voiceFallback = false }) {
            PebbleInput(assistText, { assistText = it }, "手动转写文字")
        }
    }
}

private fun appendDraft(draft: String, addition: String): String =
    if (draft.isBlank()) addition else "${draft.trimEnd()}\n$addition"
