package com.pebblepile.android

import android.os.Build
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.pebblepile.android.algorithm.NotebookIntelligence
import com.pebblepile.android.algorithm.ProfileMemory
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
    onManage: (NotebookPanel, String) -> Unit = { _, _ -> },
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
    var showRelated by rememberSaveable(record.id) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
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
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val summary = localSummary(record)
            val reply = record.modelReply
            val body = reply?.text ?: summary
            if (body != null) Box(Modifier.fillMaxWidth(.88f)) {
                NoteMarkdown(body) { onMessage("找不到能打开链接的应用", PebbleFeedbackState.FAILED) }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val response = when (record.responseStage) {
                        ResponseStage.PENDING -> "等待发送"
                        ResponseStage.SENDING -> "正在回应"
                        ResponseStage.RECEIVED -> reply?.model?.takeIf { it.isNotBlank() } ?: "已收到"
                        ResponseStage.LOCAL_ONLY -> if (summary == null) "本地模式" else "本地提要"
                        ResponseStage.FAILED -> "请求失败"
                    }
                    val memory = when (record.memoryStage) {
                        MemoryStage.WAITING -> "等待回应"
                        MemoryStage.PROCESSING -> "正在整理"
                        MemoryStage.WRITTEN -> "已整理"
                        MemoryStage.FAILED -> "整理失败"
                    }
                    TurnStatus("回应 · $response", when (record.responseStage) {
                        ResponseStage.PENDING, ResponseStage.LOCAL_ONLY -> DotState.Idle
                        ResponseStage.SENDING -> DotState.Busy
                        ResponseStage.RECEIVED -> DotState.Done
                        ResponseStage.FAILED -> DotState.Error
                    })
                    TurnStatus("记忆 · $memory", when (record.memoryStage) {
                        MemoryStage.WAITING -> DotState.Idle
                        MemoryStage.PROCESSING -> DotState.Busy
                        MemoryStage.WRITTEN -> DotState.Done
                        MemoryStage.FAILED -> DotState.Error
                    })
                }
                if (body != null) PebbleIconButton(PebbleGlyph.Copy, "复制回应", { copyOriginal(body) },
                    style = PebbleIconButtonStyle.Plain)
                Box {
                    PebbleIconButton(PebbleGlyph.More, "笔记操作", { menu = true },
                        Modifier.testTag("memory_${record.id}"), style = PebbleIconButtonStyle.Plain)
                    PebbleMenu(menu, { menu = false }, listOf(
                        PebbleMenuAction("核对标签", { menu = false; onManage(NotebookPanel.Tags, record.id) }, PebbleGlyph.Tag),
                        PebbleMenuAction("查看画像", { menu = false; onManage(NotebookPanel.Memory, record.id) }, PebbleGlyph.Memory),
                        PebbleMenuAction("管理原文", { menu = false; onManage(NotebookPanel.Data, record.id) }, PebbleGlyph.Sources),
                        PebbleMenuAction(if (showRelated) "收起相关笔记" else "相关笔记", {
                            menu = false; showRelated = !showRelated
                        }, PebbleGlyph.Library),
                    ))
                }
            }
            val retry = when {
                record.responseStage == ResponseStage.FAILED -> "重试回应"
                record.memoryStage == MemoryStage.FAILED -> "重试整理"
                modelEnabled && record.responseStage == ResponseStage.LOCAL_ONLY && record.memoryStage == MemoryStage.WRITTEN -> "生成模型回应"
                else -> null
            }
            if (retry != null) {
                (requestError ?: record.processingError)?.takeIf { it.isNotBlank() }?.let {
                    PebbleText(it, color = PebbleVisuals.Danger, style = MaterialTheme.typography.bodyMedium)
                }
                PebbleButton(retry, ::request, style = PebbleButtonStyle.Secondary,
                    icon = if (retry == "生成模型回应") PebbleGlyph.Model else PebbleGlyph.Retry, enabled = !requesting)
            }
            if (showRelated) {
                var related by remember(relatedIndex, record.id) { mutableStateOf<List<RelatedNote>?>(null) }
                LaunchedEffect(relatedIndex, record.id) {
                    related = withContext(Dispatchers.Default) { relatedIndex.value.forRecord(record.id) }
                }
                related?.let { matches ->
                    if (matches.isEmpty()) PebbleText("还没有相关笔记", color = PebbleVisuals.Muted)
                    matches.forEach { match ->
                        PebbleListRow(match.title.notePreview(36), Modifier.testTag("related_${record.id}_${match.recordId}"),
                            icon = PebbleGlyph.Chat, detail = match.reason, onClick = { onOpen(match.recordId) })
                    }
                }
            }
        }
    }
}

private enum class DotState { Idle, Busy, Done, Error }

@Composable
private fun TurnStatus(label: String, state: DotState) {
    val color = when (state) {
        DotState.Idle -> PebbleVisuals.Muted
        DotState.Busy -> PebbleVisuals.ProcessingDot
        DotState.Done -> PebbleVisuals.Success
        DotState.Error -> PebbleVisuals.Danger
    }
    val scale = if (state == DotState.Busy) {
        val animation = rememberInfiniteTransition(label = "处理进度")
        animation.animateFloat(.75f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "呼吸").value
    } else 1f
    Row(Modifier.semantics(mergeDescendants = true) {
        if (state == DotState.Done) stateDescription = "已完成"
    }, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Spacer(Modifier.size(8.dp).scale(scale).background(color, CircleShape))
        PebbleText(label, color = PebbleVisuals.Muted, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun localSummary(record: PebbleRecord): String? {
    return remember(record.responseStage, record.rawText) {
        if (record.responseStage == ResponseStage.LOCAL_ONLY) {
            NotebookIntelligence.summary(record.rawText).takeUnless {
                it == record.rawText.trim().trimEnd('。', '！', '？', '!', '?').trimEnd()
            }
        } else null
    }
}
