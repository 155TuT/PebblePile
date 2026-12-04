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
import com.pebblepile.android.model.Conversation
import com.pebblepile.android.model.DeleteTarget
import com.pebblepile.android.model.DeleteTargetType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.pebblepile.android.model.captureInstant
import com.pebblepile.android.service.CoreApi
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.util.UUID

internal data class ConversationIndex(
    val conversations: List<Conversation> = emptyList(),
    val loaded: Boolean = false,
    val failed: Boolean = false,
)

@Composable
internal fun rememberConversations(api: CoreApi, retry: Int): ConversationIndex {
    var index by remember(api, retry) { mutableStateOf(ConversationIndex()) }
    LaunchedEffect(api, retry) {
        try {
            api.observeLibraryChanges().collect {
                index = ConversationIndex(withContext(Dispatchers.IO) { api.queryConversations() }, loaded = true)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            index = index.copy(failed = true)
        }
    }
    return index
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun RecordDrawer(
    api: CoreApi, title: String, selectedId: String?, onDismiss: () -> Unit, onOpen: (String) -> Unit,
    onNew: () -> Unit, onSearch: () -> Unit, onDeleted: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var retry by remember { mutableIntStateOf(0) }
    val index = rememberConversations(api, retry)
    var collapsed by rememberSaveable(stateSaver = StringSetSaver) { mutableStateOf(emptySet<String>()) }
    var menuId by remember { mutableStateOf<String?>(null) }
    var activeId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val conversations = index.conversations
    val zone = ZoneId.systemDefault()
    val dates = remember(conversations, zone) {
        conversations.groupBy { conversation ->
            captureInstant(conversation.updatedAt)?.atZone(zone)?.toLocalDate()?.toString()
                ?: conversation.updatedAt.take(10).ifBlank { "日期待核对" }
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
                .padding(horizontal = 12.dp).semantics { paneTitle = "对话侧栏" }) {
                PebbleTopBar(title, trailing = {
                    Row {
                        PebbleIconButton(PebbleGlyph.Add, "新建对话", onNew)
                        PebbleIconButton(PebbleGlyph.Search, "搜索记录", onSearch)
                    }
                })
                LazyColumn(Modifier.weight(1f).testTag("record_tree")) {
                    when {
                        index.failed -> item { PebbleLink("重新读取", { retry++ }) }
                        !index.loaded -> item { PebbleText("正在读取对话") }
                        conversations.isEmpty() -> item { PebbleText("还没有对话", color = PebbleVisuals.Muted) }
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
                        if (expanded) items(entries, key = { it.id }) { conversation ->
                            Box {
                                val interaction = remember { MutableInteractionSource() }
                                val pressed by interaction.collectIsPressedAsState()
                                val focused by interaction.collectIsFocusedAsState()
                                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .pebbleSurface(if (pressed || selectedId == conversation.id) Relief.Inset else Relief.Flat, 12.dp)
                                    .pebbleFocus(focused, 12.dp)
                                    .combinedClickable(interactionSource = interaction, indication = null,
                                        role = Role.Button, onLongClickLabel = "对话操作",
                                        onLongClick = { menuId = conversation.id }, onClick = { onOpen(conversation.id) })
                                    .semantics { selected = selectedId == conversation.id }
                                    .testTag("tree_conversation_${conversation.id}").padding(start = 24.dp, end = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    PebbleIcon(PebbleGlyph.Library, color = PebbleVisuals.Muted)
                                    PebbleText(conversation.title,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                PebbleMenu(menuId == conversation.id, { menuId = null }, listOf(
                                    PebbleMenuAction("改名", { deleting = false; activeId = conversation.id }, PebbleGlyph.Edit),
                                    PebbleMenuAction("删除", { deleting = true; activeId = conversation.id }, PebbleGlyph.Delete, danger = true),
                                ))
                            }
                        }
                    }
                }
            }
        }) { Box(Modifier.fillMaxSize()) }
    val target = conversations.firstOrNull { it.id == activeId } ?: return
    if (deleting) {
        DeleteNotebookItemDialog(api, DeleteTarget(DeleteTargetType.CONVERSATION, target.id), target.title, scope,
            onDismiss = { activeId = null }, onDeleted = { activeId = null; onDeleted(target.id) })
    } else {
        RenameConversationDialog(api, target) { activeId = null }
    }
}

@Composable
private fun RenameConversationDialog(api: CoreApi, conversation: Conversation, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by rememberSaveable(conversation.id) { mutableStateOf(conversation.title) }
    var revision by rememberSaveable(conversation.id) { mutableLongStateOf(conversation.revision) }
    val operation = rememberSaveable(name, revision) { UUID.randomUUID().toString() }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    PebbleDialog("对话改名", { if (!busy) onDismiss() }, "保存名称", {
        if (!busy) {
            busy = true
            scope.launch {
                val result = noteOperation { api.renameConversation(conversation.id, revision, name.trim(), operation) }
                busy = false
                if (result.success) onDismiss() else {
                    if (result.conflict && result.currentRevision != null) revision = result.currentRevision
                    error = result.message
                }
            }
        }
    }, confirmEnabled = !busy && name.isNotBlank() && name.trim() != conversation.title) {
        PebbleInput(name, { name = it }, "名称", enabled = !busy, kind = PebbleFieldKind.SingleLine)
        error?.let { PebbleText(it, color = PebbleVisuals.Danger) }
    }
}
