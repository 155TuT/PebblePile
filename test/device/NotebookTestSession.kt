package com.pebblepile.android

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.runner.Description
import org.junit.runner.notification.RunListener

/** The standard notebook regression suite opens a configured installation. */
class NotebookTestSession : RunListener() {
    override fun testRunStarted(description: Description) {
        WelcomeSettingsStore(InstrumentationRegistry.getInstrumentation().targetContext).dismissGuide()
    }
}
