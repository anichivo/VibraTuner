package com.personal.vibratuner.audio.coordinator

import com.personal.vibratuner.data.local.db.TrackEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduledPlaybackTest {
    private val coordinator = PlaybackCoordinator()
    private val track = TrackEntity(id = 1, uri = "content://track", title = "Трек")
    private val micro = CoordinatorEvent.TriggerMicroSound("builtin:test")

    @Test
    fun timerPausesCurrentTrackAndKeepsPositionAvailable() {
        coordinator.processEvent(CoordinatorEvent.UserPlay(track))
        assertEquals(listOf(CoordinatorAction.PauseMusicPlayback), coordinator.expireSleepTimer())
        assertEquals(CoordinatorState.MusicPlaying(track, isPaused = true), coordinator.state)
        assertNull(coordinator.currentSound.value)
    }

    @Test
    fun timerClosesSilentWindowWithoutResumingMusic() {
        coordinator.processEvent(CoordinatorEvent.UserPlay(track))
        coordinator.processEvent(CoordinatorEvent.TriggerChoppyPause(10_000L, 0L))
        val actions = coordinator.expireSleepTimer()
        assertTrue(CoordinatorAction.UnmuteMusicPlayback in actions)
        assertTrue(CoordinatorAction.PauseMusicPlayback in actions)
        assertEquals(CoordinatorState.MusicPlaying(track, isPaused = true), coordinator.state)
    }

    @Test
    fun timerAllowsMicrosoundsToFinishButDoesNotResumeMusic() {
        coordinator.processEvent(CoordinatorEvent.UserPlay(track))
        coordinator.processEvent(micro)
        coordinator.processEvent(micro.copy(soundUri = "builtin:queued"))
        assertTrue(coordinator.expireSleepTimer().isEmpty())
        coordinator.processEvent(CoordinatorEvent.MicroSoundCompleted())
        assertTrue(coordinator.state is CoordinatorState.MicroSoundActive)
        val actions = coordinator.processEvent(CoordinatorEvent.MicroSoundCompleted())
        assertFalse(CoordinatorAction.ResumeMusicPlayback in actions)
        assertEquals(CoordinatorState.MusicPlaying(track, isPaused = true), coordinator.state)
    }

    @Test
    fun timerDoesNotInterruptScheduledMusicOrPreview() {
        coordinator.processEvent(CoordinatorEvent.UserPlay(track, isAlarm = true))
        assertTrue(coordinator.expireSleepTimer().isEmpty())
        assertEquals(CurrentSoundKind.ALARM, coordinator.currentSound.value?.kind)
        coordinator.processEvent(CoordinatorEvent.UserStop)
        coordinator.processEvent(CoordinatorEvent.PreviewPlay(track))
        assertTrue(coordinator.expireSleepTimer().isEmpty())
        assertTrue(coordinator.state is CoordinatorState.Previewing)
    }

    @Test
    fun bluetoothLossDropsQueueAndResumesOnlyPreviouslyPlayingManualMusic() {
        for (paused in listOf(false, true)) {
            coordinator.processEvent(CoordinatorEvent.UserPlay(track))
            if (paused) coordinator.processEvent(CoordinatorEvent.UserPause)
            coordinator.processEvent(micro)
            coordinator.processEvent(micro.copy(soundUri = "builtin:queued"))
            val actions = coordinator.cancelScheduledMicrosounds()
            assertTrue(CoordinatorAction.StopMicroSoundTrack in actions)
            assertEquals(!paused, CoordinatorAction.ResumeMusicPlayback in actions)
            assertFalse(actions.any { it is CoordinatorAction.PlayMicroSoundTrack })
            assertEquals(CoordinatorState.MusicPlaying(track, isPaused = paused), coordinator.state)
        }
    }

    @Test
    fun manualControlsLeaveAlarmModeOnlyWhenAccepted() {
        coordinator.processEvent(CoordinatorEvent.UserPlay(track, isAlarm = true))
        coordinator.processEvent(micro)
        coordinator.processEvent(CoordinatorEvent.UserNext)
        assertTrue(coordinator.alarmMusicActive)
        coordinator.processEvent(CoordinatorEvent.MicroSoundCompleted())
        assertTrue(coordinator.alarmMusicActive)
        coordinator.processEvent(CoordinatorEvent.UserNext)
        assertFalse(coordinator.alarmMusicActive)
        assertTrue(CoordinatorAction.PauseMusicPlayback in coordinator.expireSleepTimer())
    }

    @Test
    fun disconnectDuringPreludeSilenceReturnsToIdle() {
        coordinator.processEvent(micro.copy(isPinnedAlarmPrelude = true))
        coordinator.processEvent(CoordinatorEvent.SpeakerOnSilenceStarted)
        coordinator.cancelScheduledMicrosounds()
        assertEquals(CoordinatorState.Idle, coordinator.state)
        assertNull(coordinator.currentSound.value)
    }
}
