package app.tiffin.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HoldTest {
    @Test fun aLossSoonAfterAMendIsMendedSoon() = assertEquals(2_000L, Hold.rest(0))
    @Test fun triesThatFailGetRarerUpToAMinute() {
        val all = (0..40).map { Hold.rest(it) }
        assertEquals(all.sorted(), all)
        assertTrue(all.all { it in 2_000L..60_000L })
        assertEquals(60_000L, all.last())
    }
}
