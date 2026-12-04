package com.pebblepile.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.service.CoreApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal sealed interface NotebookRecords {
    data object Loading : NotebookRecords
    data class Ready(val records: List<PebbleRecord>) : NotebookRecords
    data class Failed(val message: String) : NotebookRecords
}

@Composable
internal fun rememberNotebookRecords(api: CoreApi, attempt: Int, conversationId: String? = null): NotebookRecords {
    var result by remember(api, attempt, conversationId) { mutableStateOf<NotebookRecords>(NotebookRecords.Loading) }
    LaunchedEffect(api, attempt, conversationId) {
        try {
            api.observeLibraryChanges().collect {
                val records = withContext(Dispatchers.IO) {
                    if (conversationId == null) api.queryRecords().records else api.conversationRecords(conversationId)
                }
                result = NotebookRecords.Ready(records)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            result = NotebookRecords.Failed(failure.message ?: "读取记录失败")
        }
    }
    return result
}

/** List previews end at a whole code point. */
internal fun String.notePreview(length: Int): String {
    val compact = trim().replace(whitespace, " ")
    if (compact.codePointCount(0, compact.length) <= length) return compact
    return compact.substring(0, compact.offsetByCodePoints(0, length)) + "…"
}

private val whitespace = Regex("""\s+""")
