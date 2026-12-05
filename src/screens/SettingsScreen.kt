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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp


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
            PebbleSettingsRow("标签核对", PebbleGlyph.Tag, onClick = onOpenRules)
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
