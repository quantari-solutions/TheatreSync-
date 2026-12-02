package com.theatresync.app

/**
 * When the Quantari opening plays on the phone (owner, 2026-11-22): **only when TheatreSync starts fresh**
 * (opened after it was closed / swiped away). Coming back to it while it's running in the background,
 * from the notification or a share, after the phone was idle, or when Android rebuilds its screen in the
 * background: never. (It always plays in full when shown, whatever the phone's animation setting.)
 */
class OpeningGate {
    /**
     * The screen was built. True if the opening should play. [coldStart]: the whole app had stopped and is starting
     * up again. Samsung phones close apps in the background to save memory; opening TheatreSync after that rebuilds
     * its last screen (so it looks "restored"), but for the owner the app was closed, so the opening plays (owner,
     * 2026-12-02: "the intro isn't coming on my Samsung").
     */
    fun created(fromNotificationOrShare: Boolean, restoredFromBackground: Boolean, coldStart: Boolean = false): Boolean =
        !fromNotificationOrShare && (!restoredFromBackground || coldStart)

    /** The app came back into view: never the opening. */
    fun started(): Boolean = false
}
