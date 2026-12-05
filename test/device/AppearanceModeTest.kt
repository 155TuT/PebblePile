package com.pebblepile.android

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.runner.RunWith
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@RunWith(AndroidJUnit4::class)
class AppearanceModeTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val pixelsPerDp get() = ApplicationProvider.getApplicationContext<Context>().resources.displayMetrics.density

    private fun checkVisibleRails(standardSize: Boolean) {
        fun bounds(tag: String) = ui.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val mode = bounds("color_mode_track")
        val thumb = bounds("color_mode_thumb")
        val size = bounds("text_scale_slider_track")
        assertEquals("左端", mode.left, size.left, 1f)
        assertEquals("右端", mode.right, size.right, 1f)
        if (standardSize) {
            assertEquals(152f * pixelsPerDp, mode.width, 1f)
            assertEquals(36f * pixelsPerDp, mode.height, 1f)
            assertEquals(44f * pixelsPerDp, thumb.width, 1f)
            assertEquals(28f * pixelsPerDp, thumb.height, 1f)
        }
        assertEquals(8f * pixelsPerDp, size.height, 1f)
        assertTrue(bounds("text_scale_slider").height >= 48f * pixelsPerDp - 1f)
        for (option in PebbleColorMode.entries) {
            val hit = ui.onNodeWithText(option.label).fetchSemanticsNode().boundsInRoot
            assertTrue(hit.height >= 48f * pixelsPerDp - 1f)
            assertTrue(hit.width >= 48f * pixelsPerDp - 1f)
        }
    }

    @Test fun narrowLayoutKeepsTheTriStateControlAndItsFieldLabelVisibleAtLargeType() {
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            activity.onActivity { it.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 1.7f)) {
                    PebbleComponentTheme { Box(Modifier.width(280.dp)) {
                        SettingsHomeScreen(PebbleSettings(), {}, {}, {}, {}, {}, {})
                    } }
                }
            } }
            val control = ui.onNodeWithTag("color_mode_switch").fetchSemanticsNode().boundsInRoot
            val label = ui.onNodeWithText("颜色模式").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val icon = ui.onNodeWithTag("settings_icon_Appearance").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(icon.right <= label.left)
            assertTrue(label.bottom <= control.top)
            assertTrue(control.right >= label.right)
            for (mode in PebbleColorMode.entries) {
                val bounds = ui.onNodeWithText(mode.label).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                assertTrue(bounds.left >= control.left && bounds.right <= control.right)
            }
            checkVisibleRails(standardSize = false)
        }
    }

    @Test fun explicitModesRecolorSystemBarsAndPersistOnRecreation() {
        val store = PebbleSettingsStore(ApplicationProvider.getApplicationContext<Context>())
        val initial = store.load()
        try {
            store.save(initial.copy(textScale = PebbleTextScale.STANDARD))
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                ui.onNodeWithContentDescription("设置").performClick()
                val label = ui.onNodeWithText("颜色模式").fetchSemanticsNode().boundsInRoot
                val icon = ui.onNodeWithTag("settings_icon_Appearance").fetchSemanticsNode().boundsInRoot
                val control = ui.onNodeWithTag("color_mode_switch").fetchSemanticsNode().boundsInRoot
                val sizeIcon = ui.onNodeWithTag("settings_icon_TextSize").fetchSemanticsNode().boundsInRoot
                assertEquals(icon.left, sizeIcon.left, 1f)
                assertTrue(icon.right <= label.left && label.right <= control.left)
                checkVisibleRails(standardSize = true)
                fun dragThumb(toEnd: Boolean, expected: PebbleTextScale) {
                    val slider = ui.onNodeWithTag("text_scale_slider")
                    slider.performTouchInput {
                        val inset = 20.dp.toPx()
                        val left = Offset(inset, center.y)
                        val right = Offset(center.x * 2 - inset, center.y)
                        if (toEnd) swipe(left, right, 420) else swipe(right, left, 420)
                    }
                    ui.waitForIdle()
                    assertEquals("实际拖动后的字号，控件状态 " +
                        slider.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.StateDescription],
                        expected, store.load().textScale)
                }
                dragThumb(true, PebbleTextScale.EXTRA_LARGE)
                checkVisibleRails(standardSize = false)
                dragThumb(false, PebbleTextScale.STANDARD)
                for (mode in listOf(PebbleColorMode.DARK, PebbleColorMode.LIGHT, PebbleColorMode.SYSTEM)) {
                    ui.onNodeWithText(mode.label).performClick().assertIsSelected()
                    ui.waitForIdle()
                    activity.onActivity {
                        val systemDark = (it.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                            android.content.res.Configuration.UI_MODE_NIGHT_YES
                        val lightIconsBackground = mode == PebbleColorMode.LIGHT || (mode == PebbleColorMode.SYSTEM && !systemDark)
                        val bars = WindowCompat.getInsetsController(it.window, it.window.decorView)
                        assertEquals(lightIconsBackground, bars.isAppearanceLightStatusBars)
                        assertEquals(lightIconsBackground, bars.isAppearanceLightNavigationBars)
                        assertEquals(mode, store.load().colorMode)
                    }
                }
                ui.onNodeWithText(PebbleColorMode.DARK.label).performClick()
                activity.recreate()
                ui.onNodeWithText(PebbleColorMode.DARK.label).assertIsSelected()
            }
        } finally {
            store.save(initial)
        }
    }
}
