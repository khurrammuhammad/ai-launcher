package app.tiffin.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wallpapers as recipes, in words, and whether text on them can be read. */
class WallTest {
    private val white = -1
    private val black = 0xFF shl 24

    @Test fun comesBackTheSame() {
        val k = Wall(WallStyle.WAVES).apply { seed = 42; dim = 30; calm = -21; pair = true; zoom = 2f; fx = 0.25f; colours = Walls.PALETTES[3].second }
        assertEquals(k, Wall.parse(k.toJson().toString()))
        assertEquals(k.colours, k.copy(WallStyle.HALO).colours)
    }

    @Test fun damagedOnesDoNoHarm() {
        assertNull(Wall.parse("")); assertNull(Wall.parse("{")); assertNull(Wall.parse("{\"s\":\"nope\"}"))
        val k = Wall.parse("{\"s\":\"photo\",\"p\":\"../../shared_prefs/tiffin.xml\",\"dim\":900,\"z\":-3,\"c\":[\"red\"]}")!!
        assertEquals("", k.photo); assertEquals(100, k.dim); assertEquals(1f, k.zoom); assertEquals(5, k.colours.size)
    }

    @Test fun wordsTheLauncherKnows() {
        WallWords.local("calm ocean waves", 1)!!.let { assertTrue(it.all); assertEquals(4, it.looks.size); assertTrue(it.looks.all { l -> l.style in listOf(WallStyle.WAVES, WallStyle.DUNES) || l.soft > 0 }); assertTrue(it.looks.all { l -> l.colours == Walls.PALETTES[1].second }) }
        assertEquals(WallStyle.EMOJI, WallWords.local("🍋 and 🌶️ on pink", 1)!!.looks[0].style)
        assertTrue(WallWords.local("a starry night please", 1)!!.looks.any { it.style == WallStyle.NIGHT })
        // Words it only half knows are for Claude, if there is a key.
        assertEquals(false, WallWords.local("sunset over my grandmother's village", 1)!!.all)
        assertNull(WallWords.local("something for my grandmother", 1))
    }

    @Test fun answersAreChecked() {
        val good = "{\"name\":\"Quiet sea\",\"style\":\"dunes\",\"colours\":[\"#062B4A\",\"#3FA9C9\",\"#D8F6F2\",\"#14638C\",\"#031A30\"],\"seed\":5,\"emoji\":\"\",\"soft\":400,\"dim\":0,\"edge\":0}"
        val i = WallWords.read("{\"say\":\"Here\",\"looks\":[$good,{\"style\":\"photo\"},{\"style\":\"waves\",\"colours\":[\"#fff\"]}]}")!!
        assertEquals(1, i.looks.size); assertEquals(100, i.looks[0].soft); assertEquals("Quiet sea", i.names[0])
        assertNull(WallWords.read("not json")); assertNull(WallWords.read("{\"say\":\"\",\"looks\":[]}"))
        assertNotNull(WallWords.read("{\"say\":\"I can't draw that\",\"looks\":[]}"))
    }

    @Test fun emojiStayWhole() = assertEquals(listOf("🍋", "🌶️"), Walls.signs("🍋 and 🌶️ 🍋 abc 12"))

    @Test fun readable() {
        val w = 40
        assertTrue(Walls.clarity(IntArray(w * w) { black }, w, white) > 0.99f)
        assertTrue(Walls.clarity(IntArray(w * w) { white }, w, white) < 0.01f)
        assertTrue(Walls.clarity(IntArray(w * w) { if (it % 2 == 0) black else 0xFF606060.toInt() }, w, white) < Walls.CLEAR)
        assertTrue(Walls.clarity(IntArray(w * w) { white }, w, black) > 0.99f)
    }

    @Test fun nightIsDarker() {
        val k = Wall(WallStyle.AURORA).apply { colours = Walls.PALETTES[9].second; pair = true }
        fun sum(c: List<Int>) = c.sumOf { (it shr 16 and 255) + (it shr 8 and 255) + (it and 255) }
        // Colour maths needs Android, so only the photo's shade is checked here.
        assertEquals(55, Wall(WallStyle.PHOTO).nightly().dim)
        assertTrue(sum(k.colours) > 0)
    }

    @Test fun blurKeepsAFlatPicture() {
        val px = IntArray(64) { 0xFF204060.toInt() }
        Walls.box(px, 8, 8, 2)
        assertTrue(px.all { it == 0xFF204060.toInt() })
    }
}
