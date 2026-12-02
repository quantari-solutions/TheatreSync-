package com.theatresync.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpeningGateTest {
    private val g = OpeningGate()

    @Test fun playsWhenTheAppStartsFresh() = assertTrue(g.created(fromNotificationOrShare = false, restoredFromBackground = false))

    @Test fun notWhenReturningSoonWhileItRunsInTheBackground() = assertFalse(g.started(sinceOnScreenMs = 5 * 60_000L))

    @Test fun playsWhenReturningAfterHalfAnHourAway() = assertTrue(g.started(sinceOnScreenMs = 31 * 60_000L))

    @Test fun rebuiltScreenAfterALongTimeAwayPlays() =
        assertTrue(g.created(fromNotificationOrShare = false, restoredFromBackground = true, sinceOnScreenMs = 2 * 3_600_000L))

    @Test fun notWhenAndroidRebuildsTheScreenOfABackgroundAppSoonAfter() =
        assertFalse(g.created(fromNotificationOrShare = false, restoredFromBackground = true, sinceOnScreenMs = 60_000L))

    @Test fun notFromTheNotificationOrAShare() = assertFalse(g.created(fromNotificationOrShare = true, restoredFromBackground = false))

    @Test fun playsWhenSamsungClosedTheAppInTheBackground() =
        assertTrue(g.created(fromNotificationOrShare = false, restoredFromBackground = true, coldStart = true))

    @Test fun notFromTheNotificationEvenAfterAColdStart() =
        assertFalse(g.created(fromNotificationOrShare = true, restoredFromBackground = true, coldStart = true))
}
