package com.metrolist.music.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckJobServiceTest {
    @Test
    fun `shouldSendUpdateNotification notifies when never notified before`() {
        assertTrue(shouldSendUpdateNotification("13.6.7", null))
        assertTrue(shouldSendUpdateNotification("13.6.7", ""))
    }

    @Test
    fun `shouldSendUpdateNotification skips duplicate notification for same version`() {
        assertFalse(shouldSendUpdateNotification("13.6.7", "13.6.7"))
        assertFalse(shouldSendUpdateNotification(" 13.6.7 ", "13.6.7"))
        assertFalse(shouldSendUpdateNotification("v13.6.7", "V13.6.7"))
    }

    @Test
    fun `shouldSendUpdateNotification notifies again for newer version`() {
        assertTrue(shouldSendUpdateNotification("13.6.8", "13.6.7"))
    }

    @Test
    fun `shouldSendUpdateNotification rejects blank latest version`() {
        assertFalse(shouldSendUpdateNotification("", null))
        assertFalse(shouldSendUpdateNotification("   ", "13.6.7"))
    }
}
