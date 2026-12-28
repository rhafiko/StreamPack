package io.github.thibaultbee.streampack.audio

import org.junit.Assert.*
import org.junit.Test

class AudioRouteGuardTest {
    @Test fun defaultBehaviorRemainsUnrestricted() {
        val guard = AudioRouteGuard()
        assertFalse(guard.shouldSilence(null))
        assertFalse(guard.shouldSilence(1))
    }

    @Test fun neverPublishesBeforeRequestedRouteIsConfirmed() {
        val guard = AudioRouteGuard()
        guard.select(7, acknowledgeLoss = true)
        assertTrue(guard.shouldSilence(null))
        assertTrue(guard.shouldSilence(1))
        assertFalse(guard.shouldSilence(7))
        assertNull(guard.lostDeviceId)
    }

    @Test fun disappearanceLatchesUntilExplicitAcknowledgement() {
        val guard = AudioRouteGuard()
        guard.select(7, acknowledgeLoss = true)
        assertFalse(guard.shouldSilence(7))
        assertTrue(guard.shouldSilence(1))
        assertEquals(7, guard.lostDeviceId)
        assertTrue(guard.shouldSilence(7))
        guard.select(1, acknowledgeLoss = false)
        assertTrue(guard.shouldSilence(1))
        guard.select(1, acknowledgeLoss = true)
        assertFalse(guard.shouldSilence(1))
        assertNull(guard.lostDeviceId)
    }

    @Test fun recreatedRecorderRetainsLossButDoesNotInterpretStartupAsUnplug() {
        val guard = AudioRouteGuard()
        guard.select(7, acknowledgeLoss = true)
        assertFalse(guard.shouldSilence(7))
        guard.resetCapture()
        assertTrue(guard.shouldSilence(null))
        assertNull(guard.lostDeviceId)
        assertFalse(guard.shouldSilence(7))
        assertTrue(guard.shouldSilence(null))
        guard.resetCapture()
        assertTrue(guard.shouldSilence(7))
    }

    @Test fun changingPreferenceDuringReadInvalidatesFrame() {
        val guard = AudioRouteGuard()
        guard.select(7, acknowledgeLoss = true)
        val frame = guard.beginFrame(7)
        assertFalse(frame.blocked)
        guard.select(8, acknowledgeLoss = true)
        assertTrue(guard.finishFrame(frame, 8))
        assertFalse(guard.finishFrame(guard.beginFrame(8), 8))
    }

    @Test fun explicitAutomaticSelectionClearsRestriction() {
        val guard = AudioRouteGuard()
        guard.select(7, acknowledgeLoss = true)
        guard.shouldSilence(7)
        guard.shouldSilence(1)
        guard.select(null, acknowledgeLoss = true)
        assertFalse(guard.shouldSilence(1))
    }
}
