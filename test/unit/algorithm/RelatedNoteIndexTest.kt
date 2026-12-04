package com.pebblepile.android.algorithm

import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.model.RecordTag
import com.pebblepile.android.model.SourceRef
import com.pebblepile.android.model.TagReviewState
import org.junit.Assert.*
import org.junit.Test

class RelatedNoteIndexTest {
    private fun note(id: String, text: String, at: String = "2026-12-01 09:00",
                     tags: List<RecordTag> = emptyList(), people: List<String> = emptyList()) =
        PebbleRecord(id, text, at, "app_home_record", tags = tags, people = people)

    private fun topic(id: String, state: TagReviewState, excluded: Boolean = false) =
        RecordTag("topic-$id", "木工", "榫卯", "test", excluded, state, SourceRef(id, 1))

    @Test fun ranksConfirmedTopicsThenPeopleAndOrdersTiesByActualTime() {
        val self = note("current", "榫卯结构", "2026-12-03 12:00", tags = listOf(topic("current", TagReviewState.CONFIRMED)), people = listOf("小林"))
        val person = note("person", "临时相约", people = listOf("小林"))
        val latest = note("latest", "榫卯", "2026-12-01T23:10:00+08:00", listOf(topic("latest", TagReviewState.CONFIRMED)))
        val earlier = note("earlier", "榫卯", "2026-12-01T21:00:00+08:00", listOf(topic("earlier", TagReviewState.CONFIRMED)))
        val automatic = note("auto", "榫卯", "2026-12-02 18:00", listOf(topic("auto", TagReviewState.NEEDS_REVIEW)))
        val ranked = RelatedNoteIndex(listOf(earlier, person, self, automatic, latest)).forRecord(self.id)
        assertEquals(listOf("latest", "earlier"), ranked.map { it.recordId })
        assertTrue(ranked.all { it.reason.contains("两篇均已确认") })
        assertEquals("共同提到 · @小林", RelatedNoteIndex(listOf(self, person)).forRecord("current").single().reason)
        assertTrue(RelatedNoteIndex(listOf(self, person)).forRecord("person").isEmpty())
    }

    @Test fun pointsToOrdinaryNotesWithASharedSpecificPhraseAndWithdrawsAfterChanges() {
        val current = note("a", "今天去图书馆还书。")
        val earlier = note("b", "我在图书馆查阅地方志。").copy(title = "查地方志")
        val other = note("c", "今天准备买菜。")
        val result = RelatedNoteIndex(listOf(current, earlier, other)).forRecord("a").single()
        assertEquals("b", result.recordId)
        assertEquals("查地方志", result.title)
        assertTrue(result.reason.contains("图书馆"))
        assertTrue(RelatedNoteIndex(listOf(current, other)).forRecord("a").isEmpty())
        assertTrue(RelatedNoteIndex(listOf(current, earlier.copy(rawText = "归档旧信"), other)).forRecord("a").isEmpty())
    }

    @Test fun excludedCluesDoNotReturnThroughRawTextAndOneMentionAloneMakesNoLink() {
        val retained = note("a", "榫卯", tags = listOf(topic("a", TagReviewState.CONFIRMED)))
        val rejected = note("b", "榫卯", tags = listOf(topic("b", TagReviewState.CONFIRMED, excluded = true)))
        val unrelated = note("c", "明天需要安排一下")
        assertTrue(RelatedNoteIndex(listOf(retained, rejected, unrelated)).forRecord("a").isEmpty())
        assertTrue(RelatedNoteIndex(listOf(retained)).forRecord("a").isEmpty())
        assertTrue(RelatedNoteIndex(listOf(retained)).forRecord("removed").isEmpty())
    }
}
