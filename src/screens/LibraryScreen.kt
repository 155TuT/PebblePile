package com.pebblepile.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.pebblepile.android.model.ItemStatus
import com.pebblepile.android.service.CoreApi

@Composable
internal fun RecordSearchScreen(
    api: CoreApi,
    query: String,
    onQueryChange: (String) -> Unit,
    selectedTags: Set<String>,
    onSelectedTagsChange: (Set<String>) -> Unit,
    selectedPerson: String?,
    onSelectedPersonChange: (String?) -> Unit,
    selectedStatus: ItemStatus?,
    onSelectedStatusChange: (ItemStatus?) -> Unit,
    onOpen: (conversationId: String, recordId: String) -> Unit,
    onOpenConversation: (String) -> Unit,
) {
    val focus = LocalFocusManager.current
    val searchFocus = remember { FocusRequester() }
    var firstVisit by rememberSaveable { mutableStateOf(true) }
    var retry by remember { mutableIntStateOf(0) }
    var filtersExpanded by rememberSaveable { mutableStateOf(false) }
    val notebook = rememberNotebookRecords(api, retry)
    val index = rememberConversations(api, retry)
    val records = (notebook as? NotebookRecords.Ready)?.records.orEmpty()
    val availableTags = remember(records) {
        records.flatMap { it.tags }.filterNot { it.excluded }.map { it.name }.distinct().sorted()
    }
    val availablePeople = remember(records) { records.flatMap { it.people }.distinct().sorted() }
    val availableStatuses = remember(records) {
        ItemStatus.entries.filter { status -> records.any { it.isGoal && it.itemStatus == status } }
    }
    LaunchedEffect(notebook) {
        if (notebook is NotebookRecords.Ready) {
            if (!availableTags.containsAll(selectedTags)) onSelectedTagsChange(selectedTags.intersect(availableTags.toSet()))
            if (selectedPerson != null && selectedPerson !in availablePeople) onSelectedPersonChange(null)
            if (selectedStatus != null && selectedStatus !in availableStatuses) onSelectedStatusChange(null)
        }
    }
    val filterCount = selectedTags.size + listOfNotNull(selectedPerson, selectedStatus).size
    fun clearFilters() {
        onQueryChange("")
        onSelectedTagsChange(emptySet())
        onSelectedPersonChange(null)
        onSelectedStatusChange(null)
        focus.clearFocus()
    }
    val term = query.trim()
    val matchingThreads = remember(index, term, filterCount) {
        if (term.isEmpty() || filterCount > 0) emptyList()
        else index.conversations.filter { it.title.contains(term, ignoreCase = true) }
    }
    val visible = remember(records, term, selectedTags, selectedPerson, selectedStatus) {
        records.filter { record ->
            val queryMatches = term.isEmpty() ||
                record.rawText.contains(term, ignoreCase = true) ||
                record.title.contains(term, ignoreCase = true) ||
                record.tags.any { !it.excluded && it.name.contains(term, ignoreCase = true) } ||
                record.people.any { it.contains(term, ignoreCase = true) }
            val tagsMatch = selectedTags.all { selected ->
                record.tags.any { !it.excluded && it.name == selected }
            }
            queryMatches &&
                tagsMatch &&
                (selectedPerson == null || selectedPerson in record.people) &&
                (selectedStatus == null || (record.isGoal && record.itemStatus == selectedStatus))
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = PebbleVisuals.pageMargin),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        item(key = "library_header") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Spacer(Modifier.height(4.dp))
                PebbleSearchField(query, onQueryChange, { focus.clearFocus() },
                    Modifier.focusRequester(searchFocus).testTag("library_search"))
                LaunchedEffect(Unit) {
                    if (firstVisit) {
                        firstVisit = false
                        searchFocus.requestFocus()
                    }
                }
                if (availableTags.isNotEmpty() || availablePeople.isNotEmpty() || availableStatuses.isNotEmpty()) {
                    val label = if (filtersExpanded) "收起筛选" else if (filterCount > 0) "筛选（$filterCount）" else "筛选"
                    PebbleLink(label, { filtersExpanded = !filtersExpanded })
                }
                if (query.isNotEmpty() || filterCount > 0) PebbleLink("清除搜索与筛选", ::clearFilters)
            }
        }

        if (filtersExpanded && availableTags.isNotEmpty()) {
            item(key = "tag_filters") {
                FilterGroup("标签") {
                    PebbleTag(
                        label = "全部",
                        selected = selectedTags.isEmpty(),
                        onSelectedChange = { onSelectedTagsChange(emptySet()) },
                        modifier = Modifier.testTag("filter_tag_all"),
                    )
                    availableTags.forEach { tag ->
                        PebbleTag(
                            label = tag,
                            selected = tag in selectedTags,
                            modifier = Modifier.testTag("filter_tag_$tag"),
                            onSelectedChange = { selected ->
                                onSelectedTagsChange(if (selected) selectedTags + tag else selectedTags - tag)
                            },
                        )
                    }
                }
            }
        }

        if (filtersExpanded && availablePeople.isNotEmpty()) {
            item(key = "people_filters") {
                FilterGroup("人物") {
                    PebbleTag(
                        label = "全部",
                        selected = selectedPerson == null,
                        modifier = Modifier.testTag("filter_person_all"),
                        onSelectedChange = { onSelectedPersonChange(null) },
                    )
                    availablePeople.forEach { person ->
                        PebbleTag(
                            label = person,
                            selected = selectedPerson == person,
                            modifier = Modifier.testTag("filter_person_$person"),
                            onSelectedChange = { selected ->
                                onSelectedPersonChange(if (selected) person else null)
                            },
                        )
                    }
                }
            }
        }

        if (filtersExpanded && availableStatuses.isNotEmpty()) {
            item(key = "status_filters") {
                FilterGroup("事项状态") {
                    PebbleTag(
                        label = "全部",
                        selected = selectedStatus == null,
                        modifier = Modifier.testTag("filter_status_all"),
                        onSelectedChange = { onSelectedStatusChange(null) },
                    )
                    availableStatuses.forEach { status ->
                        PebbleTag(
                            label = status.label,
                            selected = selectedStatus == status,
                            modifier = Modifier.testTag("filter_status_${status.name}"),
                            onSelectedChange = { selected ->
                                onSelectedStatusChange(if (selected) status else null)
                            },
                        )
                    }
                }
            }
        }

        if (matchingThreads.isNotEmpty()) {
            item("threads_label") { PebbleText("对话", style = MaterialTheme.typography.labelLarge) }
            items(matchingThreads, key = { "thread_${it.id}" }) { thread ->
                PebbleListRow(thread.title, icon = PebbleGlyph.Library, onClick = { onOpenConversation(thread.id) },
                    modifier = Modifier.testTag("library_conversation_${thread.id}"))
            }
            if (visible.isNotEmpty()) item("turns_label") { PebbleText("记录", style = MaterialTheme.typography.labelLarge) }
        }
        when {
            notebook is NotebookRecords.Loading -> item("loading") {
                PebbleFeedback(PebbleFeedbackState.PROCESSING, detail = "正在读取记录")
            }
            notebook is NotebookRecords.Failed -> item("error") {
                PebbleBanner("记录库读取失败", PebbleGlyph.Warning, detail = notebook.message, tone = PebbleVisuals.Danger) {
                    PebbleButton("重新读取", { retry++ }, icon = PebbleGlyph.Retry)
                }
            }
            term.isBlank() && filterCount == 0 -> Unit
            visible.isEmpty() && matchingThreads.isEmpty() -> item("empty") {
                PebbleText("没有找到匹配的记录", color = PebbleVisuals.Muted)
            }
            else -> items(visible, key = { it.id }) { record ->
                PebbleListRow(
                    label = record.title.ifBlank { record.rawText }.notePreview(72),
                    detail = if (record.title.isNotBlank()) record.rawText.notePreview(90) else record.capturedAt.take(10),
                    icon = PebbleGlyph.Sources,
                    modifier = Modifier.testTag("library_record_${record.id}"),
                    onClick = { onOpen(record.conversationId, record.id) },
                )
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun FilterGroup(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PebbleText(title, style = MaterialTheme.typography.labelLarge)
        PebbleTagGroup(Modifier.fillMaxWidth()) { content() }
    }
}
