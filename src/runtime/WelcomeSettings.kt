package com.pebblepile.android

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext

internal enum class UsePurpose(val label: String) {
    JOURNAL("记录日常"), REFLECT("回顾与复盘"), PREFERENCES("梳理个人偏好")
}

internal data class WelcomeSettings(
    val guideFinished: Boolean,
    val purpose: UsePurpose?,
)

internal class WelcomeSettingsStore(context: Context) {
    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences("pebble_welcome", Context.MODE_PRIVATE)
    private val upgraded by lazy {
        @Suppress("DEPRECATION")
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        info.firstInstallTime < info.lastUpdateTime
    }

    fun read() = WelcomeSettings(
        if (preferences.contains("guide_finished")) preferences.getBoolean("guide_finished", false) else upgraded,
        UsePurpose.entries.find { it.name == preferences.getString("purpose", null) },
    )

    fun dismissGuide() = preferences.edit().putBoolean("guide_finished", true).apply()
    fun setPurpose(purpose: UsePurpose) = preferences.edit().putString("purpose", purpose.name).apply()

    fun observe(onChange: (WelcomeSettings) -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> onChange(read()) }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onChange(read())
        return { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
}

@Composable
internal fun rememberWelcomeSettings(): WelcomeSettings {
    val context = LocalContext.current
    val store = remember(context) { WelcomeSettingsStore(context) }
    var value by remember(store) { mutableStateOf(store.read()) }
    DisposableEffect(store) {
        val stop = store.observe { value = it }
        onDispose(stop)
    }
    return value
}
