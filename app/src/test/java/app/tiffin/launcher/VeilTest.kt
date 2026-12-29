package app.tiffin.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VeilTest {
    private val clear = 0x26E6EEFF; private val dense = 0xFF101725.toInt()
    private val clearLight = 0x66FFFFFF; private val denseLight = 0xFFF7F9FF.toInt()
    private fun need(vararg c: Long) = Veil.need(c.map { it.toInt() }, clear, dense, false)

    @Test fun calmWallpapersKeepTheirClearGlass() {
        assertEquals(0f, need(0xFF0B1A22, 0xFF24464A, 0xFF05080D), 0f)
        assertEquals(0f, need(0xFF000000), 0f)
        assertEquals(0f, need(), 0f)
        assertEquals(0f, Veil.need(listOf(0xFFF2EFE8.toInt(), 0xFFFFFFFF.toInt()), clearLight, denseLight, true), 0f)
    }

    @Test fun brightOnesGetAsMuchAsTheyNeed() {
        val pink = need(0xFF0A1838, 0xFFE8407A, 0xFF2060C8); val white = need(0xFF0A1838, 0xFFFFFFFF)
        assertTrue("pink $pink", pink in 0.2f..0.7f)
        assertTrue("white $white", white > pink && white <= 1f)
        assertTrue(Veil.need(listOf(0xFF0A0D14.toInt()), clearLight, denseLight, true) > 0f)
    }

    @Test fun moreVeilNeverReadsWorse() {
        var was = 0.0
        for (i in 0..20) {
            val f = Veil.tint(clear, dense, i / 20f); val a = (f ushr 24) / 255f
            fun on(s: Int) = ((255 * (1 - a) + (f shr s and 255) * a).toInt()) shl s
            val c = Veil.contrast(0xFFF7F9FF.toInt(), on(16) or on(8) or on(0))
            assertTrue("step $i: $c after $was", c >= was - 0.02); was = c
        }
        assertEquals(clear, Veil.tint(clear, dense, 0f))
    }
}
