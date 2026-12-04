package com.pebblepile.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import com.pebblepile.android.service.CoreApi

@Composable
internal fun ScrollableRecordMemory(api: CoreApi, id: String, onMessage: (String, PebbleFeedbackState) -> Unit = { _, _ -> }) {
    Column(Modifier.verticalScroll(rememberScrollState())) { RecordMemoryContent(api, id, onMessage) }
}

/** The flow tests start each note in its own conversation. */
internal fun ComposeTestRule.expandOnlyTurn() {
    val memory = SemanticsMatcher("记忆展开项") {
        it.config.getOrElse(SemanticsProperties.TestTag) { "" }.startsWith("memory_")
    }
    waitUntil(15_000) { onAllNodes(memory).fetchSemanticsNodes().isNotEmpty() }
    onAllNodes(memory).assertCountEquals(1)
    val collapsed = onAllNodes(memory and hasStateDescription("已折叠"))
    if (collapsed.fetchSemanticsNodes().isNotEmpty()) {
        collapsed[0].performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
    }
}
