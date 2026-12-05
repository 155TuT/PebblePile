package com.pebblepile.android

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ModelConnectionDeviceTest {
    @Test fun appProcessCannotInvokeTheAdbPairingInterface() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val uri = android.net.Uri.parse("content://${app.packageName}.debug-pair")
        assertThrows(SecurityException::class.java) { app.contentResolver.call(uri, "status", null, null) }
    }

    @Test fun pairingAndUnpairingRevokeInFlightSessionsAndKeepTheApiCredential() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val namespace = "codex-config-test-" + UUID.randomUUID()
        val isolated = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int) = base.getSharedPreferences(namespace, mode)
        }
        try {
            val store = ModelConnectionStore(isolated)
            store.connect("https://example.invalid/v1", "original-api", "api-device-fixture")
            val api = requireNotNull(store.session())
            assertThrows(IllegalArgumentException::class.java) { store.setDebugPair("short") }
            assertTrue(api.ifCurrent {})
            store.setDebugPair("synthetic-pair-012345")
            val debug = requireNotNull(ModelConnectionStore(isolated).session())
            assertEquals("gpt-6.2-sol", debug.model)
            assertTrue(debug.includeHistory && debug.includeTentative && store.responseEnabled())
            assertFalse(api.ifCurrent {})
            val values = base.getSharedPreferences(namespace, Context.MODE_PRIVATE).all.values
            assertFalse(values.contains("synthetic-pair-012345"))
            assertFalse(values.contains("api-device-fixture"))
            store.setDebugPair(null)
            assertFalse(store.debugPaired())
            assertFalse(debug.ifCurrent {})
            assertTrue(store.read().hasKey)
            assertEquals("original-api", store.session()?.model)
        } finally {
            base.deleteSharedPreferences(namespace)
        }
    }

    @Test fun keyCanBeReopenedAndStaysWithItsAuthorizedDestination() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val namespace = "model-config-test-" + UUID.randomUUID()
        val isolated = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int) = base.getSharedPreferences(namespace, mode)
        }
        try {
            val source = "https://first.example.invalid/v1"
            val store = ModelConnectionStore(isolated)
            store.connect(source, "test", "invented-device-key")
            assertTrue(store.read().hasKey)
            assertTrue(base.getSharedPreferences(namespace, Context.MODE_PRIVATE).all.values.none { it == "invented-device-key" })
            assertNotNull(ModelConnectionStore(isolated).session())
            // Previous releases kept the credential when a user turned the connection off.
            base.getSharedPreferences(namespace, Context.MODE_PRIVATE).edit().putBoolean("enabled", false).commit()
            assertTrue(store.read().hasKey)
            assertNull(store.session())
            store.connect(source, "test", null)
            assertTrue(store.responseEnabled())
            assertTrue(requireNotNull(store.session()).let { it.includeHistory && it.includeTentative })
            assertTrue(store.read().hasKey)
            store.connect("https://second.example.invalid/v1", "test", null)
            assertFalse(store.read().hasKey)
            store.disconnect()
            assertNull(store.session())
            assertFalse(store.read().hasKey)
            val events = java.util.concurrent.LinkedBlockingQueue<Boolean>()
            val stopObserving = store.observeEnabled { events.offer(it) }
            try {
                assertEquals(false, events.poll())
                store.setDebugPair("synthetic-home-observer-123")
                assertEquals(true, events.poll(5, java.util.concurrent.TimeUnit.SECONDS))
                store.setDebugPair(null)
                assertEquals(false, events.poll(5, java.util.concurrent.TimeUnit.SECONDS))
            } finally {
                stopObserving()
            }
        } finally {
            base.deleteSharedPreferences(namespace)
        }
    }
}
