package com.theatresync.app

/**
 * "Is the sound really reaching the headphones?" (owner, 2026-11-29: "it should know if something is getting
 * played… give me a message if something is wrong… make it aware of what's happening"). Looked at every couple
 * of seconds while TheatreSync should be playing sound in the headphones (a movie from this phone, or YouTube
 * sound in headphones), from what Android reports: is sound playing, where it goes, the volume, and the TV.
 */
object SoundCheck {
    enum class Verdict {
        /** Sound is playing, in the headphones. */
        OK,
        /** Just started: give it a few seconds. */
        STARTING,
        /** The TV is paused or buffering, so silence is expected. */
        TV_PAUSED,
        /** No headphones connected to this phone. */
        NO_HEADPHONES,
        /** The phone's media volume is at zero. */
        VOLUME_ZERO,
        /** YouTube won't play this video in the phone player. */
        PLAYER_REFUSED,
        /** Headphones connected, TV playing, but nothing is coming out of the phone. */
        SILENT,
        /** Sound is playing, but on the phone speaker (or another device), not the headphones. */
        WRONG_OUTPUT,
    }

    data class Inputs(
        val tvPlaying: Boolean,
        /** Android says media sound is playing on this phone right now. */
        val soundPlaying: Boolean,
        val headphonesConnected: Boolean,
        /** Where our sound goes, if Android says: true = headphones, false = elsewhere, null = unknown. */
        val toHeadphones: Boolean?,
        val volumePercent: Int,
        val playerRefused: Boolean,
        /** How long the TV has been playing with headphones on. */
        val playingForMs: Long,
    )

    /** Seconds of grace after starting before silence counts as a problem. */
    const val GRACE_MS = 8_000L

    fun verdict(i: Inputs): Verdict = when {
        i.playerRefused -> Verdict.PLAYER_REFUSED
        !i.headphonesConnected -> Verdict.NO_HEADPHONES
        !i.tvPlaying -> Verdict.TV_PAUSED
        i.volumePercent <= 0 -> Verdict.VOLUME_ZERO
        i.playingForMs < GRACE_MS -> if (i.soundPlaying && i.toHeadphones != false) Verdict.OK else Verdict.STARTING
        !i.soundPlaying -> Verdict.SILENT
        i.toHeadphones == false -> Verdict.WRONG_OUTPUT
        else -> Verdict.OK
    }

    /** Verdicts worth telling the owner about (the rest are normal moments). */
    fun isProblem(v: Verdict) = v !in setOf(Verdict.OK, Verdict.STARTING, Verdict.TV_PAUSED)
}
