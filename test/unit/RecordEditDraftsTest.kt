package com.pebblepile.android

import com.pebblepile.android.model.DeleteTarget
import com.pebblepile.android.model.DeleteTargetType
import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.model.TurnProcessing
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RecordEditDraftsTest {
    @Test fun laterEditsSurviveAnEarlierReceiptAndOnlyDeletedConversationDraftsAreRemoved() {
        fun note(thread: String) = PebbleRecord(UUID.randomUUID().toString(), "原话", "2026-12-04", "app",
            processing = TurnProcessing(thread))
        val first = note("draft-a")
        val second = note("draft-a")
        val other = note("draft-b")
        try {
            listOf(first, second, other).forEach(RecordEditDrafts::begin)
            val initial = RecordEditDrafts.drafts.value.getValue(first.id)
            RecordEditDrafts.change(first.id) { it.copy(text = "本次修改") }
            RecordEditDrafts.finish(first.id, initial.operationId)
            assertEquals("本次修改", RecordEditDrafts.drafts.value[first.id]?.text)
            RecordEditDrafts.forget(DeleteTarget(DeleteTargetType.CONVERSATION, first.conversationId))
            RecordEditDrafts.change(first.id) { it.copy(text = "迟到的输入") }
            assertNull(RecordEditDrafts.drafts.value[first.id])
            assertNull(RecordEditDrafts.drafts.value[second.id])
            assertEquals("原话", RecordEditDrafts.drafts.value[other.id]?.text)
        } finally {
            RecordEditDrafts.forget(DeleteTarget(DeleteTargetType.CONVERSATION, first.conversationId))
            RecordEditDrafts.forget(DeleteTarget(DeleteTargetType.CONVERSATION, other.conversationId))
        }
    }
}
