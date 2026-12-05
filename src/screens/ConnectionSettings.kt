package com.pebblepile.android

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.pebblepile.android.service.CoreApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest

@Composable
internal fun ModelApiSettingsScreen(onSaved: (() -> Unit)? = null, saveLabel: String = "保存接入设置", onSkip: (() -> Unit)? = null) {
    val context = LocalContext.current
    val store = remember(context) { ModelConnectionStore(context) }
    var saved by remember(store) { mutableStateOf(store.read()) }
    val initial = if (saved.endpoint.isBlank() && saved.model.isBlank()) ModelProvider.DEEPSEEK else saved.provider
    var provider by rememberSaveable { mutableStateOf(initial) }
    var protocol by rememberSaveable { mutableStateOf(if (initial == saved.provider) saved.protocol else initial.initialProtocol) }
    var endpoint by rememberSaveable { mutableStateOf(saved.endpoint.ifBlank { initial.base(protocol) }) }
    var model by rememberSaveable { mutableStateOf(saved.model.ifBlank { initial.defaultModel }) }
    var titleModel by rememberSaveable { mutableStateOf(saved.titleModel) }
    var secret by remember { mutableStateOf("") }
    var removeConnection by rememberSaveable { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var chooseProvider by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val retainedKey = saved.hasKey && saved.sameDestination(provider, protocol, endpoint)
    fun clearSecret() {
        secret = ""
        message = null
    }

    val saveButton: @Composable (Modifier) -> Unit = { buttonModifier ->
        PebbleButton(saveLabel, {
            if (saving) return@PebbleButton
            saving = true
            val newSecret = secret.ifBlank { null }
            scope.launch {
                try {
                    saved = withContext(Dispatchers.IO) {
                        store.connect(endpoint, model, newSecret, titleModel, provider, protocol)
                        store.read()
                    }
                    clearSecret()
                    message = "接入设置已保存"; failed = false
                    onSaved?.invoke()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    message = e.message ?: "接入设置保存失败"; failed = true
                } finally {
                    saving = false
                }
            }
        }, modifier = buttonModifier, enabled = model.isNotBlank() && endpoint.isNotBlank() &&
            (provider == ModelProvider.CUSTOM || retainedKey || secret.isNotBlank()),
            busy = saving, busyLabel = "正在保存")
    }
    Column(Modifier.fillMaxSize()) {
        ConnectionColumn(Modifier.weight(1f)) {
            BrandRow(provider, onClick = { chooseProvider = true }, enabled = !saving)
            Column {
                PebbleText("接口格式", style = MaterialTheme.typography.labelMedium)
                PebbleSegmented(ModelProtocol.entries.map { it.label }, protocol.ordinal, { index ->
                    val next = ModelProtocol.entries[index]
                    if (protocol != next) {
                        protocol = next
                        endpoint = if (provider == ModelProvider.CUSTOM)
                            endpoint.trimEnd('/').removeSuffix("/chat/completions").removeSuffix("/messages")
                        else provider.base(protocol)
                        clearSecret()
                    }
                }, enabled = !saving)
            }

            if (provider == ModelProvider.CUSTOM) {
                PebbleInput(endpoint, { endpoint = it; clearSecret() }, "API 地址", kind = PebbleFieldKind.SingleLine,
                    enabled = !saving, placeholder = "https://…", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            } else SelectionContainer {
                PebbleText(endpoint, style = MaterialTheme.typography.bodyMedium, color = PebbleVisuals.Muted)
            }
            PebbleInput(secret, { secret = it; message = null }, if (provider == ModelProvider.CUSTOM) "API 密钥（选填）" else "API 密钥",
                kind = PebbleFieldKind.SingleLine, enabled = !saving,
                placeholder = if (retainedKey) "已保存在本机" else if (provider == ModelProvider.CUSTOM) "留空使用匿名接入" else "输入 API Key",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = PasswordVisualTransformation())
            PebbleInput(model, { model = it; message = null }, "回应模型", kind = PebbleFieldKind.SingleLine,
                enabled = !saving, placeholder = "服务提供的模型 ID")
            PebbleInput(titleModel, { titleModel = it; message = null }, "标题模型", kind = PebbleFieldKind.SingleLine,
                enabled = !saving, placeholder = "沿用回应模型")

            if (onSkip == null) saveButton(Modifier.fillMaxWidth())
            if (saved.endpoint.isNotBlank() || saved.hasKey) PebbleButton("移除接入", { removeConnection = true },
                modifier = Modifier.fillMaxWidth(), style = PebbleButtonStyle.Secondary, enabled = !saving)
            message?.let { PebbleText(it, color = if (failed) PebbleVisuals.Danger else PebbleVisuals.Moss) }
        }
        if (onSkip != null) Row(
            Modifier.fillMaxWidth().padding(horizontal = PebbleVisuals.pageMargin, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PebbleButton("跳过", onSkip, Modifier.weight(1f), style = PebbleButtonStyle.Secondary, enabled = !saving)
            saveButton(Modifier.weight(1.5f))
        }
    }
    if (removeConnection) PebbleDialog("移除模型接入？", { removeConnection = false }, "移除", {
        removeConnection = false
        saving = true
        scope.launch {
            try {
                saved = withContext(Dispatchers.IO) { store.disconnect(); store.read() }
                provider = ModelProvider.DEEPSEEK
                protocol = provider.initialProtocol
                endpoint = provider.base(protocol)
                model = provider.defaultModel
                titleModel = ""
                clearSecret()
                message = "已移除接入"; failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: "接入设置保存失败"; failed = true
            } finally {
                saving = false
            }
        }
    }, danger = true) { PebbleText("移除本机保存的 API 密钥和模型设置。已保存的笔记与回应仍可查看。") }
    if (chooseProvider) PebbleSheet("选择供应商", { chooseProvider = false }) {
        Column(Modifier.selectableGroup()) {
            for (candidate in ModelProvider.entries) BrandRow(candidate, selected = candidate == provider, onClick = {
                if (candidate != provider) {
                    provider = candidate
                    protocol = if (candidate == saved.provider) saved.protocol else candidate.initialProtocol
                    endpoint = if (candidate == saved.provider) saved.endpoint else candidate.base(protocol)
                    model = if (candidate == saved.provider) saved.model else candidate.defaultModel
                    titleModel = if (candidate == saved.provider) saved.titleModel else ""
                    clearSecret()
                }
                chooseProvider = false
            })
        }
    }
}

@Composable
private fun BrandRow(provider: ModelProvider, onClick: () -> Unit, selected: Boolean? = null, enabled: Boolean = true) {
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val focused by interactions.collectIsFocusedAsState()
    val relief = when {
        pressed || selected == true -> Relief.Inset
        selected == null -> Relief.Raised
        else -> Relief.Flat
    }
    val radius = 16.dp
    val touch = if (selected == null) Modifier.clickable(interactions, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
        else Modifier.selectable(selected, interactions, indication = null, enabled = enabled, role = Role.RadioButton, onClick = onClick)
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).pebbleSurface(relief, radius,
        if (selected == true) PebbleVisuals.MossSoft else PebbleVisuals.Sand).pebbleFocus(focused, radius)
        .clip(RoundedCornerShape(radius)).then(touch).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        val resource = when (provider) {
            ModelProvider.DEEPSEEK -> R.drawable.pp_provider_deepseek
            ModelProvider.QWEN -> R.drawable.pp_provider_qwen
            ModelProvider.ZHIPU -> R.drawable.pp_provider_zhipu
            ModelProvider.MINIMAX -> R.drawable.pp_provider_minimax
            ModelProvider.CUSTOM -> R.drawable.pp_connection
        }
        Image(painterResource(resource), null, Modifier.size(24.dp), colorFilter = ColorFilter.tint(PebbleVisuals.Moss))
        PebbleText(provider.label, Modifier.weight(1f))
        if (selected == null) PebbleIcon(PebbleGlyph.ChevronDown)
        if (selected == true) PebbleIcon(PebbleGlyph.Check)
    }
}

/** The export is the reviewed snapshot. Rebuild it after the picker to catch edits and deletions. */
internal fun writeReviewedMemory(resolver: ContentResolver, uri: Uri, markdown: String, expected: String) {
    require(markdownDigest(markdown) == expected) { "笔记已有更新，请核对新预览后再次导出" }
    writeMarkdownFile(resolver, uri, markdown)
}

internal fun markdownDigest(markdown: String): String =
    MessageDigest.getInstance("SHA-256").digest(markdown.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

@Composable
internal fun ConnectorSettingsScreen(api: CoreApi) {
    val context = LocalContext.current
    val external = LocalExternalLaunch.current
    val scope = rememberCoroutineScope()
    var preview by remember(api) { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var pendingDigest by rememberSaveable { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    LaunchedEffect(api, refresh) {
        try {
            api.observeLibraryChanges().collect {
                preview = withContext(Dispatchers.IO) { api.exportMemoryMarkdown() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            preview = null; failed = true; message = "暂时无法读取个人建模文档"
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        val expected = pendingDigest
        pendingDigest = null
        if (uri != null && expected != null) {
            writing = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        writeReviewedMemory(context.contentResolver, uri, api.exportMemoryMarkdown(), expected)
                    }
                    failed = false; message = "文档已导出"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IllegalArgumentException) {
                    failed = true; message = e.message; refresh++
                } catch (_: Exception) {
                    failed = true; message = "文档写入失败，请重新选择位置"
                } finally {
                    writing = false
                }
            }
        }
    }

    ConnectionColumn {
        val document = preview
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            PebbleIcon(PebbleGlyph.Sources)
            Column(Modifier.weight(1f)) {
                PebbleText("个人记忆与偏好", style = MaterialTheme.typography.titleMedium)
                PebbleText("Markdown · 供其他 Agent 使用", color = PebbleVisuals.Muted,
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (document != null) DocumentPreview(document)
        else if (failed) PebbleButton("重新读取", { refresh++ }, style = PebbleButtonStyle.Secondary, icon = PebbleGlyph.Retry)
        else PebbleText("正在读取…", color = PebbleVisuals.Muted)
        PebbleButton("导出 Markdown", {
            if (document != null) {
                pendingDigest = markdownDigest(document)
                try {
                    external.launch { picker.launch("叠石-个人建模.md") }
                } catch (_: android.content.ActivityNotFoundException) {
                    pendingDigest = null; message = "本机没有可用的文件选择器"; failed = true
                }
            }
        }, modifier = Modifier.fillMaxWidth(), icon = PebbleGlyph.Export,
            enabled = document != null && pendingDigest == null,
            busy = writing, busyLabel = "正在导出")
        message?.let { PebbleText(it, color = if (failed) PebbleVisuals.Danger else PebbleVisuals.Moss) }

    }
}

private data class DocumentSection(val label: String, val body: String, val count: Int)

@Composable
private fun DocumentPreview(document: String) {
    val sections = remember(document) {
        document.split("\n## ").drop(1).map { section ->
            val title = section.substringBefore('\n')
            val body = section.substringAfter('\n', "").trim()
            DocumentSection(title, body, body.lineSequence().count { it.startsWith("- ") })
        }
    }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth().pebbleSurface(Relief.Flat, 24.dp, PebbleVisuals.Content).testTag("memory_preview")) {
        for (section in sections) {
            val open = expanded == section.label
            PebbleSettingsRow(section.label, when (section.label) {
                "用户设置的长期条件", "可用于后续互动的画像", "待核实的画像提议" -> PebbleGlyph.Memory
                "最近笔记的原文摘录" -> PebbleGlyph.Sources
                else -> PebbleGlyph.Tag
            }, onClick = { expanded = if (open) null else section.label }) {
                PebbleText(section.count.toString(), color = PebbleVisuals.Muted)
                PebbleIcon(if (open) PebbleGlyph.ChevronDown else PebbleGlyph.ChevronRight)
            }
            if (open) SelectionContainer(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                PebbleText(section.body, Modifier.testTag("memory_markdown"), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun ConnectionColumn(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = PebbleVisuals.pageMargin)
        .padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}
