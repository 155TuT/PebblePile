package com.pebblepile.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pebblepile.android.algorithm.ProfileMemory
import com.pebblepile.android.algorithm.ProfileSignal
import com.pebblepile.android.model.*
import com.pebblepile.android.service.CoreApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class NotebookPanel { Memory, Tags, Data }

@Composable
internal fun ManagementButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    PebbleButton(label, onClick, modifier, style = PebbleButtonStyle.Secondary, enabled = enabled)
}

private data class MemoryOverview(
    val records: List<PebbleRecord>,
    val future: ConditionSetting?,
    val signals: List<ProfileSignal>,
    val sources: Map<SourceRef, PebbleRecord>,
)

private fun PebbleRecord.heading() = title.ifBlank { rawText.notePreview(32) }

@Composable
internal fun MemorySettingsScreen(
    api: CoreApi, onOpenRecord: (String, String) -> Unit, focusedRecordId: String? = null,
    onOpenTags: (String) -> Unit = {},
) {
    var focus by rememberSaveable(focusedRecordId) { mutableStateOf(focusedRecordId) }
    Dashboard(api, focus, load = {
        val records = api.queryRecords().records
        MemoryOverview(records, records.firstOrNull()?.let { api.queryContext(it.id)?.futureCondition },
            ProfileMemory.signals(records.asReversed()),
            records.mapNotNull { record -> record.bodySource?.let { it to record } }.toMap())
    }) { memory ->
        val selected = memory.records.find { it.id == focus }
        val signals = memory.signals.filter { signal ->
            selected == null || signal.evidence.any { it.source == selected.bodySource }
        }
        val future = memory.future?.takeIf { selected == null || it.recordId == selected.id }
        val goals = memory.records.filter { !it.currentGoalCondition.isNullOrBlank() && (selected == null || it == selected) }
        selected?.let { record -> item("focus") {
            FocusedRecord(record, onOpenRecord, { focus = null })
            PebbleButton("核对这条笔记的标签", { onOpenTags(record.id) }, style = PebbleButtonStyle.Secondary, icon = PebbleGlyph.Tag)
        } }
        item("chart") {
            PebbleCard {
                MetricRow("可复用画像", signals.size)
                CountBar("已确认", signals.count { it.status == "已确认" }, signals.size, PebbleVisuals.Moss)
                CountBar("高置信推测", signals.count { it.status == "高置信推测" }, signals.size, PebbleVisuals.Info)
            }
        }
        items(signals, key = { "signal-${it.dimension.length}:${it.dimension}${it.scope}" }) { signal ->
            PebbleCard {
                PebbleText(signal.name, style = MaterialTheme.typography.titleMedium)
                PebbleText("${signal.scope} · ${profileDirectionLabel(signal.direction)} · ${signal.status}", color = PebbleVisuals.Muted)
                CountBar("支持分", signal.score, 100, PebbleVisuals.Moss, suffix = "/100")
                signal.evidence.forEach { evidence ->
                    memory.sources[evidence.source]?.let { record ->
                        PebbleSettingsRow(evidence.quote, PebbleGlyph.Sources, detail = "原话 v${evidence.source.sourceVersion}",
                            onClick = { onOpenRecord(record.conversationId, record.id) })
                    }
                }
            }
        }
        if (future != null) item("future") {
            val record = memory.records.find { it.id == future.recordId }
            PebbleCard { PebbleSettingsRow("长期条件", PebbleGlyph.Memory, detail = future.text,
                onClick = record?.let { { onOpenRecord(it.conversationId, it.id) } }) }
        }
        items(goals, key = { "goal-${it.id}" }) { record ->
            PebbleCard { PebbleSettingsRow(record.currentGoalCondition.orEmpty(), PebbleGlyph.Tasks, detail = "仅本次 · ${record.heading()}",
                onClick = { onOpenRecord(record.conversationId, record.id) }) }
        }
        if (signals.isEmpty() && goals.isEmpty() && future == null) item {
            PebbleText("确认一条画像判断，之后的建议就能参考它。", color = PebbleVisuals.Muted)
        }
    }
}

@Composable
internal fun TagRulesScreen(
    api: CoreApi, onOpenRecord: (String, String) -> Unit, focusedRecordId: String? = null,
    onMessage: (String, PebbleFeedbackState) -> Unit = { _, _ -> },
) {
    var focus by rememberSaveable(focusedRecordId) { mutableStateOf(focusedRecordId) }
    var pendingOnly by rememberSaveable { mutableStateOf(false) }
    val selected = focus
    if (selected != null) {
        RecordManagementPane(api, selected, NotebookPanel.Tags, onOpenRecord, onMessage) { focus = null }
    } else Dashboard(api, focus, load = { api.queryRecords().records }) { records ->
        val tags = records.flatMap { it.tags }
        item("overview") {
            PebbleCard {
                MetricRow("笔记标签", tags.size)
                CountBar("待核对", tags.count { it.pendingReview() }, tags.size, PebbleVisuals.Warning)
                CountBar("已确认", tags.count { !it.excluded && it.reviewState == TagReviewState.CONFIRMED }, tags.size, PebbleVisuals.Moss)
                CountBar("自动整理", tags.count { !it.excluded && it.reviewState == TagReviewState.AUTO && it.profile == null }, tags.size, PebbleVisuals.Info)
                CountBar("已排除", tags.count { it.excluded }, tags.size, PebbleVisuals.Muted)
            }
        }
        item("filter") { PebbleSegmented(listOf("全部笔记", "待核对"), if (pendingOnly) 1 else 0, { pendingOnly = it == 1 }) }
        val shown = if (pendingOnly) records.filter { r -> r.tags.any { it.pendingReview() } } else records
        items(shown, key = { "r-${it.id}" }) { record ->
            val count = record.tags.size
            val pending = record.tags.count { it.pendingReview() }
            PebbleSettingsRow(record.heading(), PebbleGlyph.Tag,
                detail = if (pending > 0) "$pending 条待核对 · 共 $count 个标签" else "$count 个标签",
                onClick = { focus = record.id })
        }
        if (shown.isEmpty()) item { PebbleText(if (pendingOnly) "待核对 0 条" else "写下第一条笔记后，可以在这里核对标签。", color = PebbleVisuals.Muted) }
    }
    BackHandler(enabled = focusedRecordId == null && focus != null) { focus = null }
}

private fun RecordTag.pendingReview() = !excluded && (reviewState == TagReviewState.NEEDS_REVIEW ||
    (profile != null && reviewState == TagReviewState.AUTO))

@Composable
internal fun DataManagementScreen(
    api: CoreApi, focusedRecordId: String? = null, onOpenRecord: (String, String) -> Unit = { _, _ -> },
    onMessage: (String, PebbleFeedbackState) -> Unit = { _, _ -> },
) {
    val export = rememberNoteExport(api, onMessage)
    var focus by rememberSaveable(focusedRecordId) { mutableStateOf(focusedRecordId) }
    val selected = focus
    if (selected != null) {
        RecordManagementPane(api, selected, NotebookPanel.Data, onOpenRecord, onMessage, onExport = export) { focus = null }
    } else Dashboard(api, focus, load = api::queryNotebookData) { data ->
        val records = data.records
        item("totals") {
            PebbleCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { MetricRow("本地笔记", records.size) }
                    PebbleIconButton(PebbleGlyph.Export, "导出全部笔记", { export(null) }, style = PebbleIconButtonStyle.Plain,
                        enabled = records.isNotEmpty())
                }
                val imported = records.count { ProfileMemory.foreign(it.captureMethod) }
                CountBar("直接记录", records.size - imported, records.size, PebbleVisuals.Moss)
                CountBar("外部材料", imported, records.size, PebbleVisuals.Info)
                MetricRow("对话", records.distinctBy { it.conversationId }.size)
                MetricRow("来源版本", data.sourceVersionCount)
            }
        }
        items(records, key = { "r-${it.id}" }) { record ->
            PebbleSettingsRow(record.heading(), PebbleGlyph.Sources, detail = record.capturedAt.take(10),
                onClick = { focus = record.id })
        }
    }
    BackHandler(enabled = focusedRecordId == null && focus != null) { focus = null }
}

@Composable
private fun RecordManagementPane(
    api: CoreApi, recordId: String, panel: NotebookPanel, onOpenRecord: (String, String) -> Unit,
    onMessage: (String, PebbleFeedbackState) -> Unit, onExport: ((PebbleRecord) -> Unit)? = null, onClear: () -> Unit,
) {
    key(recordId) {
        Column(Modifier.fillMaxSize().testTag("notebook_dashboard").verticalScroll(rememberScrollState())
            .padding(horizontal = PebbleVisuals.pageMargin, vertical = 8.dp)) {
            RecordMemoryContent(api, recordId, onMessage, panel, onDeleted = onClear) { record ->
                FocusedRecord(record, onOpenRecord, onClear, onExport?.let { action -> { action(record) } })
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun MetricRow(label: String, value: Int) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        PebbleText(label, Modifier.weight(1f))
        PebbleText(value.toString(), style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
private fun CountBar(label: String, value: Int, total: Int, ink: Color, suffix: String = "") {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth()) {
            PebbleText(label, Modifier.weight(1f), color = PebbleVisuals.Muted, style = MaterialTheme.typography.labelMedium)
            PebbleText("$value$suffix", style = MaterialTheme.typography.labelMedium)
        }
        Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(PebbleVisuals.SurfaceMuted)) {
            if (value > 0 && total > 0) Box(Modifier.fillMaxWidth((value.toFloat() / total).coerceIn(0f, 1f))
                .fillMaxHeight().clip(CircleShape).background(ink))
        }
    }
}

@Composable
private fun FocusedRecord(record: PebbleRecord, onOpenRecord: (String, String) -> Unit, onClear: () -> Unit,
    onExport: (() -> Unit)? = null,
) {
    PebbleCard(Modifier.testTag("focused_${record.id}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                PebbleText(record.heading(), style = MaterialTheme.typography.titleMedium)
                PebbleText(record.capturedAt.take(10), color = PebbleVisuals.Muted)
            }
            if (onExport != null) PebbleIconButton(PebbleGlyph.Export, "导出这条笔记", onExport, style = PebbleIconButtonStyle.Plain)
            PebbleIconButton(PebbleGlyph.Chat, "回到原话", { onOpenRecord(record.conversationId, record.id) },
                style = PebbleIconButtonStyle.Plain)
            PebbleIconButton(PebbleGlyph.Close, "查看全部笔记", onClear, style = PebbleIconButtonStyle.Plain)
        }
    }
}

@Composable
private fun <T : Any> Dashboard(api: CoreApi, focus: String?, load: () -> T, content: LazyListScope.(T) -> Unit) {
    var value by remember(api) { mutableStateOf<T?>(null) }
    var error by remember(api) { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val loader by rememberUpdatedState(load)
    LaunchedEffect(api, attempt) {
        error = false
        try {
            api.observeLibraryChanges().collect {
                val read = loader
                value = withContext(Dispatchers.IO) { read() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { error = true }
    }
    val listState = key(focus) { rememberLazyListState() }
    LazyColumn(Modifier.fillMaxSize().testTag("notebook_dashboard"), state = listState, contentPadding = PaddingValues(
        start = PebbleVisuals.pageMargin, end = PebbleVisuals.pageMargin, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val loaded = value
        when {
            error -> item { PebbleFeedback(PebbleFeedbackState.FAILED, detail = "暂时无法读取笔记", onRetry = { attempt++ }) }
            loaded != null -> content(loaded)
            else -> item { PebbleText("正在读取", color = PebbleVisuals.Muted) }
        }
    }
}
