package app.tiffin.launcher

import org.junit.Assert.*
import org.junit.Test

class BarSizeTest {
    @Test fun widthStaysOnTheScreen() {
        assertEquals(14, BarSize.side(26, 500, 360))
        assertEquals(80, BarSize.side(26, -500, 360))
        assertEquals(40, BarSize.side(56, 16, 360))
        // Too narrow a screen for the least width still gives a bar.
        assertEquals(14, BarSize.side(26, -500, 180))
    }

    @Test fun catchesOnTheDock() {
        assertEquals(26, BarSize.side(56, 27, 360))
        assertEquals(26, BarSize.side(14, -9, 360))
        assertEquals(64, BarSize.tall(46, 15))
        assertEquals(46, BarSize.tall(56, -8))
    }

    @Test fun heightHasLimits() {
        assertEquals(40, BarSize.tall(46, -100))
        assertEquals(64, BarSize.tall(46, 100))
        assertEquals(54, BarSize.tall(46, 8))
    }

    /** Tiles stay in their rows while those can get a little lower. Beyond that they have to move. */
    @Test fun tilesKeepTheirRows() {
        assertEquals(5, keepRows(4, 5, 5))
        assertEquals(5, keepRows(5, 6, 4))
        assertEquals(4, keepRows(4, 5, 7))
    }

    @Test fun shareLeavesRoomForTheDock() {
        assertEquals(65, BarSize.share(50, 900, 700))
        assertEquals(30, BarSize.share(50, -900, 700))
        assertEquals(50, BarSize.share(60, -50, 700))
        assertEquals(60, BarSize.share(50, 70, 700))
    }
}
