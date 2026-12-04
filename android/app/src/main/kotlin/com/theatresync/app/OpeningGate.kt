package com.theatresync.app

/**
 * When the Quantari opening plays on the phone.
 *
 * - Opening TheatreSync after it was closed (by the owner, or by the phone to save memory): yes.
 * - Coming back to it after it hasn't been on screen for [awayMs] (30 minutes), even if it kept running in the
 *   background: yes. This works the same on every phone, whatever the brand does with apps in the background
 *   (owner, 2026-12-02: "I haven't seen the intro even once… find a way… on all phones").
 * - Coming back within that time, from the notification or a share: never.
 *
 * It always plays in full when shown, whatever the phone's animation setting.
 */
class OpeningGate(private val awayMs: Long = 30 * 60_000L) {
    /**
     * The screen was built. [restoredFromBackground]: Android rebuilt a screen it had saved. [coldStart]: the whole
     * app had stopped and is starting again. [sinceOnScreenMs]: how long since TheatreSync was last on screen
     * (null: never, e.g. just installed).
     */
    fun created(fromNotificationOrShare: Boolean, restoredFromBackground: Boolean, coldStart: Boolean = false, sinceOnScreenMs: Long? = null): Boolean =
        !fromNotificationOrShare && (!restoredFromBackground || coldStart || away(sinceOnScreenMs))

    /** The app came back into view (it was still running): only after a long time away. */
    fun started(sinceOnScreenMs: Long?): Boolean = sinceOnScreenMs != null && sinceOnScreenMs >= awayMs

    private fun away(ms: Long?) = ms == null || ms >= awayMs
}
