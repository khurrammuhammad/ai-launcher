package app.tiffin.launcher

import android.app.WallpaperColors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * How much the glass on the home screen has to hold back of the wallpaper for its words to be read, from 0 for clear glass to 1.
 * Android shows an app only the wallpaper's main colours, never the picture, so the hardest of those colours decides.
 */
object Veil {
    /** What words on glass should reach. It is the usual limit for small text. */
    const val GOAL = 4.5
    /** The picture has brighter spots than its main colours, and the more those differ, the brighter. */
    private fun glint(all: List<Int>): Float {
        var most = 0.0
        for (a in all) for (b in all) most = max(most, kotlin.math.sqrt(intArrayOf(16, 8, 0).sumOf { s -> ((a shr s and 255) - (b shr s and 255)).toDouble().pow(2) }) / 441)
        return 0.1f + 0.4f * max(0f, most.toFloat() - 0.2f)
    }
    const val MOST = 0.84f

    fun of(store: Store, w: WallpaperColors?, light: Boolean): Float = when {
        store.plainGlass || store.glass == CLEAR -> 0f
        store.glass == STRONG -> 0.8f
        else -> {
            val all = listOfNotNull(w?.primaryColor, w?.secondaryColor, w?.tertiaryColor).map { it.toArgb() }
            val g = Look.glass(light)
            need(all, g.first, g.second, light)
        }
    }

    /** The least that will do, in steps so small that nobody sees them. */
    fun need(wall: List<Int>, clear: Int, dense: Int, light: Boolean): Float {
        val ink = if (light) 0xFF101828.toInt() else 0xFFF7F9FF.toInt()
        val g = glint(wall)
        for (i in 0..20) {
            val v = i / 20f; val f = tint(clear, dense, v)
            if (wall.all { contrast(ink, over(f, mix(it, if (light) BLACK else WHITE, g))) >= GOAL }) return v
        }
        return 1f
    }

    /** The colour of glass that holds back [v]: first it loses its glow, then it closes. */
    fun tint(clear: Int, dense: Int, v: Float): Int {
        if (v <= 0f) return clear
        val a = (clear ushr 24) / 255f
        return (((a + (MOST - a) * v.coerceAtMost(1f)) * 255).roundToInt() shl 24) or (mix(clear, dense, min(1f, v * 2.5f)) and 0xFFFFFF)
    }

    private const val WHITE = -1
    private const val BLACK = 0xFF shl 24

    private inline fun each(f: (Int) -> Float): Int { var c = BLACK; for (s in intArrayOf(16, 8, 0)) c = c or (f(s).roundToInt().coerceIn(0, 255) shl s); return c }
    private fun mix(a: Int, b: Int, t: Float) = each { s -> (a shr s and 255) * (1 - t) + (b shr s and 255) * t }
    private fun over(top: Int, under: Int) = mix(under, top, (top ushr 24) / 255f)

    fun contrast(a: Int, b: Int): Double { val x = glow(a); val y = glow(b); return (max(x, y) + 0.05) / (min(x, y) + 0.05) }
    private fun glow(c: Int): Double {
        fun f(v: Int): Double { val x = v / 255.0; return if (x <= 0.04045) x / 12.92 else ((x + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * f(c shr 16 and 255) + 0.7152 * f(c shr 8 and 255) + 0.0722 * f(c and 255)
    }

    const val AUTO = 0
    const val CLEAR = 1
    const val STRONG = 2
}
