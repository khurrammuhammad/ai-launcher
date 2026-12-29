package app.tiffin.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewTest {
    @Test fun fillsTheFirstGap() {
        val at = packTiles(listOf(2 to 2, 2 to 2, 2 to 1, 2 to 1, 1 to 1), 6)
        assertEquals(listOf(0 to 0, 2 to 0, 4 to 0, 4 to 1, 0 to 2), at)
    }

    @Test fun nothingOverlapsOrSticksOut() {
        val sizes = listOf(2 to 2, 1 to 1, 2 to 1, 2 to 2, 1 to 1, 2 to 1, 9 to 1, 1 to 1, 1 to 1, 2 to 2)
        val taken = HashSet<Pair<Int, Int>>()
        packTiles(sizes, 6).forEachIndexed { i, (c, r) ->
            for (x in 0 until minOf(6, sizes[i].first)) for (y in 0 until sizes[i].second) { assertTrue(c + x < 6); assertTrue(taken.add(c + x to r + y)) }
        }
    }
}
