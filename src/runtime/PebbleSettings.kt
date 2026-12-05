package com.pebblepile.android

import android.content.Context

enum class PebbleTextScale(val label: String, val multiplier: Float) {
    STANDARD("标准", 1f),
    LARGE("大号", 1.25f),
    EXTRA_LARGE("特大", 1.5f),
}

enum class PebbleColorMode(val label: String) { SYSTEM("系统"), LIGHT("浅色"), DARK("深色") }

data class PebbleSettings(
    val textScale: PebbleTextScale = PebbleTextScale.STANDARD,
    val colorMode: PebbleColorMode = PebbleColorMode.SYSTEM,
)

class PebbleSettingsStore(context: Context) {
    private val preferences = context.getSharedPreferences("pebblepile_settings", Context.MODE_PRIVATE)

    fun load(): PebbleSettings = PebbleSettings(
        colorMode = PebbleColorMode.entries.firstOrNull { it.name == preferences.getString(KEY_MODE, null) } ?: PebbleColorMode.SYSTEM,
        textScale = PebbleTextScale.entries.firstOrNull {
            it.name == preferences.getString(KEY_TEXT_SCALE, null)
        } ?: PebbleTextScale.STANDARD,
    )

    fun save(settings: PebbleSettings) {
        preferences.edit()
            .putString(KEY_MODE, settings.colorMode.name)
            .putString(KEY_TEXT_SCALE, settings.textScale.name)
            .apply()
    }

    private companion object {
        const val KEY_MODE = "color_mode"
        const val KEY_TEXT_SCALE = "text_scale"
    }
}
