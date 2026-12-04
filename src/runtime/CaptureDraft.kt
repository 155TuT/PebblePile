package com.pebblepile.android

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import java.util.UUID

internal data class CaptureDraft(
    val text: String = "",
    val captureMethod: String = "app_home_record",
    val operationId: String = UUID.randomUUID().toString(),
) {
    fun edit(text: String): CaptureDraft = if (text == this.text) this else CaptureDraft(text)
}

/** Keep the request ID alongside its text so a cold-start retry replays the same save. */
internal class CaptureDraftStore(context: Context) {
    private companion object {
        val lock = Any()
    }

    private val preferences = context.getSharedPreferences("pebblepile_capture_draft", Context.MODE_PRIVATE)

    // The unscoped keys also restore drafts written on the original welcome screen.
    private fun key(conversationId: String?, name: String) = conversationId?.let { "conversation/$it/$name" } ?: name

    fun load(conversationId: String? = null): CaptureDraft = synchronized(lock) {
        CaptureDraft(
            preferences.getString(key(conversationId, "text"), null).orEmpty(),
            preferences.getString(key(conversationId, "captureMethod"), null)
                ?: if (conversationId == null && preferences.getString("mode", null) == "Chat") "app_home_dialog" else "app_home_record",
            preferences.getString(key(conversationId, "operationId"), null) ?: UUID.randomUUID().toString(),
        )
    }

    fun save(draft: CaptureDraft, conversationId: String? = null) = synchronized(lock) {
        val edit = preferences.edit()
        if (conversationId == null) edit.remove("mode")
        if (draft.text.isEmpty()) {
            for (name in listOf("text", "captureMethod", "operationId")) edit.remove(key(conversationId, name))
        } else {
            edit.putString(key(conversationId, "text"), draft.text)
                .putString(key(conversationId, "captureMethod"), draft.captureMethod)
                .putString(key(conversationId, "operationId"), draft.operationId)
        }
        edit.apply()
    }

    fun clearSubmitted(conversationId: String?, operationId: String): Unit = synchronized(lock) {
        if (preferences.getString(key(conversationId, "operationId"), null) == operationId) {
            save(CaptureDraft(), conversationId)
        }
    }

    fun observe(conversationId: String?, changed: (CaptureDraft) -> Unit): () -> Unit {
        val operationKey = key(conversationId, "operationId")
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == operationKey || key == null) changed(load(conversationId))
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        changed(load(conversationId))
        return { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
}

@Composable
internal fun rememberCaptureDraft(store: CaptureDraftStore, conversationId: String?): CaptureDraft {
    val current = remember(store, conversationId) { mutableStateOf(store.load(conversationId)) }
    DisposableEffect(store, conversationId) {
        val unsubscribe = store.observe(conversationId) { current.value = it }
        onDispose { unsubscribe() }
    }
    return current.value
}
