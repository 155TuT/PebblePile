package com.pebblepile.android

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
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
import java.io.IOException
import java.security.MessageDigest

@Composable
internal fun ModelApiSettingsScreen() {
    val context = LocalContext.current
    val store = remember(context) { ModelConnectionStore(context) }
    var saved by remember(store) { mutableStateOf(store.read()) }
    var endpoint by rememberSaveable { mutableStateOf(saved.endpoint) }
    var model by rememberSaveable { mutableStateOf(saved.model) }
    var titleModel by rememberSaveable { mutableStateOf(saved.titleModel) }
    var enabled by rememberSaveable { mutableStateOf(saved.enabled) }
    var secret by remember { mutableStateOf("") }
    var clearing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    ConnectionColumn {
        if (CodexConnectionSettings(store)) return@ConnectionColumn
        PebbleSwitch("启用模型回应", enabled, { enabled = it; message = null }, enabled = !saving)
        if (saved.enabled && !saved.includeHistory) {
            PebbleText("当前接入仅发送本条笔记和长期条件。重新保存可启用下述范围。", color = PebbleVisuals.Muted)
        } else if (saved.enabled && !saved.includeTentative) {
            PebbleText("当前接入已可使用历史笔记和可复用画像。重新保存后才会发送待核实线索。", color = PebbleVisuals.Muted)
        }
        PebbleText("启用并保存后，回应模型可使用本条笔记、较早的本人笔记、已确认或高置信的画像判断及其适用条件、最近仍待核实的跨笔记线索，以及长期条件。标题模型只读取首条笔记拟名。", color = PebbleVisuals.Muted)
        PebbleInput(endpoint, { endpoint = it; message = null }, "API 地址",
            kind = PebbleFieldKind.SingleLine, enabled = !saving, placeholder = "https://…/v1",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        PebbleInput(model, { model = it; message = null }, "回应模型", kind = PebbleFieldKind.SingleLine, enabled = !saving)
        PebbleInput(titleModel, { titleModel = it; message = null }, "标题模型", kind = PebbleFieldKind.SingleLine,
            enabled = !saving, placeholder = "默认使用回应模型")
        PebbleInput(secret, { secret = it; clearing = false; message = null }, "API 密钥",
            kind = PebbleFieldKind.SingleLine, enabled = !saving,
            placeholder = if (saved.hasKey && !clearing) "已保存密钥" else "可选",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            visualTransformation = PasswordVisualTransformation())
        if (saved.hasKey) {
            PebbleLink(if (clearing) "撤销清除" else "清除密钥", {
                clearing = !clearing; secret = ""; message = null
            }, enabled = !saving)
        }
        PebbleButton("保存接入设置", {
            if (saving) return@PebbleButton
            saving = true
            val newSecret = if (clearing) "" else secret.ifEmpty { null }
            scope.launch {
                try {
                    saved = withContext(Dispatchers.IO) {
                        store.save(endpoint, model, newSecret, enabled, titleModel = titleModel)
                        store.read()
                    }
                    secret = ""; clearing = false
                    message = "接入设置已保存"; failed = false
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    message = e.message ?: "接入设置保存失败"; failed = true
                } finally {
                    saving = false
                }
            }
        }, busy = saving, busyLabel = "正在保存")
        message?.let { PebbleText(it, color = if (failed) PebbleVisuals.Danger else PebbleVisuals.Moss) }
    }
}

/** The export is the reviewed snapshot. Rebuild it after the picker to catch edits and deletions. */
internal fun writeReviewedMemory(resolver: ContentResolver, uri: Uri, markdown: String, expected: String) {
    require(markdownDigest(markdown) == expected) { "笔记已有更新，请核对新预览后再次导出" }
    val file = resolver.openOutputStream(uri, "wt") ?: throw IOException("无法写入所选文件")
    file.use { it.write(markdown.toByteArray(Charsets.UTF_8)) }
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
        PebbleText("个人建模文档", style = MaterialTheme.typography.titleMedium)
        PebbleText("预览要交给其他 Agent 的内容，再保存为 Markdown 文件。", color = PebbleVisuals.Muted)
        val document = preview
        PebbleButton("导出 Markdown", {
            if (document != null) {
                pendingDigest = markdownDigest(document)
                try {
                    external.launch { picker.launch("叠石-个人建模.md") }
                } catch (_: android.content.ActivityNotFoundException) {
                    pendingDigest = null; message = "本机没有可用的文件选择器"; failed = true
                }
            }
        }, icon = PebbleGlyph.Export, enabled = document != null && pendingDigest == null,
            busy = writing, busyLabel = "正在导出")
        message?.let { PebbleText(it, color = if (failed) PebbleVisuals.Danger else PebbleVisuals.Moss) }
        if (document != null) {
            SelectionContainer {
                PebbleText(document, Modifier.testTag("memory_markdown"), style = MaterialTheme.typography.bodyMedium)
            }
        } else if (failed) {
            PebbleLink("重新读取", { refresh++ })
        } else {
            PebbleText("正在读取…", color = PebbleVisuals.Muted)
        }
    }
}

@Composable
private fun ConnectionColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = PebbleVisuals.pageMargin)
        .padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}
