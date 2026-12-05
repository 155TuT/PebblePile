package com.pebblepile.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.pebblepile.android.model.CapturedSource
import com.pebblepile.android.model.ClaimEvidence
import com.pebblepile.android.model.RecordTag
import com.pebblepile.android.model.SourceRef
import com.pebblepile.android.service.CoreApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun TagReviewSheet(
    api: CoreApi,
    recordId: String,
    bodySource: SourceRef?,
    tag: RecordTag,
    onDismiss: () -> Unit,
    actions: @Composable (evidenceValid: Boolean) -> Unit,
) {
    val claim = tag.profile
    val current = tag.sourceRef?.let { ClaimEvidence(it, tag.sourceQuote) }
    val history = claim?.historyEvidence.orEmpty()
    val citations = listOfNotNull(current) + history
    var sources by remember(recordId, tag) { mutableStateOf<Map<SourceRef, CapturedSource>?>(null) }
    var inspection by rememberSaveable(recordId, tag.id) { mutableStateOf<Int?>(null) }
    LaunchedEffect(api, recordId, tag) {
        try {
            api.observeLibraryChanges().collect {
                sources = withContext(Dispatchers.IO) {
                    val detail = api.getRecordDetail(recordId)
                    if (detail == null || tag !in detail.record.tags) emptyMap()
                    else detail.sources.associateBy { it.ref }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            sources = emptyMap()
        }
    }
    fun verified(citation: ClaimEvidence): CapturedSource? =
        sources?.get(citation.source)?.takeIf { citation.quote.isNotBlank() && it.text.contains(citation.quote) }
    val allValid = current != null && current.source == bodySource && citations.all { verified(it) != null }
    val selected = inspection?.let(citations::getOrNull)
    if (selected != null) {
        PebbleSheet("依据原文", onDismiss = { inspection = null }) {
            val source = verified(selected)
            if (source == null) {
                PebbleText("这段引文的来源已变更或无法读取。", color = PebbleVisuals.Warning)
            } else {
                val start = source.text.indexOf(selected.quote)
                PebbleText("${source.capturedAt} · 原话版本 v${source.ref.sourceVersion}", color = PebbleVisuals.Muted)
                PebbleQuote(highlightedSource(source.text, start until start + selected.quote.length))
            }
            ManagementButton("返回判断依据", { inspection = null })
        }
        return
    }
    key(tag.id) {
        PebbleSheet(if (claim == null) "标签依据" else "核实画像判断", onDismiss = onDismiss) {
            PebbleText(tag.name, style = MaterialTheme.typography.titleMedium)
            val state = if (tag.excluded) "已排除" else tag.reviewState.label
            if (claim != null) {
                PebbleText("${claim.dimension} · ${claim.scope} · ${profileDirectionLabel(claim.direction)}")
                PebbleText("${profileBasisLabel(claim.basis)} · $state", color = PebbleVisuals.Muted)
            } else PebbleText(state, color = PebbleVisuals.Muted)
            PebbleText(tag.algorithmVersion, color = PebbleVisuals.Muted, style = MaterialTheme.typography.bodySmall)
            if (current == null) PebbleText("这条旧标签尚待核对来源版本", color = PebbleVisuals.Muted)
            if (sources == null && citations.isNotEmpty()) {
                PebbleText("正在读取来源版本")
            } else {
                citations.forEachIndexed { i, citation ->
                    val earlier = i >= (if (current == null) 0 else 1)
                    val label = if (earlier) "较早笔记" else "本条笔记"
                    val source = verified(citation)
                    if (source == null) {
                        PebbleText("$label · 来源版本已失效或引文已变更", color = PebbleVisuals.Warning)
                    } else {
                        PebbleQuote(citation.quote, source = "$label · ${source.capturedAt} · v${source.ref.sourceVersion}")
                        if (claim != null) ManagementButton(if (earlier) "查看较早原文" else "查看本条原文", { inspection = i })
                    }
                }
                if (allValid && claim != null) {
                    claim.mechanism?.takeIf(String::isNotBlank)?.let {
                        PebbleText("推测理由", style = MaterialTheme.typography.labelMedium)
                        PebbleText(it)
                    }
                    claim.alternative?.takeIf(String::isNotBlank)?.let {
                        PebbleText("其他可能的解释", style = MaterialTheme.typography.labelMedium)
                        PebbleText(it)
                    }
                }
            }
            actions(allValid)
        }
    }
}
