package com.pebblepile.android

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp

@Composable
internal fun ColorModeRow(mode: PebbleColorMode, onSelect: (PebbleColorMode) -> Unit) {
    val label = MaterialTheme.typography.labelLarge
    val thumbHeight = with(LocalDensity.current) { (label.lineHeight.toDp() + 2.dp).coerceAtLeast(28.dp) }
    SettingsControlRow("颜色模式", PebbleGlyph.Appearance) { width ->
        ColorModeSwitch(mode, onSelect, width, thumbHeight)
    }
}

@Composable
internal fun SettingsControlRow(label: String, icon: PebbleGlyph, control: @Composable (Dp) -> Unit) {
    val fieldFont = MaterialTheme.typography.bodyLarge.fontSize
    val optionFont = MaterialTheme.typography.labelLarge.fontSize
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 4.dp)) {
        val segment = with(LocalDensity.current) { (optionFont.toDp() * 2 + 12.dp).coerceAtLeast(48.dp) }
        val available = minOf(segment * 3 + 8.dp, maxWidth)
        val labelWidth = with(LocalDensity.current) { fieldFont.toDp() * label.length }
        if (24.dp + 16.dp + labelWidth + 16.dp + available <= maxWidth) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                PebbleIcon(icon, Modifier.testTag("settings_icon_${icon.name}"))
                PebbleText(label, Modifier.weight(1f))
                control(available)
            }
        } else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                PebbleIcon(icon, Modifier.testTag("settings_icon_${icon.name}"))
                PebbleText(label)
            }
            Box(Modifier.align(Alignment.End)) { control(available) }
        }
    }
}

@Composable
private fun ColorModeSwitch(mode: PebbleColorMode, onSelect: (PebbleColorMode) -> Unit,
    width: Dp, thumbHeight: Dp,
) {
    val segment = (width - 8.dp) / 3
    val trackHeight = thumbHeight + 8.dp
    val thumbX by animateDpAsState(segment * mode.ordinal, tween(180), label = "颜色模式")
    Box(Modifier.width(width).heightIn(min = maxOf(48.dp, trackHeight)).testTag("color_mode_switch")
        .selectableGroup().semantics { contentDescription = "颜色模式" }, contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxWidth().height(trackHeight).testTag("color_mode_track")
            .pebbleSurface(Relief.Inset, 12.dp, PebbleVisuals.SurfaceMuted).padding(4.dp)) {
            Spacer(Modifier.offset { IntOffset((thumbX + 2.dp).roundToPx(), 0) }
                .size(width = segment - 4.dp, height = thumbHeight).testTag("color_mode_thumb")
                .pebbleSurface(Relief.Raised, 8.dp, PebbleVisuals.MossSoft))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            PebbleColorMode.entries.forEach { option ->
                val interactions = remember { MutableInteractionSource() }
                val focused by interactions.collectIsFocusedAsState()
                Box(Modifier.weight(1f).heightIn(min = maxOf(48.dp, trackHeight)).pebbleFocus(focused, 8.dp).clip(RoundedCornerShape(8.dp))
                    .selectable(selected = option == mode, interactionSource = interactions, indication = null,
                        role = Role.RadioButton, onClick = { onSelect(option) }), contentAlignment = Alignment.Center) {
                    PebbleText(option.label, color = if (option == mode) PebbleVisuals.Moss else PebbleVisuals.Muted,
                        style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}
