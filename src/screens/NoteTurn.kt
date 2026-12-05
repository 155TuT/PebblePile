package com.pebblepile.android

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.pebblepile.android.algorithm.NotebookIntelligence
import com.pebblepile.android.algorithm.RelatedNote
import com.pebblepile.android.algorithm.RelatedNoteIndex
import com.pebblepile.android.model.*
import com.pebblepile.android.service.CoreApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val noteTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

@Composable
internal fun NoteTurn(
    api: CoreApi, record: PebbleRecord, relatedIndex: Lazy<RelatedNoteIndex>, onOpen: (String) -> Unit,
    onMessage: (String, PebbleFeedbackState) -> Unit, modelEnabled: Boolean,
) {
    val clipboard = LocalClipboardManager.current
    fun copyOriginal(text: String) {
        clipboard.setText(AnnotatedString(text))
        if (Build.VERSION.SDK_INT < 33) onMessage("已复制", PebbleFeedbackState.SAVED)
    }
    val scope = rememberCoroutineScope()
    var requesting by remember(record.id) { mutableStateOf(false) }
    var requestError by remember(record.responseStage, record.memoryStage) { mutableStateOf<String?>(null) }
    fun request() {
        if (requesting) return
        requesting = true
        scope.launch {
            try {
                requestError = api.requestNoteReply(record.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                requestError = "暂时无法处理，请重试"
            } finally {
                requesting = false
            }
        }
    }
    val drafts = RecordEditDrafts.drafts.collectAsState()
    val editDraft by remember(record.id, drafts) { derivedStateOf { drafts.value[record.id] } }
    var expanded by rememberSaveable(record.id) { mutableStateOf(false) }
    val time = remember(record.capturedAt) {
        captureInstant(record.capturedAt)?.atZone(ZoneId.systemDefault())?.format(noteTime) ?: record.capturedAt
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(Modifier.align(Alignment.End).fillMaxWidth(.88f)) {
            val activeEdit = editDraft
            if (activeEdit != null) {
                InlineRecordEditor(api, record, activeEdit, onSaved = {
                    onMessage("记录已更新", PebbleFeedbackState.UPDATED)
                })
                if (record.noteAttachments.isNotEmpty()) NoteAttachmentStrip(record.noteAttachments, onMessage)
            } else {
                Column(Modifier.fillMaxWidth().testTag("note_${record.id}")
                    .pebbleSurface(Relief.Flat, 16.dp, PebbleVisuals.MossSoft)
                    .pointerInput(record.id, record.revision) { detectTapGestures(onLongPress = { RecordEditDrafts.begin(record) }) }
                    .semantics { onLongClick("编辑记录") { RecordEditDrafts.begin(record); true } }
                    .padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (record.title.isNotBlank()) PebbleText(record.title, style = MaterialTheme.typography.titleMedium)
                    if (record.rawText.isNotBlank()) NoteMarkdown(record.rawText) { onMessage("找不到能打开链接的应用", PebbleFeedbackState.FAILED) }
                    if (record.noteAttachments.isNotEmpty()) NoteAttachmentStrip(record.noteAttachments, onMessage)
                }
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                val source = when {
                    record.captureMethod in setOf("android_share", "share", "分享导入") -> "分享导入"
                    ProfileMemory.foreign(record.captureMethod) -> "外部材料"
                    else -> "已存本机"
                }
                PebbleText("$time · $source", Modifier.weight(1f), color = PebbleVisuals.Muted,
                    style = MaterialTheme.typography.labelMedium)
                if (editDraft == null) {
                    PebbleIconButton(PebbleGlyph.Edit, "编辑记录", { RecordEditDrafts.begin(record) },
                        Modifier.testTag("edit_${record.id}"), style = PebbleIconButtonStyle.Plain)
                    if (record.rawText.isNotBlank()) PebbleIconButton(PebbleGlyph.Copy, "复制原文", { copyOriginal(record.rawText) },
                        Modifier.testTag("copy_${record.id}"), style = PebbleIconButtonStyle.Plain)
                }
            }
        }
        Column(Modifier.fillMaxWidth(.88f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            TurnResponse(record) { onMessage("找不到能打开链接的应用", PebbleFeedbackState.FAILED) }
            record.modelReply?.let { reply ->
                PebbleIconButton(PebbleGlyph.Copy, "复制回应", { copyOriginal(reply.text) },
                    Modifier.align(Alignment.End), style = PebbleIconButtonStyle.Plain)
            }
            if (record.responseStage == ResponseStage.FAILED) {
                ProcessingFailure(requestError ?: record.processingError, "重试回应", requesting, ::request)
            } else if (modelEnabled && record.responseStage == ResponseStage.LOCAL_ONLY && record.memoryStage == MemoryStage.WRITTEN) {
                requestError?.let { PebbleText(it, color = PebbleVisuals.Danger) }
                PebbleLink("生成模型回应", ::request, enabled = !requesting)
            }
            val status = when (record.memoryStage) {
                MemoryStage.WAITING -> "等待回应"
                MemoryStage.PROCESSING -> "正在整理"
                MemoryStage.WRITTEN -> "已整理"
                MemoryStage.FAILED -> "整理失败"
            }
            val label = if (expanded) "收起记录的记忆与依据" else "展开记录的记忆与依据"
            val interactions = remember { MutableInteractionSource() }
            val pressed by interactions.collectIsPressedAsState()
            val focused by interactions.collectIsFocusedAsState()
            Row(Modifier.testTag("memory_${record.id}").heightIn(min = 48.dp)
                .then(if (pressed) Modifier.pebbleSurface(Relief.Inset, 8.dp) else Modifier)
                .pebbleFocus(focused, 8.dp).clip(RoundedCornerShape(8.dp))
                .clickable(interactions, indication = null, role = Role.Button, onClickLabel = label) { expanded = !expanded }
                .semantics { stateDescription = if (expanded) "已展开" else "已折叠" },
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                val pending = record.tags.count {
                    it.profile != null && !it.excluded && it.reviewState != TagReviewState.CONFIRMED
                }
                val review = if (pending == 0) "" else " · ${pending} 条画像待核对"
                PebbleText("记忆 · $status$review", style = MaterialTheme.typography.labelMedium,
                    color = if (record.memoryStage == MemoryStage.FAILED) PebbleVisuals.Danger else PebbleVisuals.Muted)
                PebbleIcon(if (expanded) PebbleGlyph.ChevronDown else PebbleGlyph.ChevronRight)
            }
            if (record.memoryStage == MemoryStage.FAILED) {
                ProcessingFailure(requestError ?: record.processingError, "重试整理", requesting, ::request)
            }
        }
        if (expanded) {
            var related by remember(relatedIndex, record.id) { mutableStateOf(emptyList<RelatedNote>()) }
            LaunchedEffect(relatedIndex, record.id) {
                related = withContext(Dispatchers.Default) { relatedIndex.value.forRecord(record.id) }
            }
            for (match in related) {
                PebbleText(match.reason, style = MaterialTheme.typography.labelMedium, color = PebbleVisuals.Muted)
                PebbleLink(match.title.notePreview(36), { onOpen(match.recordId) },
                    modifier = Modifier.testTag("related_${record.id}_${match.recordId}"), actionLabel = "打开相关笔记")
            }
            RecordMemoryContent(api, record.id, onMessage)
        }
    }
}

@Composable
private fun ProcessingFailure(message: String?, label: String, busy: Boolean, onRetry: () -> Unit) {
    message?.takeIf { it.isNotBlank() }?.let { PebbleText(it, color = PebbleVisuals.Danger, style = MaterialTheme.typography.bodyMedium) }
    PebbleLink(label, onRetry, enabled = !busy)
}

@Composable
private fun TurnResponse(record: PebbleRecord, onLinkUnavailable: () -> Unit) {
    val localSummary = remember(record.responseStage, record.rawText) {
        if (record.responseStage == ResponseStage.LOCAL_ONLY) {
            NotebookIntelligence.summary(record.rawText).takeUnless {
                it == record.rawText.trim().trimEnd('。', '！', '？', '!', '?').trimEnd()
            }
        } else null
    }
    val responseLabel = when (record.responseStage) {
        ResponseStage.PENDING -> "等待发送"
        ResponseStage.SENDING -> "正在发送，等待回应"
        ResponseStage.RECEIVED -> record.modelReply?.model?.takeIf { it.isNotBlank() } ?: "已收到"
        ResponseStage.LOCAL_ONLY -> if (localSummary == null) "本地模式" else "本地提要"
        ResponseStage.FAILED -> "请求失败"
    }
    PebbleText("回应 · $responseLabel", style = MaterialTheme.typography.labelMedium,
        color = if (record.responseStage == ResponseStage.FAILED) PebbleVisuals.Danger else PebbleVisuals.Muted)
    val reply = record.modelReply
    if (reply != null) {
        NoteMarkdown(reply.text, onLinkUnavailable)
    } else if (localSummary != null) {
        NoteMarkdown(localSummary, onLinkUnavailable)
    }
}
