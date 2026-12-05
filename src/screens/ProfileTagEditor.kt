package com.pebblepile.android

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.model.RecordTag
import com.pebblepile.android.model.SourceRef
import com.pebblepile.android.service.CoreApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

internal fun profileDirectionLabel(direction: String): String = when (direction) {
    "prefer" -> "倾向"
    "avoid" -> "回避"
    "neutral" -> "收回原判断"
    else -> direction
}

internal fun profileBasisLabel(basis: String): String = when (basis) {
    "explicit" -> "本人表态"
    "behavior" -> "行为线索"
    "hypothesis" -> "间接推测"
    "withdrawal" -> "撤回"
    else -> basis
}

private fun String.points() = codePointCount(0, length)

@Composable
internal fun ProfileTagEditor(
    api: CoreApi,
    record: PebbleRecord,
    source: SourceRef,
    baseRevision: Long,
    tagId: String?,
    initial: RecordTag?,
    onDismiss: () -> Unit,
    onSaved: (String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(initial?.name.orEmpty()) }
    var dimension by rememberSaveable { mutableStateOf(initial?.profile?.dimension.orEmpty()) }
    var scope by rememberSaveable { mutableStateOf(initial?.profile?.scope ?: "一般") }
    var direction by rememberSaveable { mutableStateOf(initial?.profile?.direction ?: "prefer") }
    var quote by rememberSaveable {
        mutableStateOf(initial?.sourceQuote ?: record.rawText.takeIf { it.points() <= 200 }.orEmpty())
    }
    var rawOpen by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var conflict by remember { mutableStateOf(false) }
    val operationId = rememberSaveable(name, dimension, scope, direction, quote) { UUID.randomUUID().toString() }
    val coroutine = rememberCoroutineScope()
    val directions = listOf("prefer", "avoid", "neutral")
    val current = record.bodySource == source && (tagId == null || initial?.id == tagId)
    val quoteError = when {
        quote.points() > 200 -> "引文最多 200 字。"
        quote.isNotBlank() && !record.rawText.contains(quote.trim()) -> "请使用本条笔记中连续的一段原话。"
        else -> null
    }
    val canSave = current && !busy && !conflict && name.trim().points() in 1..80 &&
        dimension.trim().points() in 1..32 && scope.trim().points() in 1..48 &&
        direction in directions && quote.isNotBlank() && quoteError == null
    PebbleDialog(
        title = if (tagId == null) "补充画像判断" else "修订画像判断",
        wide = true, onDismiss = { if (!busy) onDismiss() },
        confirmLabel = if (busy) "正在保存" else "保存并确认", confirmEnabled = canSave,
        onConfirm = {
            if (!canSave) return@PebbleDialog
            busy = true
            error = null
            coroutine.launch {
                try {
                    val receipt = withContext(Dispatchers.IO) {
                        api.saveProfileTag(record.id, source, tagId, name.trim(), quote.trim(),
                            dimension.trim(), scope.trim(), direction, baseRevision, operationId)
                    }
                    if (receipt.success) onSaved(receipt.message) else {
                        conflict = receipt.conflict
                        error = receipt.message
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    error = "暂时无法保存，可以重试。"
                } finally {
                    busy = false
                }
            }
        },
    ) {
        if (!current || conflict) PebbleFeedback(PebbleFeedbackState.REVIEW, detail = "来源或记录已更新，请关闭后重新核对。")
        error?.takeIf { it.isNotBlank() }?.let { PebbleFeedback(PebbleFeedbackState.FAILED, detail = it) }
        initial?.profile?.let { old ->
            if (old.mechanism != null || old.alternative != null || !old.historyEvidence.isNullOrEmpty()) {
                PebbleText("修订后，这条判断以你选的本条原话和本人确认为依据。", color = PebbleVisuals.Muted)
            }
        }
        PebbleInput(name, { name = it }, "对我的判断", enabled = !busy, kind = PebbleFieldKind.SingleLine,
            placeholder = "例如：先看结论，再看详细理由", errorMessage = "判断最多 80 字。".takeIf { name.trim().points() > 80 })
        PebbleInput(dimension, { dimension = it }, "画像维度", enabled = !busy,
            kind = PebbleFieldKind.SingleLine, placeholder = "例如：沟通·先看结论",
            errorMessage = "维度最多 32 字。".takeIf { dimension.trim().points() > 32 })
        PebbleInput(scope, { scope = it }, "适用条件", enabled = !busy, kind = PebbleFieldKind.SingleLine,
            placeholder = "例如：工作日开会", errorMessage = "条件最多 48 字。".takeIf { scope.trim().points() > 48 })
        PebbleText("判断方向", style = MaterialTheme.typography.labelMedium)
        PebbleSegmented(directions.map(::profileDirectionLabel), directions.indexOf(direction),
            { direction = directions[it] }, enabled = !busy)
        ManagementButton(if (rawOpen) "收起原话" else "查看原话 v${source.sourceVersion}", { rawOpen = !rawOpen }, enabled = !busy)
        if (rawOpen && current) SelectionContainer { PebbleText(record.rawText) }
        PebbleInput(quote, { quote = it }, "依据原话", enabled = !busy,
            placeholder = "粘贴或输入一段原话", errorMessage = quoteError)
    }
}
