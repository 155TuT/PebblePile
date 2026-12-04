package com.pebblepile.android

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Row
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
import com.pebblepile.android.model.ConditionSetting
import com.pebblepile.android.model.ItemStatus
import com.pebblepile.android.model.PebbleRecord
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
) {
    val context = LocalContext.current
    var scaleExpanded by rememberSaveable { mutableStateOf(false) }
    val external = LocalExternalLaunch.current
    var licenseOpen by rememberSaveable { mutableStateOf(false) }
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
            if (scaleExpanded) {
                PebbleText("文字大小", style = MaterialTheme.typography.labelMedium)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    PebbleSlider("文字大小", settings.textScale.ordinal.toFloat(), {
                        onSettingsChange(settings.copy(textScale = PebbleTextScale.entries[it.roundToInt()]))
                    }, settings.textScale.label, Modifier.weight(1f), valueRange = 0f..2f, steps = 1,
                        showLabel = false, sliderTag = "text_scale_slider")
                    PebbleLink(settings.textScale.label, { scaleExpanded = false }, actionLabel = "收起文字大小")
                }
            } else {
                PebbleListRow(label = "文字大小", value = settings.textScale.label, icon = PebbleGlyph.Appearance,
                    onClick = { scaleExpanded = true })
            }
        }
        SettingsGroup("记忆") {
            PebbleListRow("记忆与偏好", icon = PebbleGlyph.Memory, onClick = onOpenMemory)
            PebbleListRow("标签与规则", icon = PebbleGlyph.Tag, onClick = onOpenRules)
            PebbleListRow("本地数据", icon = PebbleGlyph.Sources, onClick = onOpenData)
        }
        SettingsGroup("连接") {
            PebbleListRow("API 接入", icon = PebbleGlyph.Model, onClick = onOpenApi)
            PebbleListRow("连接器", icon = PebbleGlyph.Connection, onClick = onOpenConnectors)
        }
        SettingsGroup("关于") {
            PebbleListRow("项目地址", icon = PebbleGlyph.Connection, onClick = { openUrl(PROJECT_URL) })
            PebbleListRow("版权与许可", icon = PebbleGlyph.Info, onClick = { licenseOpen = true })
        }
        linkError?.let { PebbleText(it, color = PebbleVisuals.Danger) }
        Spacer(Modifier.height(8.dp))
    }
    if (licenseOpen) {
        PebbleSheet("版权与许可", { licenseOpen = false }) {
            PebbleText("Copyright © 2026 155TuT")
            PebbleLink("MIT License", { openUrl("$PROJECT_URL/blob/main/LICENSE") })
            PebbleLink("霞鹜文楷与字体许可", { openUrl("$PROJECT_URL/blob/main/assets/fonts/README.md") })
            PebbleLink("Iconoir 图标与许可", { openUrl("$PROJECT_URL/blob/main/assets/icons/SOURCES.md") })
        }
    }
}

private const val PROJECT_URL = "https://github.com/155TuT/PebblePile"

@Composable
private fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PebbleText(title, color = PebbleVisuals.Muted, style = MaterialTheme.typography.labelLarge)
        Column(Modifier.fillMaxWidth().pebbleSurface(Relief.Flat, 24.dp, PebbleVisuals.Content)
            .padding(horizontal = 16.dp, vertical = 8.dp), content = content)
    }
}

private data class MemoryOverview(
    val records: List<PebbleRecord>,
    val future: ConditionSetting?,
    val futureConversationId: String?,
)

@Composable
internal fun MemorySettingsScreen(api: CoreApi, onOpenRecord: (String, String) -> Unit) {
    SettingsContent(api, load = {
        val records = api.queryRecords().records
        val future = records.firstOrNull()?.let { api.queryContext(it.id)?.futureCondition }
        MemoryOverview(
            records.filter { !it.currentGoalCondition.isNullOrBlank() }, future,
            records.find { it.id == future?.recordId }?.conversationId,
        )
    }) { memory ->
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
        if (memory.future == null && memory.records.isEmpty()) {
            PebbleText("还没有保存条件。", color = PebbleVisuals.Muted)
        }
    }
}

@Composable
internal fun TagRulesScreen(api: CoreApi) {
    SettingsContent(api, load = { api.queryRecords().records }) { records ->
        val tagged = records.filter { record -> record.tags.any { !it.excluded } }
        if (tagged.isEmpty()) PebbleText("还没有生效的标签。", color = PebbleVisuals.Muted)
        tagged.forEach { record ->
            PebbleCard {
                PebbleText(record.title.ifBlank { record.rawText.take(24) }, style = MaterialTheme.typography.titleMedium)
                record.tags.filterNot { it.excluded }.forEach { tag ->
                    PebbleTag(
                        label = tag.name,
                        origin = tag.algorithmVersion,
                        needsReview = tag.reviewState == TagReviewState.NEEDS_REVIEW,
                    )
                    PebbleText("${tag.reviewState.label} · ${tag.sourceQuote}", color = PebbleVisuals.Muted)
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
            value = withContext(Dispatchers.IO) { load() }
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
