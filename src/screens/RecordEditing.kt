package com.pebblepile.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
internal fun EditRecordDialog(
    api: CoreApi, record: PebbleRecord, onDismiss: () -> Unit, onSaved: suspend () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var title by rememberSaveable(record.id) {
        mutableStateOf(record.title.ifBlank { if (record.isGoal) record.rawText.notePreview(24) else "" })
    }
    var text by rememberSaveable(record.id) { mutableStateOf(record.rawText) }
    var base by rememberSaveable(record.id) { mutableLongStateOf(record.revision) }
    var operation by rememberSaveable(record.id) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var conflict by remember { mutableStateOf<PebbleRecord?>(null) }
    val length = text.codePointCount(0, text.length)
    PebbleDialog(
        title = "编辑记录",
        onDismiss = { if (!busy) onDismiss() },
        confirmLabel = if (busy) "保存中…" else "保存修改",
        confirmEnabled = !busy && conflict == null && (!record.isGoal || title.isNotBlank()) && text.isNotBlank() && length <= 10_000 &&
            (title.trim() != record.title || text != record.rawText),
        onConfirm = {
            if (busy || conflict != null) return@PebbleDialog
            busy = true
            val id = operation ?: UUID.randomUUID().toString().also { operation = it }
            val submittedTitle = title
            val submittedText = text
            val submittedBase = base
            scope.launch {
                val result = noteOperation { api.editRecord(record.id, submittedBase, submittedTitle, submittedText, id) }
                if (result.success) onSaved() else {
                    busy = false
                    conflict = result.currentRecord.takeIf { result.conflict }
                    error = result.message
                }
            }
        },
    ) {
        PebbleInput(title, { title = it; operation = null }, if (record.isGoal) "事项名称" else "标题（选填）",
            enabled = !busy, kind = PebbleFieldKind.SingleLine)
        PebbleInput(text, { text = it; operation = null }, "正文", enabled = !busy,
            errorMessage = if (length > 10_000) "正文最多 10000 个字符" else null)
        error?.let { PebbleFeedback(PebbleFeedbackState.FAILED, detail = it) }
        conflict?.let { latest ->
            PebbleQuote(latest.rawText, source = latest.title.ifBlank { "已保存的正文" })
            PebbleLink("核对后保留我的修改", {
                base = latest.revision
                operation = null
                conflict = null
                error = null
            })
        }
    }
}

@Composable
internal fun DeleteRecordDialog(
    api: CoreApi, record: PebbleRecord, detailScope: CoroutineScope, onDismiss: () -> Unit, onDeleted: () -> Unit,
) {
    val target = remember(record.id) { DeleteTarget(DeleteTargetType.RECORD, record.id) }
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
        title = "删除这条记录？",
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
        PebbleText(record.title.ifBlank { record.rawText }.notePreview(60))
        val impact = preview?.impact
        if (impact != null) {
            val versions = impact.remove["source_version"] ?: 0
            PebbleText("记录及其 ${versions} 个来源版本将从本机删除，此操作无法撤销。")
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
