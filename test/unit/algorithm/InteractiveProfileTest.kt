package com.pebblepile.android.algorithm

import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.db.SnapshotCoreRepository
import com.pebblepile.android.model.CapturedSource
import com.pebblepile.android.model.ClaimEvidence
import com.pebblepile.android.model.NoteReply
import com.pebblepile.android.model.ProfileClaim
import com.pebblepile.android.model.SourceRef
import com.pebblepile.android.model.TagReviewState
import com.pebblepile.android.model.TurnProcessing
import org.junit.Assert.*
import org.junit.Test

class InteractiveProfileTest {
    @Test fun correctionInTheSameMinuteUsesWriteOrderAcrossUnrelatedIds() {
        val earlier = note(9, "我喜欢纸本。")
        val later = note(1, "我不再喜欢纸本。").copy(capturedAt = earlier.capturedAt)
        val input = NotebookIntelligence.context("下次呢？", null, listOf(earlier, later))
        assertEquals("neutral", input.profile.single().direction)
        assertEquals(listOf(earlier.id, later.id), input.history.map { it.id })
    }

    private fun note(n: Int, text: String, origin: String = "app_home_record"): PebbleRecord {
        val source = SourceRef("source-$n", 1)
        val record = PebbleRecord("n$n", text, "2026-12-01T09:${n.toString().padStart(2, '0')}:00Z", origin, bodySource = source)
        return record.copy(tags = NotebookIntelligence.localProfileTags(record, source))
    }

    private fun tagsFor(record: PebbleRecord, suggested: SuggestedTag) = NotebookIntelligence.groundedTags(
        record.id, requireNotNull(record.bodySource), record.rawText, "fake-model", NoteAnswer("回应", listOf(suggested)), record.captureMethod)

    // Fixtures here are independent of the interactive comparison corpus.
    private val firstSample = "我给三种材料都留了小样，再决定封面。"
    private val laterSample = "我先切了一条边料，在上面试过刀距才动整张。"
    private val reason = "先用可丢弃的样件验证选择，可以降低返工代价。"
    private val rival = "也可能只是当天耗材特别贵。"
    private fun linkedCandidate(
        old: PebbleRecord, current: PebbleRecord, quote: String = old.rawText,
        proposedSource: SourceRef = old.bodySource!!, prior: List<PebbleRecord> = listOf(old),
        shown: NoteContext = NotebookIntelligence.context(current.rawText, null, listOf(old)),
        links: List<ClaimEvidence> = listOf(ClaimEvidence(proposedSource, quote)),
    ): List<com.pebblepile.android.model.RecordTag> {
        val claim = ProfileClaim("制作·验证取舍", "一般", "prefer", "explicit",
            reason, rival, links)
        val proposed = SuggestedTag("可能愿意先做代价较小的试验", current.rawText, claim)
        return NotebookIntelligence.groundedTags(current.id, current.bodySource!!, current.rawText, "reader",
            NoteAnswer("回应", listOf(proposed)), current.captureMethod, shown, prior)
    }

    @Test fun twoSourceMechanismIsConditionalUntilReviewAndKeepsBothReferences() {
        val old = note(1, firstSample)
        val current = note(2, laterSample).copy(processing = TurnProcessing("one-thread"))
        val tag = linkedCandidate(old, current).single()
        assertEquals("hypothesis", tag.profile?.basis)
        val history = listOf(old, current.copy(tags = listOf(tag)))
        val next = NotebookIntelligence.context("明天受邀去替同事布置展厅，我该怎样准备？", null, history,
            historyBudget = 0, asOf = "2026-12-03T09:00:00Z", currentConversationId = "one-thread")
        assertTrue(next.profile.isEmpty())
        assertEquals("待核实线索", next.tentative.single().status)
        assertEquals(reason, next.tentative.single().mechanism)
        assertEquals(rival, next.tentative.single().alternative)
        assertEquals(setOf(firstSample, laterSample), next.tentative.single().evidence.map { it.quote }.toSet())
        assertEquals(setOf(old.bodySource, current.bodySource), next.usedSources.toSet())
        val reviewed = current.copy(tags = listOf(tag.copy(reviewState = TagReviewState.CONFIRMED, userReviewed = true)))
        val stable = NotebookIntelligence.context("展厅如何布置？", null, listOf(old, reviewed))
        assertTrue(stable.tentative.isEmpty())
        assertEquals("已确认", stable.profile.single().status)
        assertEquals(setOf(old.bodySource, current.bodySource), stable.profile.single().sources.toSet())
        assertTrue(NotebookIntelligence.context("展厅如何布置？", null, listOf(reviewed)).profile.isEmpty())
        val revised = old.copy(bodySource = SourceRef(old.bodySource!!.sourceId, 2))
        assertTrue(ProfileMemory.signals(listOf(revised, reviewed)).isEmpty())
    }

    @Test fun requiresActualOlderOwnerSentenceFromTheSentSourceVersion() {
        val current = note(2, laterSample)
        val old = note(1, firstSample)
        assertTrue(linkedCandidate(old, current, shown = NotebookIntelligence.context(current.rawText, null)).isEmpty())
        assertTrue(linkedCandidate(old, current, prior = emptyList()).isEmpty())
        assertTrue(linkedCandidate(old, current, proposedSource = SourceRef(old.bodySource!!.sourceId, 2)).isEmpty())
        assertTrue(linkedCandidate(old, current, quote = "都留了小样").isEmpty())
        assertTrue(linkedCandidate(note(1, laterSample), current).isEmpty())
        assertTrue(linkedCandidate(note(1, firstSample, "assistant"), current).isEmpty())
        for (notExperience in listOf("我打算先试一遍。","我从来没试过这件事。","我喜欢蓝色。","我今年二十岁。",
            "室友说他先试了三种。","我可能会去买几个小样。")) {
            assertTrue(notExperience, linkedCandidate(note(1, notExperience), current).isEmpty())
        }
        val message = "我试了三张样纸。"
        val withReply = old.copy(modelReply = NoteReply(message, "fake", old.bodySource!!, "old", emptyList(), null, null))
        val presented = NotebookIntelligence.context(current.rawText, null, listOf(withReply))
        assertTrue(linkedCandidate(withReply, current, quote = message, shown = presented).isEmpty())
        val sliced = presented.copy(history = presented.history.map { it.copy(text = "…决定封面。") })
        assertTrue(linkedCandidate(withReply, current, shown = sliced).isEmpty())
    }

    @Test fun onlyIndependentVerifiedSourcesAreSavedWhenAnotherClaimedLinkFails() {
        val old = note(1, "昨天我把架子支了起来。我用细绳绷住了两角。")
        val current = note(3, laterSample).copy(processing = TurnProcessing("one-thread"))
        val first = ClaimEvidence(old.bodySource!!, "昨天我把架子支了起来。")
        val repeated = first.copy(quote = "我用细绳绷住了两角。")
        val bogus = ClaimEvidence(SourceRef("unknown", 8), "我在木框上绷过两次布。")
        val tag = linkedCandidate(old, current, links = listOf(bogus, first, repeated)).single()
        assertEquals(listOf(first), tag.profile!!.historyEvidence)
        assertEquals("hypothesis", tag.profile!!.basis)
        assertEquals(listOf(first), linkedCandidate(old, current, links = listOf(first, first)).single().profile!!.historyEvidence)
        assertTrue(linkedCandidate(old, current, links = listOf(bogus)).isEmpty())
        val next = NotebookIntelligence.context("我准备装订一本练习簿。", null, listOf(old, current.copy(tags = listOf(tag))),
            historyBudget = 0, currentConversationId = "one-thread")
        assertTrue(next.profile.isEmpty())
        assertEquals(setOf(old.bodySource, current.bodySource), next.tentative.single().sources.toSet())
        assertEquals(setOf(first.quote, laterSample), next.tentative.single().evidence.map { it.quote }.toSet())
    }

    @Test fun anEllipticalQuotationNeedsItsShownAuthorAndARealAction() {
        val current = note(3, laterSample)
        for (separator in listOf("。", "；", "，")) {
            val tail = "随后又沥了余水才揭纸。"
            val raw = "我昨天在纸坊负责调浆" + separator + tail
            val old = note(1, raw)
            assertEquals(raw, linkedCandidate(old, current, quote = tail).single().profile!!.historyEvidence!!.single().quote)
            val input = NotebookIntelligence.context(current.rawText, null, listOf(old))
            val cropped = input.copy(history = input.history.map { it.copy(text = "…" + tail) })
            assertTrue(linkedCandidate(old, current, quote = tail, shown = cropped).isEmpty())
        }
        val mixed = "同事先收起了调色盘，我则重新绷紧了底布。"
        assertEquals(1, linkedCandidate(note(1, mixed), current).size)
        assertEquals(1, linkedCandidate(note(1, mixed), current, quote = "我则重新绷紧了底布。").size)
        for ((body, citation) in listOf(
            "室友负责调浆。随后又沥了余水。" to "随后又沥了余水。",
            "同事说，我已经沥了余水。" to "我已经沥了余水。",
            "同事说：“我用力揭开了底纸。”" to "我用力揭开了底纸。",
            "老师让我照着晕开了一遍。" to "老师让我照着晕开了一遍。",
            "我没沥过余水。" to "我没沥过余水。",
            "我去年二十岁了。" to "我去年二十岁了。",
            "我喜欢蓝色。砂浆凝固了。" to "我喜欢蓝色。砂浆凝固了。",
            "我打算明天开始调浆。" to "我打算明天开始调浆。"
        )) assertTrue(body, linkedCandidate(note(1, body), current, quote = citation).isEmpty())
    }

    @Test fun completedAspectAndActionMeasureWorkForNewVerbsButNotPlansOrReportedActions() {
        val current = note(2, laterSample)
        for (body in listOf("我先拿边角料压了一遍纹路，才敢处理成品。", "我在木框上绷过两次布才找到张力。", "我隔着垫布熨了三回。"))
            assertEquals(body, 1, linkedCandidate(note(1, body), current).size)
        for (body in listOf("我打算在木框上绷两次布。", "我想象自己隔着垫布熨了三回。", "我有两份布样。",
            "我朋友先拿废布熨了三回。", "我看见他拿木片刮了一遍。", "我从来没在木框上绷过两次布。"))
            assertTrue(body, linkedCandidate(note(1, body), current).isEmpty())
    }

    @Test fun weakCardExpiresAndIsSuppressedOnCorrectionRejectionFactAndUnrelatedThread() {
        val old = note(1, firstSample)
        val current = note(2, laterSample).copy(processing = TurnProcessing("home"))
        val tag = linkedCandidate(old, current).single()
        val history = listOf(old, current.copy(tags = listOf(tag)))
        fun next(query: String, records: List<PebbleRecord> = history, stamp: String = "2026-12-02", thread: String = "home") =
            NotebookIntelligence.context(query, null, records, asOf = stamp, currentConversationId = thread).tentative
        assertTrue(next("我下次怎么选？", stamp = "2026-12-18").isEmpty())
        assertTrue(next("我下次怎么选？", records = history + (3..10).map { note(it, "登记完成。") }).isEmpty())
        assertTrue(next("我收回上次的判断。").isEmpty())
        assertTrue(next("柜子的编号是什么？").isEmpty())
        assertTrue(next("周末去玩飞盘该怎么穿？", thread = "different").isEmpty())
        assertEquals(1, next("这次也要控制返工代价，怎么选？", thread = "different").size)
        assertTrue(next("怎么选？", records = listOf(old, current.copy(tags = listOf(tag.copy(excluded = true))))).isEmpty())
        assertTrue(next("怎么选？", records = listOf(old, current.copy(tags = listOf(tag.copy(userReviewed = true))))).isEmpty())
        val many = (2..8).map { n -> note(n, "我切了第${n}条边料。").let { r -> r.copy(tags = linkedCandidate(old, r)) } }
        assertTrue(many.all { it.tags.size == 1 })
        assertTrue(ProfileMemory.signals(listOf(old) + many).isEmpty())
    }

    @Test fun storesAnAbstractiveGuessButRequiresIndependentEvidenceForReuse() {
        val first = note(1, "汇报时我跳过背景页，先看重点。")
        val template = ProfileClaim("协作·降低阅读成本", "汇报时", "prefer", "hypothesis")
        val guess = SuggestedTag("汇报时可能想快速定位决策点", first.rawText, template)
        val proposed = tagsFor(first, guess).single()
        assertFalse(proposed.name in first.rawText)
        assertEquals(template, proposed.profile)
        assertTrue(ProfileMemory.signals(listOf(first.copy(tags = listOf(proposed)))).isEmpty())
        val accepted = first.copy(tags = listOf(proposed.copy(reviewState = TagReviewState.CONFIRMED, userReviewed = true)))
        assertEquals("已确认", ProfileMemory.signals(listOf(accepted)).single().status)
        val next = note(2, "汇报时我先看结论再翻附件。")
        assertTrue(ProfileMemory.signals(listOf(first, note(3, first.rawText))).isEmpty())
        val memory = NotebookIntelligence.context("这次汇报怎么整理？", null, listOf(first, next))
        assertEquals(75, memory.profile.single().score)
        assertEquals(setOf(first.bodySource, next.bodySource), memory.usedSources.toSet())
        assertEquals(listOf(first.rawText, next.rawText), memory.history.map { it.text })
    }

    @Test fun guardsNegationSpeakersHypotheticalsAndTruncatedQuotes() {
        val opposed = note(1, "我不希望先看结论。")
        assertEquals("avoid", opposed.tags.single().profile?.direction)
        val claim = ProfileClaim("沟通·先看结论", "一般", "prefer", "explicit")
        assertTrue(tagsFor(opposed, SuggestedTag("先看重点", "希望先看结论", claim)).isEmpty())
        assertTrue(tagsFor(opposed, SuggestedTag("先看重点", opposed.rawText, claim)).isEmpty())
        for (text in listOf("他把材料打印了。", "我没选线上会议。", "助手让我先看重点。", "不是说我喜欢纸本。",
            "老师说：“我打印了。\n我喜欢纸本。别忘记。”", "如果我先看结论会不会漏信息？")) {
            assertTrue(text, note(2, text).tags.isEmpty())
        }
        assertTrue(note(3, "我喜欢纸本。", "android_share").tags.isEmpty())
        assertTrue(tagsFor(note(3, "我喜欢纸本。", "android_share"), SuggestedTag("偏好纸本", "我喜欢纸本。",
            ProfileClaim("学习·纸本阅读", "一般", "prefer", "explicit"))).isEmpty())
    }

    @Test fun reviewExclusionEditAndWithdrawalChangeTheNextTurn() {
        val first = note(1, "周末我喜欢纸本。")
        val tag = first.tags.single()
        assertEquals(80, ProfileMemory.signals(listOf(first)).single().score)
        val reviewed = tag.copy(userReviewed = true, reviewState = TagReviewState.NEEDS_REVIEW)
        val copy = tag.copy(id = "another-model-output")
        assertTrue(ProfileMemory.signals(listOf(first.copy(tags = listOf(reviewed, copy)))).isEmpty())
        assertTrue(ProfileMemory.signals(listOf(first.copy(tags = listOf(tag.copy(excluded = true), copy)))).isEmpty())
        assertTrue(ProfileMemory.signals(listOf(first.copy(bodySource = SourceRef("source-1", 2)))).isEmpty())
        val withdrawn = note(2, "周末我不再喜欢纸本。")
        assertEquals("neutral", ProfileMemory.signals(listOf(first, withdrawn)).single().direction)
        val otherScope = note(3, "工作日我不喜欢纸本。")
        assertEquals(setOf("周末", "工作日"), ProfileMemory.signals(listOf(first, otherScope)).map { it.scope }.toSet())
    }

    @Test fun weakerHintsCannotVoteThemselvesIntoTheProfile() {
        val guesses = (1..9).map { n ->
            val r = note(n, "我今天路过第${n}个展区。")
            val t = SuggestedTag("看展时可能偏爱独处", r.rawText, ProfileClaim("看展·独处", "一般", "prefer", "hypothesis"))
            r.copy(tags = tagsFor(r, t))
        }
        assertTrue(guesses.all { it.tags.size == 1 })
        assertTrue(ProfileMemory.signals(guesses).isEmpty())
    }

    @Test fun longHistoryRanksRareEvidenceButRetainsFullCurrentInput() {
        val original = "颜色是金丝雀黄，取物在铜钟下。"
        val prior = listOf(note(1, original)) + (2..25).map { note(it, "话剧排练签到，今天又来一位。") }
        val ctx = NotebookIntelligence.context("金丝雀黄的物件在哪取？", null, prior, historyBudget = 110)
        assertTrue(ctx.history.any { it.text == original })
        assertTrue(ctx.history.size < prior.size)
        val short = NotebookIntelligence.context("帮我回顾。", null, prior)
        assertEquals(prior.map { it.rawText }, short.history.map { it.text })
    }

    @Test fun compactHistoryCarriesTheLatestCorrectionAndTheIndependentFact() {
        val old = note(1, "收回上次对包装的判断。出货以后我再核对颜色。")
        val correction = note(2, "更正一下。批量裁切时我愿意先编号。只修一片时，我还是随手量。")
        val imported = note(3, "更正一下。仓储改为套号。", "android_share")
        val query = note(4, "我刚才说错了吗？")
        val reported = note(5, "同事说，更正一下，本周换样箱。")
        val fact = note(6, "量具锁在沉香柜的下层。")
        val noise = (7..19).map { note(it, "储物格登记过一袋备用件。") }
        val notes = listOf(old, correction, imported, query, reported, fact) + noise
        val picked = NotebookIntelligence.context("沉香柜里有什么？", null, notes, historyBudget = 220).history
        assertTrue(picked.any { it.id == correction.id && it.text == correction.rawText })
        assertTrue(picked.any { it.id == fact.id && it.text == fact.rawText })
        assertTrue(picked.none { it.id in setOf(old.id, imported.id, query.id, reported.id) })
        val short = NotebookIntelligence.context("沉香柜里有什么？", null, listOf(fact, correction))
        assertEquals(listOf(correction.rawText, fact.rawText), short.history.map { it.text })
    }

    @Test fun partialCorrectionUsesWholeSentencesAndRealBudget() {
        val prefix = "橱窗的说明牌另行清点。".repeat(24)
        val adjustment = "我收回之前的说法。翘边就换夹具；平整时依然直接贴。"
        val correction = note(1, prefix + adjustment + "附录暂存。".repeat(35))
        val fact = note(2, "打孔机钥匙在黄铜盒。")
        val picked = NotebookIntelligence.context("黄铜盒里是什么？", null, listOf(correction, fact), 250).history
        val excerpt = picked.single { it.id == correction.id }
        assertTrue(excerpt.text.startsWith("…"))
        assertTrue(excerpt.text.contains(adjustment))
        assertTrue(excerpt.text.endsWith("…"))
        assertTrue(picked.any { it.id == fact.id })
        fun cost(e: HistoryEntry): Int {
            val fields = listOf(e.id, e.source.sourceId, e.date, e.origin, e.text) + e.topics + e.confirmedTopics
            return 16 + fields.sumOf { it.codePointCount(0, it.length) }
        }
        assertTrue(cost(excerpt) <= 150)
        assertTrue(picked.sumOf(::cost) <= 250)
    }

    @Test fun aCorrectionTakingMoreThanItsShareCannotEvictACompleteFact() {
        val uncut = note(1, "更正一下。" + "补写新的条件".repeat(50) + "。")
        val fact = note(2, "琴弦的长度登记在栗木盒里。")
        val ctx = NotebookIntelligence.context("栗木盒放的是什么？", null, listOf(uncut, fact), 150)
        assertTrue(ctx.history.any { it.text == fact.rawText })
        assertTrue(ctx.history.none { it.text.trim('…') == "更正一下。" })
    }

    @Test fun exportSeparatesTopicsFromLiveAndSupersededProfileTags() {
        val old = note(1, "周末我喜欢纸本。")
        val oldTag = old.tags.single().copy(name = "旧判断", reviewState = TagReviewState.CONFIRMED)
        val updated = old.copy(rawText = "本周我打印了讲义。", bodySource = SourceRef("source-1", 2))
        val pending = NotebookIntelligence.localProfileTags(updated, updated.bodySource!!).single().copy(name = "待核实判断")
        val record = updated.copy(tags = listOf(oldTag, pending))
        val repository = SnapshotCoreRepository()
        repository.write { tx ->
            for (r in listOf(old, record)) tx.putSource(CapturedSource(r.bodySource!!, r.id, r.rawText, r.captureMethod, r.capturedAt))
            tx.putRecord(record)
        }
        val md = repository.read { memoryMarkdown(it, listOf(record)) }
        assertFalse(md.contains("旧判断"))
        assertTrue(md.substringAfter("## 待核实的画像提议").substringBefore("## 待核对").contains("待核实判断"))
        assertFalse(md.substringAfter("## 待核对的主题和依据").contains("待核实判断"))
        assertFalse(md.substringAfter("## 主题出现次数").substringBefore("## 待核实").contains("待核实判断"))
    }
}
