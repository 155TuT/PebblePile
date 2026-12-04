package com.pebblepile.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.model.captureInstant
import com.pebblepile.android.service.CoreApi
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.util.UUID

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun RecordDrawer(
    api: CoreApi, title: String, onDismiss: () -> Unit, onOpen: (String) -> Unit,
    onSearch: () -> Unit, onSettings: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var retry by remember { mutableIntStateOf(0) }
    val notebook = rememberNotebookRecords(api, retry)
    var collapsed by rememberSaveable(stateSaver = StringSetSaver) { mutableStateOf(emptySet<String>()) }
    var menuId by remember { mutableStateOf<String?>(null) }
    var activeId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val records = (notebook as? NotebookRecords.Ready)?.records.orEmpty()
    val zone = ZoneId.systemDefault()
    val dates = remember(records, zone) {
        records.groupBy { record ->
            captureInstant(record.capturedAt)?.atZone(zone)?.toLocalDate()?.toString()
                ?: record.capturedAt.take(10).ifBlank { "日期待核对" }
        }.toSortedMap(reverseOrder())
    }
    val drawer = remember { DrawerState(DrawerValue.Open) }
    BackHandler(onBack = onDismiss)
    LaunchedEffect(drawer.currentValue) {
        if (drawer.currentValue == DrawerValue.Closed) onDismiss()
    }
    ModalNavigationDrawer(drawerState = drawer, scrimColor = PebbleVisuals.Ink.copy(alpha = .32f),
        drawerContent = {
            Column(Modifier.fillMaxWidth(.75f).fillMaxHeight().testTag("record_drawer")
                .background(PebbleVisuals.Sand)
                .padding(horizontal = 12.dp).semantics { paneTitle = "记录侧栏" }) {
                PebbleTopBar(title, trailing = { PebbleIconButton(PebbleGlyph.Search, "搜索记录", onSearch) })
                LazyColumn(Modifier.weight(1f).testTag("record_tree")) {
                    when (notebook) {
                        NotebookRecords.Loading -> item { PebbleText("正在读取记录") }
                        is NotebookRecords.Failed -> item { PebbleLink("重新读取", { retry++ }) }
                        is NotebookRecords.Ready -> if (records.isEmpty()) item { PebbleText("还没有记录", color = PebbleVisuals.Muted) }
                    }
                    dates.forEach { (date, entries) ->
                        val expanded = date !in collapsed
                        item("date_$date") {
                            val interaction = remember { MutableInteractionSource() }
                            val pressed by interaction.collectIsPressedAsState()
                            val focused by interaction.collectIsFocusedAsState()
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .pebbleSurface(if (pressed) Relief.Inset else Relief.Flat, 12.dp)
                                .pebbleFocus(focused, 12.dp)
                                .clickable(interaction, indication = null, role = Role.Button) {
                                    collapsed = if (expanded) collapsed + date else collapsed - date
                                }.semantics { stateDescription = if (expanded) "已展开" else "已收起" },
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                PebbleIcon(if (expanded) PebbleGlyph.ChevronDown else PebbleGlyph.ChevronRight)
                                PebbleText(date, color = PebbleVisuals.Moss, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        if (expanded) items(entries, key = { it.id }) { record ->
                            Box {
                                val interaction = remember { MutableInteractionSource() }
                                val pressed by interaction.collectIsPressedAsState()
                                val focused by interaction.collectIsFocusedAsState()
                                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .pebbleSurface(if (pressed) Relief.Inset else Relief.Flat, 12.dp)
                                    .pebbleFocus(focused, 12.dp)
                                    .combinedClickable(interactionSource = interaction, indication = null,
                                        role = Role.Button, onLongClickLabel = "记录操作",
                                        onLongClick = { menuId = record.id }, onClick = { onOpen(record.id) })
                                    .testTag("tree_record_${record.id}").padding(start = 24.dp, end = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    PebbleIcon(PebbleGlyph.Sources, color = PebbleVisuals.Muted)
                                    PebbleText(record.title.ifBlank { record.rawText }.notePreview(120),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                PebbleMenu(menuId == record.id, { menuId = null }, listOf(
                                    PebbleMenuAction("改名", { deleting = false; activeId = record.id }, PebbleGlyph.Edit),
                                    PebbleMenuAction("删除", { deleting = true; activeId = record.id }, PebbleGlyph.Delete, danger = true),
                                ))
                            }
                        }
                    }
                }
                PebbleListRow("设置", icon = PebbleGlyph.Settings, onClick = onSettings)
            }
        }) { Box(Modifier.fillMaxSize()) }
    val target = records.firstOrNull { it.id == activeId } ?: return
    if (deleting) {
        DeleteRecordDialog(api, target, scope, { activeId = null }, { activeId = null })
    } else {
        RenameRecordDialog(api, target) { activeId = null }
    }
}

@Composable
private fun RenameRecordDialog(api: CoreApi, record: PebbleRecord, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by rememberSaveable(record.id) { mutableStateOf(record.title) }
    var revision by rememberSaveable(record.id) { mutableLongStateOf(record.revision) }
    val operation = rememberSaveable(name, revision) { UUID.randomUUID().toString() }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    PebbleDialog("记录改名", { if (!busy) onDismiss() }, "保存名称", {
        if (!busy) {
            busy = true
            scope.launch {
                val result = noteOperation { api.updateRecordTitle(record.id, revision, name.trim(), operation) }
                busy = false
                if (result.success) onDismiss() else {
                    val latest = result.currentRecord
                    if (result.conflict && latest != null) revision = latest.revision
                    error = if (result.conflict && latest != null)
                        "当前名称为「${latest.title.ifBlank { latest.rawText.notePreview(24) }}」，核对后可再次保存。" else result.message
                }
            }
        }
    }, confirmEnabled = !busy && name.isNotBlank() && name.trim() != record.title) {
        PebbleInput(name, { name = it }, "名称", enabled = !busy, kind = PebbleFieldKind.SingleLine)
        error?.let { PebbleText(it, color = PebbleVisuals.Danger) }
    }
}
