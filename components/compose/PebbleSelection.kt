package com.pebblepile.android

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PebbleSegmented(
    options: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true,
) {
    FlowRow(modifier.selectableGroup().padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEachIndexed { i, label ->
            val selected = i == selectedIndex
            val interactions = remember { MutableInteractionSource() }
            val focused by interactions.collectIsFocusedAsState()
            val pressed by interactions.collectIsPressedAsState()
            val radius = 12.dp
            val shape = RoundedCornerShape(radius)
            val relief = choiceRelief(enabled, selected, pressed, Relief.Flat)
            val background = when {
                !enabled -> PebbleVisuals.SurfaceMuted
                selected -> PebbleVisuals.MossSoft
                !selected && !pressed -> Color.Transparent
                else -> PebbleVisuals.Sand
            }
            val ink = when {
                !enabled -> PebbleVisuals.Outline
                selected -> PebbleVisuals.Moss
                else -> PebbleVisuals.Ink
            }
            Row(Modifier.widthIn(min = 68.dp).heightIn(min = 48.dp).pebbleSurface(relief, radius, background).pebbleFocus(focused, radius)

                .clip(shape).selectable(selected, interactions, indication = null, enabled = enabled,
                    role = Role.Tab, onClick = { onSelect(i) })
                .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically) {
                PebbleText(label, color = ink,
                    style = if (selected) MaterialTheme.typography.labelLarge else MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
fun PebbleCheckbox(label: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier,
                   enabled: Boolean = true) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val pressed by source.collectIsPressedAsState()
    Row(modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).pebbleFocus(focused).toggleable(checked, source, indication = null,
        enabled = enabled, role = Role.Checkbox, onValueChange = onChange).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        val color = when { !enabled -> PebbleVisuals.SurfaceMuted; checked -> PebbleVisuals.MossSoft; else -> PebbleVisuals.Sand }
        Box(Modifier.size(24.dp).pebbleSurface(choiceRelief(enabled, checked, pressed, Relief.Raised), 8.dp, color),
            contentAlignment = Alignment.Center) {
            if (checked) PebbleIcon(PebbleGlyph.Check, Modifier.size(16.dp), if (enabled) PebbleVisuals.Moss else PebbleVisuals.Outline)
        }
        PebbleText(label, color = if (enabled) PebbleVisuals.Ink else PebbleVisuals.Outline)
    }
}

@Composable
fun PebbleRadio(label: String, selected: Boolean, onSelect: () -> Unit, modifier: Modifier = Modifier,
                enabled: Boolean = true) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val pressed by source.collectIsPressedAsState()
    Row(modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).pebbleFocus(focused).selectable(selected, source, indication = null,
        enabled = enabled, role = Role.RadioButton, onClick = onSelect).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(24.dp).pebbleSurface(choiceRelief(enabled, selected, pressed, Relief.Raised), 12.dp), contentAlignment = Alignment.Center) {
            if (selected) Spacer(Modifier.size(12.dp).background(if (enabled) PebbleVisuals.Moss else PebbleVisuals.Outline, CircleShape))
        }
        PebbleText(label, color = if (enabled) PebbleVisuals.Ink else PebbleVisuals.Outline)
    }
}

@Composable
fun PebbleSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier,
                 enabled: Boolean = true) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val pressed by interactions.collectIsPressedAsState()
    val state = if (checked) "已开启" else "已关闭"
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).pebbleFocus(focused)
        .toggleable(checked, interactions, indication = null, enabled = enabled, role = Role.Switch, onValueChange = onChange)
        .semantics { stateDescription = state }.padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        PebbleText(label, Modifier.weight(1f), color = if (enabled) PebbleVisuals.Ink else PebbleVisuals.Outline)
        val position by animateDpAsState(if (checked) 24.dp else 0.dp, tween(180), label = "switch")
        val color = if (checked && enabled) PebbleVisuals.MossSoft else PebbleVisuals.SurfaceMuted
        Box(Modifier.size(56.dp,32.dp).clip(CircleShape)
            .pebbleSurface(choiceRelief(enabled, checked, pressed, Relief.Flat), 16.dp, color)
            .padding(4.dp)) {
            Spacer(Modifier.offset { IntOffset(position.roundToPx(), 0) }.size(24.dp)
                .pebbleSurface(if (enabled) Relief.Primary else Relief.Flat, 12.dp,
                    if (checked && enabled) PebbleVisuals.Moss else if (PebbleVisuals.dark) PebbleVisuals.Outline else PebbleVisuals.Content))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PebbleSlider(
    label: String, value: Float, onValueChange: (Float) -> Unit, valueLabel: String,
    modifier: Modifier = Modifier, valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0, enabled: Boolean = true, showLabel: Boolean = true, sliderTag: String? = null, onValueChangeFinished: (() -> Unit)? = null,
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val dragged by interactions.collectIsDraggedAsState()
    val pressed by interactions.collectIsPressedAsState()
    Column(modifier.fillMaxWidth()) {
        if (showLabel) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PebbleText(label, Modifier.weight(1f))
            PebbleText(valueLabel, color = PebbleVisuals.Muted)
        }
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
            // Material measures its track between the thumb centres. Draw the visible rail across
            // the full control and keep the active part under the native thumb as it moves.
            val thumbSlot = 40.dp
            val fraction = if (valueRange.endInclusive > valueRange.start)
                ((value - valueRange.start) / (valueRange.endInclusive - valueRange.start)).coerceIn(0f, 1f) else 0f
            val inset = minOf(maxWidth, thumbSlot) / 2
            val filled = when (fraction) {
                0f -> 0.dp
                1f -> maxWidth
                else -> inset + (maxWidth - inset * 2) * fraction
            }
            Box(Modifier.fillMaxWidth().height(8.dp)
                .then(if (sliderTag == null) Modifier else Modifier.testTag("${sliderTag}_track"))
                .pebbleSurface(Relief.Flat, 4.dp, PebbleVisuals.SurfaceMuted)) {
                Spacer(Modifier.width(filled).fillMaxHeight()
                    .background(if (enabled) PebbleVisuals.Moss else PebbleVisuals.Outline, CircleShape))
            }
            Slider(value, onValueChange, Modifier.then(if (sliderTag == null) Modifier else Modifier.testTag(sliderTag)).fillMaxWidth().heightIn(min = 48.dp).pebbleFocus(focused)
                .semantics { contentDescription = label; stateDescription = valueLabel },
                valueRange = valueRange, steps = steps, enabled = enabled, interactionSource = interactions,
                onValueChangeFinished = onValueChangeFinished,
                thumb = {
                    Spacer(Modifier.width(thumbSlot).pebbleShadowSpace().fillMaxWidth().height(32.dp)
                        .pebbleSurface(choiceRelief(enabled, false, dragged || pressed, Relief.Raised), 12.dp, PebbleVisuals.Moss))
                },
                track = { Spacer(Modifier.fillMaxWidth().height(8.dp)) })
        }
    }
}

/** M4 scope choices: each option stands on its own surface inside the caller's selectableGroup. */
@Composable
fun PebbleChoiceTile(label: String, selected: Boolean, onSelect: () -> Unit, modifier: Modifier = Modifier,
                     enabled: Boolean = true) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val pressed by source.collectIsPressedAsState()
    val shape = RoundedCornerShape(16.dp)
    val surface = when { !enabled -> PebbleVisuals.SurfaceMuted; selected -> PebbleVisuals.MossSoft; else -> PebbleVisuals.Sand }
    val relief = choiceRelief(enabled, selected, pressed, Relief.Raised)
    Box(modifier.pebbleShadowSpace().sizeIn(minWidth = 48.dp, minHeight = 64.dp).pebbleSurface(relief, color = surface)
        .pebbleFocus(focused)
        .clip(shape).selectable(selected, source, indication = null, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
        .padding(12.dp), contentAlignment = Alignment.Center) {
        PebbleText(label, color = when { !enabled -> PebbleVisuals.Outline; selected -> PebbleVisuals.Moss; else -> PebbleVisuals.Ink },
            style = MaterialTheme.typography.labelLarge)
    }
}
