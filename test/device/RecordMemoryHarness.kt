package com.pebblepile.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import com.pebblepile.android.service.CoreApi

@Composable
internal fun ScrollableRecordMemory(api: CoreApi, id: String, onMessage: (String, PebbleFeedbackState) -> Unit = { _, _ -> }) {
    Column(Modifier.verticalScroll(rememberScrollState())) { RecordMemoryContent(api, id, onMessage) }
}

/** Follow the same per-note menu as a user. Recreation can restore the destination directly. */
internal fun ComposeTestRule.openTurnSettings(action: String = "管理原文", recordId: String? = null) {
    val more = recordId?.let { hasTestTag("memory_$it") } ?: hasContentDescription("笔记操作")
    val focused = recordId?.let { hasTestTag("focused_$it") } ?: hasTestTag("record_management")
    try {
        waitUntil(15_000) { onAllNodes(more or focused).fetchSemanticsNodes().isNotEmpty() }
        if (onAllNodes(focused).fetchSemanticsNodes().isEmpty()) {
            onNode(more).performSemanticsAction(SemanticsActions.OnClick)
            onNodeWithText(action).performSemanticsAction(SemanticsActions.OnClick)
        }
        waitUntil(15_000) { onAllNodes(focused).fetchSemanticsNodes().isNotEmpty() }
    } catch (error: Throwable) {
        val roots = onAllNodes(isRoot(), useUnmergedTree = true).printToString(maxDepth = 7)
        throw AssertionError("未打开「$action」记录 $recordId\n$roots", error)
    }
}
