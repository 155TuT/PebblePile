package com.pebblepile.android

import android.content.Context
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
    private val preferences = context.getSharedPreferences("pebblepile_capture_draft", Context.MODE_PRIVATE)

    fun load(): CaptureDraft = CaptureDraft(
        preferences.getString("text", null).orEmpty(),
        preferences.getString("captureMethod", null)
            ?: if (preferences.getString("mode", null) == "Chat") "app_home_dialog" else "app_home_record",
        preferences.getString("operationId", null) ?: UUID.randomUUID().toString(),
    )

    fun save(draft: CaptureDraft) {
        if (draft.text.isEmpty()) {
            preferences.edit().clear().apply()
            return
        }
        preferences.edit().putString("text", draft.text).putString("captureMethod", draft.captureMethod).remove("mode")
            .putString("operationId", draft.operationId).apply()
    }
}
