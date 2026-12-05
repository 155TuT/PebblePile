package com.pebblepile.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.pebblepile.android.model.ApiReceipt
import com.pebblepile.android.model.DeletePreview
import com.pebblepile.android.model.DeleteRequest
import com.pebblepile.android.model.DeleteTarget
import com.pebblepile.android.model.DeleteTargetType
import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.service.CoreApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

internal suspend fun noteOperation(action: () -> ApiReceipt): ApiReceipt = try {
    withContext(Dispatchers.IO) { action() }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    ApiReceipt(false, message = "无法访问本地资料库，请重试。")
}

@Composable
internal fun InlineRecordEditor(
    api: CoreApi, record: PebbleRecord, draft: RecordEditDraft, onSaved: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val text = draft.text
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var conflict by remember { mutableStateOf<PebbleRecord?>(null) }
    val length = text.codePointCount(0, text.length)
    val hasContent = text.isNotBlank() || record.noteAttachments.isNotEmpty()
    fun save() {
        if (busy || conflict != null || !hasContent || length > 10_000) return
        busy = true
        scope.launch {
            val result = noteOperation {
                val receipt = api.editRecord(record.id, draft.baseRevision, draft.title, draft.text, draft.operationId)
                if (receipt.success) RecordEditDrafts.finish(record.id, draft.operationId)
                receipt
            }
            busy = false
            if (result.success) onSaved() else {
                conflict = result.currentRecord.takeIf { result.conflict }
                error = result.message
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        PebbleInput(text, { next -> RecordEditDrafts.change(record.id) { it.copy(text = next) } }, "正文", enabled = !busy, showLabel = false,
            errorMessage = if (length > 10_000) "正文最多 10000 个字符" else null)
        error?.let { PebbleFeedback(PebbleFeedbackState.FAILED, detail = it) }
        conflict?.let { latest ->
            PebbleQuote(latest.rawText, source = latest.title.ifBlank { "已保存的正文" })
            PebbleLink("核对后保留我的修改", {
                RecordEditDrafts.change(record.id) { it.copy(title = latest.title, baseRevision = latest.revision) }
                conflict = null
                error = null
            })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PebbleLink("取消", { RecordEditDrafts.finish(record.id, draft.operationId) }, enabled = !busy)
            PebbleLink(if (busy) "保存中…" else "保存修改", ::save,
                enabled = !busy && conflict == null && hasContent && text != record.rawText && length <= 10_000)
        }
    }
}

@Composable
internal fun DeleteRecordDialog(
    api: CoreApi, record: PebbleRecord, detailScope: CoroutineScope, onDismiss: () -> Unit, onDeleted: () -> Unit,
) {
    DeleteNotebookItemDialog(api, DeleteTarget(DeleteTargetType.RECORD, record.id),
        record.title.ifBlank { record.rawText }.notePreview(60), detailScope, onDismiss, onDeleted)
}

@Composable
internal fun DeleteNotebookItemDialog(
    api: CoreApi, target: DeleteTarget, label: String, detailScope: CoroutineScope,
    onDismiss: () -> Unit, onDeleted: () -> Unit,
) {
    var preview by remember { mutableStateOf<DeletePreview?>(null) }
    var requestKey by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var operation by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(api, target, requestKey) {
        val result = noteOperation { api.previewDeleteMemory(target) }
        preview = result.deletePreview
        operation = UUID.randomUUID().toString()
        if (!result.success) error = result.message
    }
    PebbleDialog(
        title = if (target.type == DeleteTargetType.CONVERSATION) "删除这段对话？" else "删除这条记录？",
        danger = true,
        onDismiss = { if (!busy) onDismiss() },
        confirmLabel = if (busy) "删除中…" else "确认删除",
        confirmEnabled = preview != null && !busy,
        onConfirm = {
            val shown = preview ?: return@PebbleDialog
            if (busy) return@PebbleDialog
            busy = true
            // Room can invalidate the detail before the IO call returns. Finish navigation in the screen scope.
            detailScope.launch(Dispatchers.Main.immediate) {
                val result = noteOperation { api.deleteMemory(DeleteRequest(target, shown.previewId, shown.baseRevision, operation)) }
                busy = false
                if (result.success || result.reason == "TARGET_DELETED") onDeleted() else {
                    error = result.message
                    if (result.conflict) preview = null
                }
            }
        },
    ) {
        PebbleText(label)
        val impact = preview?.impact
        if (impact != null) {
            val versions = impact.remove["source_version"] ?: 0
            val subject = if (target.type == DeleteTargetType.CONVERSATION)
                "这段对话中的 ${impact.remove["record"] ?: 0} 条记录" else "这条记录"
            val attachments = impact.remove["attachment"] ?: 0
            val attachmentText = if (attachments > 0) "、${attachments} 个附件" else ""
            PebbleText("${subject}${attachmentText}和 ${versions} 个来源版本将从本机永久删除。")
            val related = impact.affectedRecordIds.size
            if (related > 0) PebbleText("另有 ${related} 条记录使用了这些材料，相关依据或整理结果将撤回。")
            if (impact.invalidate.containsKey("future_condition")) PebbleText("由这条记录设置的长期条件也将移除。")
            val jobs = impact.cancel["job"] ?: 0
            if (jobs > 0) PebbleText("同时取消 ${jobs} 个关联任务。")
        } else if (error == null) {
            PebbleFeedback(PebbleFeedbackState.PROCESSING, detail = "正在核对删除范围")
        }
        error?.let {
            PebbleFeedback(PebbleFeedbackState.FAILED, detail = it)
            if (preview == null) PebbleLink("重新预览", { error = null; requestKey++ })
        }
    }
}
