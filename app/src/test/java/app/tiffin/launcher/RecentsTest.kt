package app.tiffin.launcher

import org.junit.Assert.*
import org.junit.Test

class RecentsTest {
    private val day = 24 * 3600_000L

    @Test fun oncePerDayThreeTimesAtMost() {
        assertTrue(Recents.due(0, 0L, 50 * day))
        assertFalse(Recents.due(1, 50 * day, 50 * day + 1))
        assertFalse(Recents.due(1, 50 * day, 51 * day - 1))
        assertTrue(Recents.due(1, 50 * day, 51 * day))
        assertFalse(Recents.due(3, 50 * day, 90 * day))
    }

    /** A clock that was set back must not keep it quiet. */
    @Test fun clockSetBack() = assertTrue(Recents.due(1, 50 * day, 40 * day))
}
