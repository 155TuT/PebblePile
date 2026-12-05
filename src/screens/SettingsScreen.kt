package com.pebblepile.android

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.width
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pebblepile.android.algorithm.ProfileMemory
import com.pebblepile.android.algorithm.ProfileSignal
import com.pebblepile.android.model.ConditionSetting
import com.pebblepile.android.model.ItemStatus
import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.model.SourceRef
import com.pebblepile.android.model.TagReviewState
import com.pebblepile.android.service.CoreApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun SettingsHomeScreen(
    settings: PebbleSettings,
    onSettingsChange: (PebbleSettings) -> Unit,
    onOpenMemory: () -> Unit,
    onOpenRules: () -> Unit,
    onOpenData: () -> Unit,
    onOpenApi: () -> Unit,
    onOpenConnectors: () -> Unit,
    onOpenSetup: () -> Unit = {},
) {
    val context = LocalContext.current
    val external = LocalExternalLaunch.current
    var linkError by rememberSaveable { mutableStateOf<String?>(null) }
    fun openUrl(url: String) {
        try {
            external.launch { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        } catch (_: ActivityNotFoundException) {
            linkError = "请在浏览器打开 $url"
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = PebbleVisuals.pageMargin),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SettingsGroup("外观") {
            ColorModeRow(settings.colorMode) { onSettingsChange(settings.copy(colorMode = it)) }
            SettingsControlRow("文字大小", PebbleGlyph.TextSize) { width ->
                var selection by remember(settings.textScale) { mutableStateOf(settings.textScale) }
                PebbleSlider("文字大小", selection.ordinal.toFloat(), {
                    selection = PebbleTextScale.entries[it.roundToInt()]
                }, selection.label, Modifier.width(width), valueRange = 0f..2f, steps = 1,
                    showLabel = false, sliderTag = "text_scale_slider", onValueChangeFinished = {
                        if (selection != settings.textScale) onSettingsChange(settings.copy(textScale = selection))
                    })
            }
        }
        SettingsGroup("记忆") {
            PebbleSettingsRow("记忆与偏好", PebbleGlyph.Memory, onClick = onOpenMemory)
            PebbleSettingsRow("标签与规则", PebbleGlyph.Tag, onClick = onOpenRules)
            PebbleSettingsRow("本地数据", PebbleGlyph.Sources, onClick = onOpenData)
        }
        SettingsGroup("连接") {
            PebbleSettingsRow("API 接入", PebbleGlyph.Model, onClick = onOpenApi)
            PebbleSettingsRow("连接器", PebbleGlyph.Connection, onClick = onOpenConnectors)
        }
        SettingsGroup("关于") {
            PebbleSettingsRow("配置向导", PebbleGlyph.Info, onClick = onOpenSetup)
            PebbleSettingsRow("项目地址", PebbleGlyph.GitHub, detail = PROJECT_URL, onClick = { openUrl(PROJECT_URL) })
            PebbleSettingsRow("版权与许可", PebbleGlyph.Info,
                detail = "© 2026 155TuT · MIT\n霞鹜文楷 · SIL OFL 1.1\nIconoir 图标 · MIT\nLobeHub Icons · MIT\nCommonMark · BSD-2-Clause")
        }
        linkError?.let { PebbleText(it, color = PebbleVisuals.Danger) }
        Spacer(Modifier.height(8.dp))
    }
}

private const val PROJECT_URL = "https://github.com/155TuT/PebblePile"

@Composable
private fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PebbleText(title, color = PebbleVisuals.Muted, style = MaterialTheme.typography.labelLarge)
        Column(Modifier.fillMaxWidth().pebbleSurface(Relief.Flat, 24.dp, PebbleVisuals.Content)
            .padding(vertical = 8.dp), content = content)
    }
}

private data class MemoryOverview(
    val records: List<PebbleRecord>,
    val future: ConditionSetting?,
    val futureConversationId: String?,
    val signals: List<ProfileSignal>,
    val sources: Map<SourceRef, PebbleRecord>,
)

@Composable
internal fun MemorySettingsScreen(api: CoreApi, onOpenRecord: (String, String) -> Unit) {
    SettingsContent(api, load = {
        val records = api.queryRecords().records
        val future = records.firstOrNull()?.let { api.queryContext(it.id)?.futureCondition }
        MemoryOverview(
            records.filter { !it.currentGoalCondition.isNullOrBlank() }, future,
            records.find { it.id == future?.recordId }?.conversationId,
            ProfileMemory.signals(records.asReversed()),
            records.mapNotNull { record -> record.bodySource?.let { it to record } }.toMap(),
        )
    }) { memory ->
        memory.signals.forEach { signal ->
            PebbleCard {
                PebbleText(signal.name, style = MaterialTheme.typography.titleMedium)
                PebbleText("${signal.dimension} · ${signal.scope} · ${profileDirectionLabel(signal.direction)}")
                PebbleText("${signal.status} · 支持分 ${signal.score}/100", color = PebbleVisuals.Muted)
                signal.evidence.forEach { evidence ->
                    val record = memory.sources[evidence.source]
                    if (record != null) PebbleListRow(
                        label = evidence.quote, detail = "查看原话 v${evidence.source.sourceVersion}",
                        icon = PebbleGlyph.Sources, onClick = { onOpenRecord(record.conversationId, record.id) },
                    )
                }
            }
        }
        memory.future?.let { preference ->
            PebbleCard {
                PebbleListRow("长期条件", detail = preference.text, icon = PebbleGlyph.Memory,
                    onClick = memory.futureConversationId?.let { thread -> { onOpenRecord(thread, preference.recordId) } })
            }
        }
        memory.records.forEach { record ->
            PebbleCard {
                PebbleListRow(
                    label = record.title.ifBlank { record.rawText.take(24) },
                    detail = record.currentGoalCondition,
                    value = "仅本次",
                    icon = PebbleGlyph.Memory,
                    onClick = { onOpenRecord(record.conversationId, record.id) },
                )
            }
        }
        if (memory.future == null && memory.records.isEmpty() && memory.signals.isEmpty()) {
            PebbleText("可复用的画像和已保存的条件会显示在这里。", color = PebbleVisuals.Muted)
        }
    }
}

@Composable
internal fun TagRulesScreen(api: CoreApi, onOpenRecord: (String, String) -> Unit) {
    SettingsContent(api, load = { api.queryRecords().records }) { records ->
        val tagged = records.filter { it.tags.isNotEmpty() }
        if (tagged.isEmpty()) PebbleText("还没有可核对的标签。", color = PebbleVisuals.Muted)
        tagged.forEach { record ->
            PebbleCard {
                PebbleListRow(record.title.ifBlank { record.rawText.notePreview(24) }, value = "回到原话",
                    icon = PebbleGlyph.Sources, onClick = { onOpenRecord(record.conversationId, record.id) })
                record.tags.forEach { tag ->
                    val state = if (tag.excluded) "已排除" else tag.reviewState.label
                    PebbleTag(
                        label = tag.name,
                        origin = if (tag.profile == null) "笔记主题" else "画像判断",
                        needsReview = !tag.excluded && tag.reviewState == TagReviewState.NEEDS_REVIEW,
                    )
                    PebbleText("$state · ${tag.sourceQuote}", color = PebbleVisuals.Muted)
                }
            }
        }
    }
}

private data class DataSummary(val records: Int, val sources: Int, val byStatus: Map<ItemStatus, Int>)

@Composable
internal fun DataManagementScreen(api: CoreApi) {
    val context = LocalContext.current
    val external = LocalExternalLaunch.current
    SettingsContent(api, load = {
        val records = api.queryRecords().records
        DataSummary(records.size, records.sumOf { api.getRecordDetail(it.id)?.sources?.size ?: 0 },
            records.filter { it.isGoal }.groupingBy { it.itemStatus }.eachCount())
    }) { summary ->
        PebbleCard {
            PebbleListRow("本地记录", value = summary.records.toString(), icon = PebbleGlyph.Library)
            PebbleListRow("来源版本", value = summary.sources.toString(), icon = PebbleGlyph.Sources)
        }
        PebbleText("摘要包含记录数、来源版本数和各事项状态的数量。", color = PebbleVisuals.Muted)
        PebbleButton(
            "分享本地数据摘要",
            onClick = {
                val statuses = JSONObject().apply { summary.byStatus.forEach { (status, count) -> put(status.name, count) } }
                val payload = JSONObject().put("exportedRecords", summary.records)
                    .put("sourceVersions", summary.sources).put("statusCounts", statuses)
                val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, payload.toString(2))
                external.launch { context.startActivity(Intent.createChooser(intent, "分享 PebblePile 数据摘要")) }
            },
            icon = PebbleGlyph.Export,
        )
    }
}

@Composable
private fun <T : Any> SettingsContent(api: CoreApi, load: () -> T, content: @Composable (T) -> Unit) {
    var value by remember(api) { mutableStateOf<T?>(null) }
    var error by remember(api) { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(api, attempt) {
        error = null
        try {
            api.observeLibraryChanges().collect { value = withContext(Dispatchers.IO) { load() } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "读取失败"
        }
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = PebbleVisuals.pageMargin),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        val problem = error
        val loaded = value
        when {
            loaded != null -> content(loaded)
            problem != null -> {
                PebbleText(problem, color = PebbleVisuals.Danger)
                PebbleButton("重新读取", { attempt++ }, style = PebbleButtonStyle.Secondary)
            }
            else -> PebbleText("正在读取", color = PebbleVisuals.Muted)
        }
        Spacer(Modifier.height(24.dp))
    }
}
