package com.theatresync.app

import com.theatresync.app.SoundCheck.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundCheckTest {
    private val fine = SoundCheck.Inputs(tvPlaying = true, soundPlaying = true, headphonesConnected = true, toHeadphones = true, volumePercent = 60, playerRefused = false, playingForMs = 30_000)
    private fun v(i: SoundCheck.Inputs) = SoundCheck.verdict(i)

    @Test fun allGood() = assertEquals(Verdict.OK, v(fine))
    @Test fun silentAfterGraceIsAProblem() {
        assertEquals(Verdict.SILENT, v(fine.copy(soundPlaying = false)))
        assertTrue(SoundCheck.isProblem(Verdict.SILENT))
    }
    @Test fun silentRightAfterStartIsJustStarting() {
        assertEquals(Verdict.STARTING, v(fine.copy(soundPlaying = false, playingForMs = 2_000)))
        assertFalse(SoundCheck.isProblem(Verdict.STARTING))
    }
    @Test fun pausedTvIsNotAProblem() = assertEquals(Verdict.TV_PAUSED, v(fine.copy(tvPlaying = false, soundPlaying = false)))
    @Test fun noHeadphones() = assertEquals(Verdict.NO_HEADPHONES, v(fine.copy(headphonesConnected = false)))
    @Test fun volumeZero() = assertEquals(Verdict.VOLUME_ZERO, v(fine.copy(volumePercent = 0)))
    @Test fun wrongOutput() = assertEquals(Verdict.WRONG_OUTPUT, v(fine.copy(toHeadphones = false)))
    @Test fun unknownOutputCountsAsFine() = assertEquals(Verdict.OK, v(fine.copy(toHeadphones = null)))
    @Test fun refusedWinsOverEverything() = assertEquals(Verdict.PLAYER_REFUSED, v(fine.copy(playerRefused = true, volumePercent = 0)))
}
