package com.pebblepile.android.algorithm

import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.model.SourceRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureMetadataTest {
    @Test fun everydayTopicsQuoteTheWordsThatMatched() {
        val text = "今天和@小叶 在图书馆整理了很多笔记。".repeat(3) + "记下地铁换乘和复习安排。"
        val record = PebbleRecord("record", text, "2026-12-02", "app_home_record")
        val ref = SourceRef("body", 2)
        val indexed = CaptureMetadata.apply(record, ref)
        assertEquals(listOf("小叶"), indexed.people)
        assertEquals(mapOf("学习" to "复习", "出行" to "地铁"), indexed.tags.associate { it.name to it.sourceQuote })
        assertTrue(indexed.tags.all { it.sourceRef == ref })
    }

    @Test fun anUnrelatedNoteAndAnEmailDoNotProduceTopicsOrMentions() {
        val record = PebbleRecord("record", "门锁预算已寄给 editor@example.com", "2026-12-02", "android_share")
        val indexed = CaptureMetadata.apply(record, SourceRef("body", 1))
        assertTrue(indexed.tags.isEmpty())
        assertTrue(indexed.people.isEmpty())
    }
}
