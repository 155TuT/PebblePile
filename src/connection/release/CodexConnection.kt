package com.pebblepile.android

import androidx.compose.runtime.Composable

internal const val debugConnectionAvailable = false
internal fun debugModelCalls(@Suppress("UNUSED_PARAMETER") token: () -> String): ModelCalls? = null

@Composable
internal fun CodexConnectionSettings(@Suppress("UNUSED_PARAMETER") store: ModelConnectionStore): Boolean = false
