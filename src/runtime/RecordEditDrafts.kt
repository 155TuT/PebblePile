package com.pebblepile.android

import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.model.DeleteTarget
import com.pebblepile.android.model.DeleteTargetType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

internal data class RecordEditDraft(
    val conversationId: String,
    val title: String,
    val baseRevision: Long,
    val text: String,
    val operationId: String = UUID.randomUUID().toString(),
)

/** In-process only. Switching pages retains unconfirmed edits without making a second disk copy. */
internal object RecordEditDrafts {
    private val current = MutableStateFlow(emptyMap<String, RecordEditDraft>())
    val drafts = current.asStateFlow()

    fun begin(record: PebbleRecord) {
        current.update { entries ->
            if (record.id in entries) entries else entries + (record.id to RecordEditDraft(
                record.conversationId, record.title, record.revision, record.rawText,
            ))
        }
    }

    fun change(id: String, transform: (RecordEditDraft) -> RecordEditDraft) {
        current.update { entries ->
            val old = entries[id] ?: return@update entries
            entries + (id to transform(old).copy(operationId = UUID.randomUUID().toString()))
        }
    }

    fun finish(id: String, operationId: String) {
        current.update { entries -> if (entries[id]?.operationId == operationId) entries - id else entries }
    }

    fun forget(target: DeleteTarget) {
        current.update { entries ->
            when (target.type) {
                DeleteTargetType.RECORD -> entries - target.id
                DeleteTargetType.CONVERSATION -> entries.filterValues { it.conversationId != target.id }
                else -> entries
            }
        }
    }
}
