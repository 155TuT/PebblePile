package com.pebblepile.android

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pebblepile.android.algorithm.ProfileMemory
import com.pebblepile.android.algorithm.ProfileSignal
import com.pebblepile.android.algorithm.WelcomeEvent
import com.pebblepile.android.algorithm.welcomeRecommendations
import com.pebblepile.android.service.CoreApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import java.time.LocalDate

@Composable
internal fun WelcomeSuggestions(api: CoreApi, onChoose: (String) -> Unit, modifier: Modifier = Modifier, rotate: Boolean = true) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var events by remember(context) { mutableStateOf(emptyList<WelcomeEvent>()) }
    LaunchedEffect(context, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            callbackFlow<Unit> {
                val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) { trySend(Unit) }
                }
                context.contentResolver.registerContentObserver(welcomeEventsUri(context), true, observer)
                trySend(Unit)
                awaitClose { context.contentResolver.unregisterContentObserver(observer) }
            }.conflate().collect {
                events = try {
                    withContext(Dispatchers.IO) { readWelcomeEvents(context) }
                } catch (failure: android.database.SQLException) {
                    emptyList()
                }
            }
        }
    }
    var profile by remember(api) { mutableStateOf(emptyList<ProfileSignal>()) }
    LaunchedEffect(api, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                api.observeLibraryChanges().conflate().collect {
                    profile = withContext(Dispatchers.IO) { ProfileMemory.signals(api.queryRecords().records.asReversed()) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { profile = emptyList() }
        }
    }
    val choices = remember(events, profile) { welcomeRecommendations(events, profile) }
    var offset by rememberSaveable { mutableIntStateOf(0) }
    fun advance() { if (choices.rotates) offset = (offset.mod(choices.general.size) + 2) % choices.general.size }
    val accessibility = LocalAccessibilityManager.current
    val reader = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var exploring by remember { mutableStateOf(reader.isTouchExplorationEnabled) }
    DisposableEffect(reader) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { exploring = it }
        reader.addTouchExplorationStateChangeListener(listener)
        onDispose { reader.removeTouchExplorationStateChangeListener(listener) }
    }
    val interval = accessibility?.calculateRecommendedTimeoutMillis(12_000, containsIcons = true,
        containsText = true, containsControls = true) ?: 12_000L
    LaunchedEffect(choices, rotate, interval, lifecycle, offset, exploring) {
        if (rotate && choices.rotates && !exploring && interval < Long.MAX_VALUE) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { delay(interval); advance() }
        }
    }
    BoxWithConstraints(modifier.fillMaxWidth().testTag("welcome")) {
        val compact = maxHeight < 224.dp
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(top = if (compact) 8.dp else 24.dp, bottom = if (compact) 8.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp)) {
            if (!compact) {
                val today = LocalDate.now()
                PebbleText("${today.monthValue} 月 ${today.dayOfMonth} 日", color = PebbleVisuals.Muted)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    PebbleText("今天想记下什么？", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
                    if (choices.rotates) PebbleIconButton(PebbleGlyph.Retry, "换一组", ::advance,
                        style = PebbleIconButtonStyle.Plain)
                }
            }
            choices.cards(offset).forEach { event ->
                key(event.id) { WelcomeEventCard(event) { onChoose(event.prompt) } }
            }
            if (compact && choices.rotates) PebbleIconButton(PebbleGlyph.Retry, "换一组", ::advance,
                Modifier.align(Alignment.End), style = PebbleIconButtonStyle.Plain)
        }
    }
}

@Composable
private fun WelcomeEventCard(event: WelcomeEvent, onClick: () -> Unit) {
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val focused by interactions.collectIsFocusedAsState()
    val glyph = when (event.icon) {
        "choice" -> PebbleGlyph.Subject
        "plan" -> PebbleGlyph.Tasks
        "memory" -> PebbleGlyph.Memory
        "conversation" -> PebbleGlyph.Chat
        else -> PebbleGlyph.Timeline
    }
    Row(Modifier.fillMaxWidth().testTag("welcome_event_${event.id}").heightIn(min = 68.dp)
        .pebbleSurface(if (pressed) Relief.Inset else Relief.Raised, 24.dp)
        .pebbleFocus(focused, 24.dp).clip(RoundedCornerShape(24.dp))
        .clickable(interactions, indication = null, role = Role.Button, onClick = onClick)
        .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        PebbleIcon(glyph)
        PebbleText(event.title, Modifier.weight(1f))
        PebbleIcon(PebbleGlyph.ChevronRight)
    }
}
