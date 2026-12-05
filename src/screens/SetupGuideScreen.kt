package com.pebblepile.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
internal fun SetupGuideScreen(onFinish: () -> Unit) {
    val settings = rememberWelcomeSettings()
    val context = LocalContext.current
    val store = remember(context) { WelcomeSettingsStore(context) }
    val finish = { store.dismissGuide(); onFinish() }
    var modelStep by rememberSaveable { mutableStateOf(false) }
    val formState = rememberSaveableStateHolder()
    val inset = Modifier.padding(horizontal = PebbleVisuals.pageMargin)
    BackHandler(enabled = modelStep) { modelStep = false }
    Column(Modifier.fillMaxSize().testTag("setup_guide")) {
        PebbleTopBar(if (modelStep) "接入模型" else "初次使用", modifier = inset, leading = if (modelStep) ({
            PebbleIconButton(PebbleGlyph.Back, "上一步", { modelStep = false })
        }) else null, trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PebbleText(if (modelStep) "2 / 2" else "1 / 2", color = PebbleVisuals.Muted,
                    style = MaterialTheme.typography.labelMedium)
                PebbleIconButton(PebbleGlyph.Close, "关闭配置帮助", finish, round = true)
            }
        })
        if (modelStep) {
            Box(Modifier.weight(1f)) {
                formState.SaveableStateProvider("model") {
                    ModelApiSettingsScreen(onSaved = finish, saveLabel = "保存并完成", onSkip = finish)
                }
            }
        } else {
            Column(Modifier.weight(1f).then(inset).verticalScroll(rememberScrollState()).padding(vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                PebbleText("你想用叠石做什么？",
                    style = MaterialTheme.typography.headlineMedium)
                Column(Modifier.fillMaxWidth().pebbleSurface(Relief.Flat, 24.dp, PebbleVisuals.Content)
                    .selectableGroup().padding(horizontal = 16.dp)) {
                    UsePurpose.entries.forEach { purpose ->
                        PebbleRadio(purpose.label, settings.purpose == purpose, { store.setPurpose(purpose) },
                            Modifier.fillMaxWidth())
                    }
                }
            }
            Row(inset.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PebbleButton("跳过", { modelStep = true },
                    Modifier.weight(1f), style = PebbleButtonStyle.Secondary)
                PebbleButton("下一步", { modelStep = true }, Modifier.weight(1f), enabled = settings.purpose != null)
            }
        }
        if (!modelStep) Spacer(Modifier.height(8.dp))
    }
}
