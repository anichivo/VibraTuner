package com.personal.vibratuner.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class ScheduledVolumeSnapTest {

    @Test
    fun snapsNearRoundTensForSessions() {
        assertEquals(0.5f, snapScheduledVolume(0.49f), 0.0001f)
        assertEquals(0.5f, snapScheduledVolume(0.515f), 0.0001f)
        assertEquals(0.8f, snapScheduledVolume(0.785f), 0.0001f)
        assertEquals(0.0f, snapScheduledVolume(0.015f), 0.0001f)
        assertEquals(1.0f, snapScheduledVolume(0.985f), 0.0001f)
    }

    @Test
    fun staysSmoothBetweenRoundTens() {
        assertEquals(0.45f, snapScheduledVolume(0.45f), 0.0001f)
        assertEquals(0.65f, snapScheduledVolume(0.654f), 0.0001f)
        assertEquals(0.75f, snapScheduledVolume(0.75f), 0.0001f)
    }

    @Test
    fun honorsMinBoundAndSnapsForMicrosounds() {
        assertEquals(0.05f, snapScheduledVolume(0.01f, min = 0.05f), 0.0001f)
        assertEquals(0.05f, snapScheduledVolume(0.06f, min = 0.05f), 0.0001f)
        assertEquals(0.1f, snapScheduledVolume(0.09f, min = 0.05f), 0.0001f)
        assertEquals(0.8f, snapScheduledVolume(0.81f, min = 0.05f), 0.0001f)
        assertEquals(listOf(0.05f, 0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f, 0.7f, 0.8f, 0.9f, 1.0f), scheduledVolumeTicks(0.05f))
    }
}
