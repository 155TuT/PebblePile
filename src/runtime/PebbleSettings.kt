package com.pebblepile.android

import android.content.Context

enum class PebbleTextScale(val label: String, val multiplier: Float) {
    STANDARD("标准", 1f),
    LARGE("大号", 1.25f),
    EXTRA_LARGE("特大", 1.5f),
}

data class PebbleSettings(
    val textScale: PebbleTextScale = PebbleTextScale.STANDARD,
)

class PebbleSettingsStore(context: Context) {
    private val preferences = context.getSharedPreferences("pebblepile_settings", Context.MODE_PRIVATE)

    fun load(): PebbleSettings = PebbleSettings(
        textScale = PebbleTextScale.entries.firstOrNull {
            it.name == preferences.getString(KEY_TEXT_SCALE, null)
        } ?: PebbleTextScale.STANDARD,
    )

    fun save(settings: PebbleSettings) {
        preferences.edit()
            .putString(KEY_TEXT_SCALE, settings.textScale.name)
            .apply()
    }

    private companion object {
        const val KEY_TEXT_SCALE = "text_scale"
    }
}
