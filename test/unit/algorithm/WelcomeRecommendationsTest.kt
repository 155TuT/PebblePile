package com.pebblepile.android.algorithm

import org.junit.Assert.*
import org.junit.Test

class WelcomeRecommendationsTest {
    private val specific = WelcomeEvent("test", "写下步骤", "我的第一步是", "plan", 0, "计划·拆成步骤", "prefer", "工作")
    private val catalog = initialWelcomeEvents.filter { it.dimension.isEmpty() } + specific
    private fun signal(scope: String, direction: String = "prefer") = ProfileSignal(
        specific.dimension, scope, direction, "分步安排", "已确认", 100, emptyList(), emptyList(),
    )

    @Test fun generalCardsRotateAcrossEveryEntryAndIgnoreWithdrawnAndOtherScopes() {
        for (signals in listOf(emptyList(), listOf(signal("学习")), listOf(signal("工作", "neutral")))) {
            val choices = welcomeRecommendations(catalog, signals)
            assertTrue(choices.rotates)
            assertTrue(choices.pinned.isEmpty())
            assertEquals(catalog.filter { it.dimension.isEmpty() }.toSet(),
                (0 until choices.general.size).flatMap { choices.cards(it * 2) }.toSet())
        }
    }

    @Test fun scopedProfilePinsTheMatchingCardAndRemovalsTakeEffect() {
        val matched = welcomeRecommendations(catalog, listOf(signal("工作")))
        assertFalse(matched.rotates)
        assertEquals(specific, matched.cards(3).first())
        assertTrue(welcomeRecommendations(catalog - specific, listOf(signal("工作"))).rotates)
        assertTrue(welcomeRecommendations(emptyList(), listOf(signal("工作"))).cards(0).isEmpty())
    }
}
