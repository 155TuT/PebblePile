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
            store.save(source, "test", "invented-device-key", true)
            assertTrue(store.read().hasKey)
            assertTrue(base.getSharedPreferences(namespace, Context.MODE_PRIVATE).all.values.none { it == "invented-device-key" })
            assertNotNull(ModelConnectionStore(isolated).session())
            store.save(source, "test", null, false)
            assertTrue(store.read().hasKey)
            assertNull(store.session())
            store.save("https://second.example.invalid/v1", "test", null, true)
            assertFalse(store.read().hasKey)
        } finally {
            base.deleteSharedPreferences(namespace)
        }
    }
}
