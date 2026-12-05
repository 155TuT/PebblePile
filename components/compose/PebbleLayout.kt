package com.pebblepile.android

import androidx.compose.foundation.border
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp

@Composable
fun PebbleTopBar(
    title: String, modifier: Modifier = Modifier, leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(modifier.fillMaxWidth().heightIn(min = 64.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        leading?.invoke()
        PebbleText(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        trailing?.invoke()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PebbleToolbar(modifier: Modifier = Modifier, content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(modifier.pebbleShadowSpace().heightIn(min = 64.dp).pebbleSurface(Relief.Raised, 32.dp).padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content)
}

@Composable
fun PebbleComposer(
    value: String, onValueChange: (String) -> Unit, onSubmit: () -> Unit,
    onAdd: () -> Unit, onVoice: () -> Unit, modifier: Modifier = Modifier,
    submitting: Boolean = false, enabled: Boolean = true, error: String? = null,
    hasAttachments: Boolean = false, focusAtEndRequest: Int = 0,
    attachmentContent: (@Composable () -> Unit)? = null,
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val hasContent = value.isNotBlank() || hasAttachments
    val canSend = hasContent && error == null && enabled && !submitting
    val requester = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var editor by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    val displayed = if (editor.text == value) editor else TextFieldValue(value, TextRange(value.length))
    SideEffect { if (editor.text != value) editor = displayed }
    LaunchedEffect(focusAtEndRequest) {
        if (focusAtEndRequest > 0) {
            editor = TextFieldValue(value, TextRange(value.length))
            requester.requestFocus()
            keyboard?.show()
        }
    }
    Column(modifier.fillMaxWidth()) {
        val keyboardFocus = focused && LocalInputModeManager.current.inputMode == InputMode.Keyboard
        Column(Modifier.fillMaxWidth().testTag("note_composer")
            .pebbleSurface(Relief.Inset, 32.dp).pebbleFocus(keyboardFocus, 32.dp)
            .then(if (error == null) Modifier else Modifier.border(1.dp, PebbleVisuals.Danger, RoundedCornerShape(32.dp)))) {
            if (hasAttachments && attachmentContent != null) {
                Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp)) { attachmentContent() }
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.Bottom) {
                PebbleIconButton(PebbleGlyph.Add, "添加材料", onAdd, enabled = enabled, round = true)
                BasicTextField(
                    value = displayed, onValueChange = { next ->
                        editor = next
                        if (next.text != value) onValueChange(next.text)
                    },
                    minLines = 1, maxLines = 5, enabled = enabled,
                    interactionSource = interactions, visualTransformation = PebbleEditableText,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = PebbleVisuals.Ink),
                    cursorBrush = SolidColor(PebbleVisuals.Moss),
                    modifier = Modifier.weight(1f).padding(vertical = 8.dp).focusRequester(requester)
                        .onPreviewKeyEvent { event ->
                            if (event.key != Key.Tab) return@onPreviewKeyEvent false
                            if (event.type == KeyEventType.KeyDown)
                                focus.moveFocus(if (event.isShiftPressed) FocusDirection.Previous else FocusDirection.Next)
                            true
                        }.semantics {
                            contentDescription = "记录原话"
                            if (error != null) error(error)
                        },
                    decorationBox = { inner ->
                        Box(Modifier.heightIn(min = 48.dp).padding(vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
                            if (value.isEmpty()) PebbleText("记点什么", color = PebbleVisuals.Muted)
                            inner()
                        }
                    },
                )
                if (!hasContent && !submitting) {
                    Box(Modifier.padding(8.dp)) {
                        PebbleIconButton(PebbleGlyph.Voice, "语音输入", onVoice,
                            style = PebbleIconButtonStyle.Plain, enabled = enabled, round = true)
                    }
                } else {
                    PebbleIconButton(if (submitting) PebbleGlyph.Clock else PebbleGlyph.Send,
                        if (submitting) "正在发送" else "发送", onSubmit, style = PebbleIconButtonStyle.Primary,
                        enabled = canSend, round = true)
                }
            }
        }
        error?.let { PebbleText(it, color = PebbleVisuals.Danger, style = MaterialTheme.typography.bodyMedium) }
    }
}

/** A shared container for record summaries, evidence, settings groups and preferences. */
@Composable
fun PebbleCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().pebbleSurface(Relief.Flat, 24.dp, PebbleVisuals.Content).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
}

/** A static quote, message or impact note. Optional actions keep their own focus and click targets. */
@Composable
fun PebbleQuote(text: String, modifier: Modifier = Modifier, source: String? = null,
                actions: (@Composable ColumnScope.() -> Unit)? = null) {
    PebbleQuote(AnnotatedString(text), modifier, source, actions)
}

@Composable
fun PebbleQuote(text: AnnotatedString, modifier: Modifier = Modifier, source: String? = null,
                actions: (@Composable ColumnScope.() -> Unit)? = null) {
    QuoteSurface(text, modifier, source, Relief.Flat, actions)
}

@Composable
internal fun QuoteSurface(text: AnnotatedString, modifier: Modifier, source: String?, relief: Relief,
                          actions: (@Composable ColumnScope.() -> Unit)?) {
    Column(modifier.widthIn(max = 640.dp).fillMaxWidth().pebbleSurface(relief, color = PebbleVisuals.SurfaceMuted).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        source?.let { PebbleText(it, color = PebbleVisuals.Muted, style = MaterialTheme.typography.bodyMedium) }
        PebbleText(text)
        actions?.invoke(this)
    }
}

@Composable
fun PebbleListRow(
    label: String, modifier: Modifier = Modifier, detail: String? = null, value: String? = null,
    icon: PebbleGlyph? = null, onClick: (() -> Unit)? = null,
) {
    Row(modifier.fillMaxWidth().heightIn(min = 64.dp).rowAction(onClick).padding(horizontal = 12.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        icon?.let { Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) { PebbleIcon(it) } }
        Column(Modifier.weight(1f)) {
            PebbleText(label)
            detail?.let { PebbleText(it, color = PebbleVisuals.Muted, style = MaterialTheme.typography.bodyMedium) }
        }
        value?.let { PebbleText(it, Modifier.widthIn(max = 104.dp), color = PebbleVisuals.Muted,
            style = MaterialTheme.typography.bodyMedium) }
        if (onClick != null) {
            Box(Modifier.width(48.dp), contentAlignment = Alignment.CenterEnd) {
                PebbleIcon(PebbleGlyph.ChevronRight)
            }
        }
    }
}

/** The row is the touch target. The leading glyph occupies its natural 24 dp. */
@Composable
fun PebbleSettingsRow(
    label: String, icon: PebbleGlyph, detail: String? = null, onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val inset = 16.dp
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).rowAction(onClick)
        .padding(horizontal = inset, vertical = if (detail == null) 4.dp else 8.dp),
        horizontalArrangement = Arrangement.spacedBy(inset),
        verticalAlignment = if (detail == null) Alignment.CenterVertically else Alignment.Top) {
        PebbleIcon(icon)
        Column(Modifier.weight(1f)) {
            PebbleText(label)
            detail?.let { PebbleText(it, color = if (onClick != null) PebbleVisuals.Moss else PebbleVisuals.Muted,
                style = MaterialTheme.typography.bodyMedium) }
        }
        if (trailing != null) trailing() else if (onClick != null) PebbleIcon(PebbleGlyph.ChevronRight)
    }
}

@Composable
private fun Modifier.rowAction(onClick: (() -> Unit)?): Modifier {
    if (onClick == null) return this
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val pressed by interactions.collectIsPressedAsState()
    return this
        .then(if (pressed) Modifier.pebbleSurface(Relief.Inset, 12.dp) else Modifier)
        .pebbleFocus(focused, 12.dp).clip(RoundedCornerShape(12.dp))
        .clickable(interactions, indication = null, role = Role.Button, onClick = onClick)
}
