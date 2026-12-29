package app.tiffin.launcher

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.net.Uri
import androidx.core.graphics.ColorUtils
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** The kinds of pictures AI Launcher can draw by itself. */
enum class WallStyle(val id: String, val title: String) {
    AURORA("aurora", "Aurora"), DUNES("dunes", "Dunes"), WAVES("waves", "Waves"), PAPER("paper", "Paper"),
    DOTS("dots", "Dots"), NIGHT("night", "Night sky"), HALO("halo", "Halo"), EMOJI("emoji", "Emoji"), PHOTO("photo", "Photo");
    companion object { fun of(id: String) = entries.firstOrNull { it.id == id } }
}

/**
 * A wallpaper as a recipe. The same recipe always gives the same picture, at any size. The five colours are, in order:
 * the deep background, the lighter background, the highlight, the middle tone and the darkest one in front.
 */
class Wall(val style: WallStyle) {
    var colours: List<Int> = Walls.PALETTES[0].second
    var seed = 1
    var emoji = ""
    /** The file of a photo, what part of it is in the middle, and how far it is zoomed in. */
    var photo = ""
    var fx = 0.5f
    var fy = 0.5f
    var zoom = 1f
    /** All from 0 to 100. [calm] shades only the top, where the clock is: above 0 it darkens, below 0 it lightens. */
    var dim = 0
    var soft = 0
    var edge = 0
    var wash = 0
    var calm = 0
    /** A darker version takes over while the phone is in dark mode. */
    var pair = false

    fun copy(s: WallStyle = style) = from(toJson().put("s", s.id))!!
    override fun equals(other: Any?) = other is Wall && other.toJson().toString() == toJson().toString()
    override fun hashCode() = toJson().toString().hashCode()

    fun toJson(): JSONObject = JSONObject().put("s", style.id).put("c", JSONArray(colours.map { hex(it) })).put("n", seed).put("e", emoji).put("p", photo)
        .put("x", fx.toDouble()).put("y", fy.toDouble()).put("z", zoom.toDouble()).put("dim", dim).put("soft", soft).put("edge", edge).put("wash", wash).put("calm", calm).put("pair", pair)

    /** What it becomes in dark mode. */
    fun nightly() = copy().also { n ->
        if (style == WallStyle.PHOTO) n.dim = max(dim, 55)
        // Each colour keeps its part: the sky stays deep, the highlight still stands out. Strong pastels would turn loud, so they calm down.
        else n.colours = colours.mapIndexed { i, c -> FloatArray(3).let { h ->
            ColorUtils.colorToHSL(c, h); h[1] *= 0.6f
            h[2] = min(h[2] * (if (i == 2) 0.8f else 0.5f), floatArrayOf(0.17f, 0.33f, 0.7f, 0.24f, 0.09f)[i]); ColorUtils.HSLToColor(h)
        } }
        if (calm < 0) n.calm = 0
    }

    companion object {
        fun hex(c: Int) = String.format(java.util.Locale.ROOT, "#%06X", c and 0xFFFFFF)
        fun colour(s: String): Int? = if (Regex("#[0-9a-fA-F]{6}").matches(s.trim())) s.trim().substring(1).toInt(16) or (0xFF shl 24) else null

        fun from(o: JSONObject): Wall? {
            val s = WallStyle.of(o.optString("s")) ?: return null
            return Wall(s).apply {
                o.optJSONArray("c")?.let { a -> List(a.length()) { colour(a.optString(it)) }.filterNotNull() }?.takeIf { it.size == 5 }?.let { colours = it }
                seed = o.optInt("n", 1); emoji = o.optString("e").take(40)
                photo = o.optString("p").takeIf { !it.contains('/') && !it.contains('\\') && !it.contains("..") } ?: ""
                fun f(k: String, d: Double) = o.optDouble(k, d).let { if (it.isFinite()) it else d }.toFloat()
                fx = f("x", 0.5).coerceIn(0f, 1f); fy = f("y", 0.5).coerceIn(0f, 1f); zoom = f("z", 1.0).coerceIn(1f, 5f)
                fun p(k: String) = o.optInt(k).coerceIn(0, 100)
                dim = p("dim"); soft = p("soft"); edge = p("edge"); wash = p("wash"); calm = o.optInt("calm").coerceIn(-100, 100); pair = o.optBoolean("pair")
            }
        }
        fun parse(s: String?): Wall? = try { if (s.isNullOrEmpty()) null else from(JSONObject(s)) } catch (_: Exception) { null }
    }
}

/** Draws wallpapers, keeps the ones the user made and hands them to Android. */
object Walls {
    private fun p(vararg c: Long) = c.map { it.toInt() or (0xFF shl 24) }
    /** Deep, light, highlight, middle, front. */
    val PALETTES = listOf(
        "Dusk" to p(0x1B1740, 0xE8798A, 0xFFD3A1, 0x7A4A8C, 0x120E2B),
        "Ocean" to p(0x062B4A, 0x3FA9C9, 0xD8F6F2, 0x14638C, 0x031A30),
        "Forest" to p(0x10302A, 0x8DB58A, 0xF3E7B3, 0x2F6B54, 0x081C18),
        "Ember" to p(0x3A0D12, 0xF2733F, 0xFFD27A, 0x9E2A2B, 0x1E0609),
        "Lilac" to p(0x4B3B78, 0xD9B8F0, 0xFFE3F1, 0x8E6FC4, 0x2A2050),
        "Midnight" to p(0x070B1D, 0x26407A, 0x9FC2FF, 0x182A55, 0x03050F),
        "Graphite" to p(0x141517, 0x5C6068, 0xE9EBEE, 0x34373D, 0x0A0B0C),
        "Sand" to p(0xF1DFC6, 0xFBF3E6, 0xF0A66C, 0xDDBB93, 0xB98B62),
        "Mint" to p(0xCBEBDD, 0xF3FCF7, 0xFFC9A8, 0x9AD3BD, 0x5FA68C),
        "Sky" to p(0xBFDDF7, 0xF4FAFF, 0xFFD9B8, 0x93C0E8, 0x5D93C4),
        "Blossom" to p(0xF9D3DC, 0xFFF4F4, 0xFF9FB0, 0xEFB0C2, 0xC77C94),
        "Neon" to p(0x0D0221, 0x5B1A8C, 0x26F0C8, 0xFF2E93, 0x050010),
    )

    // ---- sizes

    /** Big enough for every screen this phone has. Each one shows the middle. */
    fun canvas(ctx: Context, store: Store): IntArray {
        val b = ctx.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
        val was = store.wallCanvas
        // Lying on its side it is still the same screen.
        val w = min(b.width(), b.height()); val h = max(b.width(), b.height())
        val n = intArrayOf(max(was[0], w), max(was[1], h))
        if (!n.contentEquals(was)) store.wallCanvas = n
        return n
    }

    // ---- drawing

    private fun mix(a: Int, b: Int, t: Float) = ColorUtils.blendARGB(a, b, t.coerceIn(0f, 1f))
    /** The colours as one run from dark to bright. */
    private fun ramp(c: List<Int>, t: Float): Int {
        val r = listOf(c[4], c[0], c[3], c[1], c[2]); val x = t.coerceIn(0f, 1f) * 4f; val i = min(3, x.toInt())
        return mix(r[i], r[i + 1], x - i)
    }

    /** The finished picture, or null when its photo is gone. Slow: never on the main thread. */
    fun render(ctx: Context, k: Wall, w: Int, h: Int): Bitmap? {
        var b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        if (k.style == WallStyle.PHOTO) { if (!photo(ctx, c, k, w, h)) return null } else { design(c, k, w.toFloat(), h.toFloat()) }
        if (k.soft > 0) b = blur(b, k.soft)
        finish(Canvas(b), k, w.toFloat(), h.toFloat())
        return b
    }

    private fun finish(c: Canvas, k: Wall, w: Float, h: Float) {
        if (k.wash > 0) c.drawColor(withAlpha(k.colours[0], k.wash * 190 / 100))
        if (k.dim > 0) c.drawColor(withAlpha(Color.BLACK, k.dim * 205 / 100))
        if (k.edge > 0) c.drawRect(0f, 0f, w, h, Paint().apply {
            isDither = true
            val a = k.edge * 215 / 100
            // Round the middle of the narrowest screen, so it shows on a folded one too.
            shader = RadialGradient(w / 2, h / 2, h * 0.62f, intArrayOf(0, 0, withAlpha(Color.BLACK, a / 3), withAlpha(Color.BLACK, a)), floatArrayOf(0f, 0.42f, 0.7f, 1f), Shader.TileMode.CLAMP)
        })
        if (k.calm != 0) c.drawRect(0f, 0f, w, h * 0.62f, Paint().apply {
            isDither = true
            val ink = if (k.calm > 0) Color.BLACK else Color.WHITE; val a = kotlin.math.abs(k.calm) * 225 / 100
            shader = LinearGradient(0f, 0f, 0f, h * 0.62f, intArrayOf(withAlpha(ink, a), withAlpha(ink, a * 9 / 10), withAlpha(ink, 0)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        })
        // A little grain keeps smooth colours from showing steps.
        c.drawRect(0f, 0f, w, h, Paint().apply { shader = BitmapShader(grain, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) })
    }

    private val grain: Bitmap by lazy {
        val r = Random(7); val n = 160
        Bitmap.createBitmap(IntArray(n * n) { if (r.nextBoolean()) Color.argb(r.nextInt(9), 255, 255, 255) else Color.argb(r.nextInt(9), 0, 0, 0) }, n, n, Bitmap.Config.ARGB_8888)
    }

    private fun design(c: Canvas, k: Wall, w: Float, h: Float) {
        val r = Random(k.seed)
        // Everything is measured against the height and placed from the middle, so a folded and an unfolded screen show the same picture.
        c.translate(w / 2, 0f)
        val x0 = -w / 2; val x1 = w / 2
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        val col = k.colours
        fun back(a: Int, b: Int, to: Float = h) { p.shader = LinearGradient(0f, 0f, 0f, to, a, b, Shader.TileMode.CLAMP); c.drawRect(x0, 0f, x1, h, p); p.shader = null }
        fun glow(x: Float, y: Float, rad: Float, colour: Int, a: Int) {
            p.shader = RadialGradient(x, y, rad, intArrayOf(withAlpha(colour, a), withAlpha(colour, a * 11 / 20), withAlpha(colour, a / 6), withAlpha(colour, 0)), floatArrayOf(0f, 0.35f, 0.7f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(x, y, rad, p); p.shader = null
        }
        /** A hill line across the whole width. */
        fun ridge(y: Float, high: Float, rough: Float): Path {
            val a = FloatArray(4) { r.nextFloat() * 2f * PI.toFloat() }
            return Path().apply {
                moveTo(x0, h)
                var x = x0; val step = max(1f, h / 220f)
                while (x <= x1 + step) {
                    val u = x / h * 2f * PI.toFloat()
                    lineTo(x, y + high * (0.62f * sin(u * 0.9f + a[0]) + 0.28f * sin(u * 2.1f + a[1]) + rough * (0.12f * sin(u * 5.3f + a[2]) + 0.06f * sin(u * 11.7f + a[3]))))
                    x += step
                }
                lineTo(x1 + step, h); close()
            }
        }
        when (k.style) {
            WallStyle.AURORA -> {
                back(col[0], mix(col[0], col[3], 0.7f))
                val order = listOf(1, 3, 2, 1, 4, 3, 2)
                for ((i, o) in order.withIndex()) {
                    // They swap sides, so no corner stays empty on a wide screen.
                    val side = if (i % 2 == 0) -1f else 1f
                    glow(side * r.nextFloat() * 0.42f * h, (i + r.nextFloat()) / order.size * h, h * (0.3f + r.nextFloat() * 0.28f), col[o], if (o == 2) 150 else 215)
                }
            }
            WallStyle.DUNES -> {
                back(col[0], col[1], h * 0.62f)
                // Right of the middle: a folding phone has its cards left of it, and the text above.
                val sx = (0.08f + r.nextFloat() * 0.07f) * h; val sy = h * (0.465f + r.nextFloat() * 0.03f)
                glow(sx, sy, h * 0.42f, col[2], 170)
                p.color = col[2]; c.drawCircle(sx, sy, h * 0.052f, p)
                for (i in 0 until 6) {
                    val t = i / 5f; val y = h * (0.52f + 0.085f * i)
                    val tone = if (t < 0.5f) mix(mix(col[1], col[3], 0.35f), col[3], t * 2f) else mix(col[3], col[4], (t - 0.5f) * 2f)
                    p.shader = LinearGradient(0f, y - h * 0.05f, 0f, y + h * 0.2f, mix(tone, col[2], 0.14f * (1f - t)), mix(tone, col[1], 0.22f * (1f - t)), Shader.TileMode.CLAMP)
                    c.drawPath(ridge(y, h * (0.028f + 0.012f * i), 0.5f), p); p.shader = null
                }
            }
            WallStyle.WAVES -> {
                back(col[0], mix(col[0], col[4], 0.5f))
                val n = 9
                val a = r.nextFloat() * 6.28f; val b = r.nextFloat() * 6.28f; val lean = (r.nextFloat() - 0.5f) * 0.5f
                for (i in 0 until n) {
                    val path = Path().apply {
                        moveTo(x0, h * 1.6f)
                        var x = x0; val step = max(1f, h / 200f)
                        while (x <= x1 + step) {
                            val u = x / h
                            lineTo(x, h * (0.36f + 0.082f * i + lean * u + (0.07f + 0.006f * i) * sin(u * 4.6f + a + i * 0.34f) + 0.025f * sin(u * 9.5f + b - i * 0.5f)))
                            x += step
                        }
                        lineTo(x1 + step, h * 1.6f); close()
                    }
                    p.setShadowLayer(h * 0.018f, 0f, -h * 0.004f, withAlpha(col[4], 0x70))
                    val t = i / (n - 1f)
                    p.shader = LinearGradient(x0, 0f, x1, h, ramp(col, 0.95f - t * 0.85f), ramp(col, 0.7f - t * 0.65f), Shader.TileMode.CLAMP)
                    c.drawPath(path, p); p.clearShadowLayer(); p.shader = null
                }
            }
            WallStyle.PAPER -> {
                back(col[1], mix(col[1], col[3], 0.4f))
                val order = listOf(3, 0, 2, 3, 4, 1, 0)
                for ((i, o) in order.withIndex()) {
                    val x = (if (i % 2 == 0) -1f else 1f) * (0.04f + r.nextFloat() * 0.34f) * h; val y = h * (0.4f + 0.62f * (i + r.nextFloat() * 0.8f) / (order.size - 0.6f))
                    val s = h * (0.13f + r.nextFloat() * 0.15f)
                    p.setShadowLayer(h * 0.022f, 0f, h * 0.008f, withAlpha(col[4], 0x78))
                    p.shader = LinearGradient(-s, -s, s, s, mix(col[o], Color.WHITE, 0.08f), mix(col[o], col[4], 0.1f), Shader.TileMode.CLAMP)
                    c.save(); c.translate(x, y); c.rotate(listOf(0f, 45f, -30f, 20f)[r.nextInt(4)])
                    when (r.nextInt(4)) {
                        0 -> c.drawCircle(0f, 0f, s, p)
                        1 -> c.drawRoundRect(-s * 1.7f, -s * 0.55f, s * 1.7f, s * 0.55f, s * 0.55f, s * 0.55f, p)
                        2 -> c.drawRoundRect(-s, -s, s, s, s * 0.42f, s * 0.42f, p)
                        else -> c.drawPath(Path().apply { addRoundRect(-s, -s, s, s, floatArrayOf(s * 2, s * 2, s * 2, s * 2, s * 0.2f, s * 0.2f, s * 2, s * 2), Path.Direction.CW) }, p)
                    }
                    c.restore(); p.clearShadowLayer(); p.shader = null
                }
            }
            WallStyle.DOTS -> {
                back(col[0], col[4])
                val hills = List(4) { Triple((r.nextFloat() - 0.5f) * 0.8f, 0.3f + r.nextFloat() * 0.65f, 0.16f + r.nextFloat() * 0.2f) }
                val gap = h / 58f; val half = (x1 / gap).toInt() + 1
                for (gy in 0..58) for (gx in -half..half) {
                    val u = gx * gap / h; val v = (gy + 0.5f) * gap / h
                    var f = 0f
                    for ((hx, hy, hr) in hills) { val d = ((u - hx) * (u - hx) + (v - hy) * (v - hy)) / (hr * hr); f += kotlin.math.exp(-d) }
                    f = min(1f, f)
                    p.color = mix(mix(col[0], col[3], 0.4f), if (f < 0.6f) mix(col[3], col[1], f / 0.6f) else mix(col[1], col[2], (f - 0.6f) / 0.4f), 0.25f + f * 0.75f)
                    c.drawCircle(gx * gap, (gy + 0.5f) * gap, gap * (0.09f + 0.24f * f), p)
                }
            }
            WallStyle.NIGHT -> {
                back(col[4], col[1], h * 1.05f)
                glow((r.nextFloat() - 0.5f) * 0.5f * h, h * 0.74f, h * 0.5f, col[3], 150)
                for (i in 0 until (900 * (w / h)).toInt()) {
                    val y = r.nextFloat(); val s = r.nextFloat()
                    p.color = withAlpha(mix(Color.WHITE, col[2], r.nextFloat()), ((1f - y) * (60 + 190 * s * s)).toInt())
                    c.drawCircle(x0 + r.nextFloat() * w, y * h * 0.8f, h * (0.0005f + 0.0013f * s * s * s), p)
                }
                val mx = (0.08f + r.nextFloat() * 0.08f) * h; val my = h * (0.46f + r.nextFloat() * 0.03f); val m = h * 0.034f
                glow(mx, my, h * 0.17f, col[2], 90)
                p.color = mix(col[2], Color.WHITE, 0.5f)
                c.drawPath(Path().apply { addCircle(mx, my, m, Path.Direction.CW); op(Path().apply { addCircle(mx - m * 0.45f, my - m * 0.25f, m * 0.92f, Path.Direction.CW) }, Path.Op.DIFFERENCE) }, p)
                for (i in 0 until 3) { p.color = mix(mix(col[3], col[1], 0.25f), col[4], 0.35f + i * 0.3f); c.drawPath(ridge(h * (0.76f + 0.075f * i), h * 0.045f, 1.6f), p) }
            }
            WallStyle.HALO -> {
                back(mix(col[0], col[4], 0.5f), col[4])
                val x = (r.nextFloat() - 0.5f) * 0.14f * h; val y = h * (0.5f + r.nextFloat() * 0.14f); val rad = h * (0.17f + r.nextFloat() * 0.05f)
                glow(x, y, rad * 2.6f, col[3], 130)
                val turn = Matrix().apply { setRotate(r.nextFloat() * 360f, x, y) }
                val s = SweepGradient(x, y, intArrayOf(col[1], col[2], col[3], mix(col[3], col[4], 0.6f), col[1]), null).apply { setLocalMatrix(turn) }
                p.style = Paint.Style.STROKE; p.shader = s
                for ((wide, soft, a) in listOf(Triple(0.11f, 0.05f, 150), Triple(0.045f, 0.014f, 220), Triple(0.012f, 0.0016f, 255))) {
                    p.strokeWidth = h * wide; p.alpha = a; p.maskFilter = BlurMaskFilter(max(1f, h * soft), BlurMaskFilter.Blur.NORMAL)
                    c.drawCircle(x, y, rad, p)
                }
                p.maskFilter = null; p.shader = null; p.style = Paint.Style.FILL; p.alpha = 255
            }
            WallStyle.EMOJI -> {
                back(col[0], col[3])
                glow(0f, h * 0.3f, h * 0.6f, col[1], 150)
                val signs = signs(k.emoji).ifEmpty { listOf("🍱", "🌶️", "🍋") }
                val gap = h / 8.5f
                p.textSize = gap * 0.42f; p.textAlign = Paint.Align.CENTER; p.color = Color.WHITE
                val half = (x1 / gap).toInt() + 1
                val start = r.nextInt(100)
                for (gy in -1..9) for (gx in -half..half) {
                    val x = gx * gap + (if (gy % 2 == 0) 0f else gap / 2); val y = gy * gap + gap * 0.7f
                    c.save(); c.translate(x, y); c.rotate(-18f + r.nextFloat() * 36f)
                    c.drawText(signs[Math.floorMod(start + gx + gy * 2, signs.size)], 0f, p.textSize * 0.35f, p)
                    c.restore()
                }
            }
            WallStyle.PHOTO -> {}
        }
        c.translate(-w / 2, 0f)
    }

    /** The single emoji in a text. */
    fun signs(s: String): List<String> {
        val it = java.text.BreakIterator.getCharacterInstance(); it.setText(s)
        val out = ArrayList<String>(); var a = it.first(); var b = it.next()
        while (b != java.text.BreakIterator.DONE) {
            val x = s.substring(a, b); val c = x.codePointAt(0)
            if (c >= 0x1F000 || c in 0x2600..0x27BF || c in 0x2B00..0x2BFF) out.add(x) else if (c == 0x200D || c == 0xFE0F) out.removeLastOrNull()?.let { l -> out.add(l + x) }
            a = b; b = it.next()
        }
        return out.distinct().take(6)
    }

    private fun blur(b: Bitmap, soft: Int): Bitmap {
        val k = 1.5f + soft * 0.0105f * b.height / 100f
        val w = max(8, (b.width / k).toInt()); val h = max(8, (b.height / k).toInt())
        val small = Bitmap.createScaledBitmap(half(b, w, h), w, h, true).copy(Bitmap.Config.ARGB_8888, true)
        val px = IntArray(w * h); small.getPixels(px, 0, w, 0, 0, w, h)
        repeat(3) { box(px, w, h, 2) }
        small.setPixels(px, 0, w, 0, 0, w, h)
        // Back up in steps, which hides the squares of the small picture.
        val mid = Bitmap.createScaledBitmap(small, max(w, b.width / 3), max(h, b.height / 3), true)
        return Bitmap.createScaledBitmap(mid, b.width, b.height, true).copy(Bitmap.Config.ARGB_8888, true)
    }

    /** Halves a picture until it is close to the size asked for, so nothing in it is skipped. */
    private fun half(b: Bitmap, w: Int, h: Int): Bitmap {
        var x = b
        while (x.width / 2 >= w && x.height / 2 >= h) x = Bitmap.createScaledBitmap(x, x.width / 2, x.height / 2, true)
        return x
    }

    /** Averages every point with [r] neighbours on each side, across and then down. */
    fun box(px: IntArray, w: Int, h: Int, r: Int) {
        val line = IntArray(max(w, h)); val n = 2 * r + 1
        fun run(at: Int, step: Int, len: Int) {
            for (i in 0 until len) line[i] = px[at + i * step]
            for (i in 0 until len) {
                var x = 0; var y = 0; var z = 0
                for (d in -r..r) { val c = line[(i + d).coerceIn(0, len - 1)]; x += c shr 16 and 255; y += c shr 8 and 255; z += c and 255 }
                px[at + i * step] = (0xFF shl 24) or (x / n shl 16) or (y / n shl 8) or (z / n)
            }
        }
        for (y in 0 until h) run(y * w, 1, w)
        for (x in 0 until w) run(x, w, h)
    }

    // ---- photos

    private fun dir(ctx: Context) = File(ctx.filesDir, "walls").apply { mkdirs() }
    fun has(ctx: Context, k: Wall) = k.style != WallStyle.PHOTO || (k.photo.isNotEmpty() && File(dir(ctx), k.photo).exists())

    /** The last photo stays open in memory while it is being placed. */
    private var held: Pair<String, Bitmap>? = null
    @Synchronized private fun load(ctx: Context, name: String, side: Int): Bitmap? {
        if (name.isEmpty()) return null
        val key = "$name@$side"
        held?.let { if (it.first == key) return it.second }
        return try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(File(dir(ctx), name))) { d, i, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val s = min(1f, side.toFloat() / max(i.size.width, i.size.height))
                if (s < 1f) d.setTargetSize(max(1, (i.size.width * s).toInt()), max(1, (i.size.height * s).toInt()))
            }.also { held = key to it }
        } catch (_: Exception) { null }
    }
    @Synchronized fun letGo() { held = null }

    private fun photo(ctx: Context, c: Canvas, k: Wall, w: Int, h: Int): Boolean {
        val b = load(ctx, k.photo, if (h > 1500) PHOTO else 1400) ?: return false
        val s = max(w.toFloat() / b.width, h.toFloat() / b.height) * k.zoom
        val m = Matrix().apply { setScale(s, s); postTranslate((w - b.width * s) * k.fx, (h - b.height * s) * k.fy) }
        c.drawBitmap(b, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG))
        return true
    }

    private const val PHOTO = 3600

    /** Takes a copy of a photo the user picked. The original is never touched. Returns null when it can't be read. */
    fun take(ctx: Context, uri: Uri): String? = try {
        val b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, i, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val s = min(1f, PHOTO.toFloat() / max(i.size.width, i.size.height))
            if (s < 1f) d.setTargetSize(max(1, (i.size.width * s).toInt()), max(1, (i.size.height * s).toInt()))
        }
        val name = "p${System.currentTimeMillis()}.jpg"
        val part = File(dir(ctx), "$name.part")
        part.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 93, it) }
        if (part.renameTo(File(dir(ctx), name))) name else null
    } catch (_: Exception) { null }

    /** Deletes copies of photos that no wallpaper uses any more. */
    fun sweep(ctx: Context, store: Store, but: String = "") {
        val keep = saved(ctx, store).map { it.photo } + (Wall.parse(store.wall)?.photo ?: "") + (Wall.parse(store.lockWall)?.photo ?: "") + but
        dir(ctx).listFiles()?.forEach { if (it.name !in keep) it.delete() }
    }

    // ---- the user's own

    private const val MOST = 24
    fun saved(ctx: Context, store: Store): List<Wall> = try { JSONArray(store.walls).let { a -> (0 until a.length()).mapNotNull { Wall.from(a.getJSONObject(it)) } } } catch (_: Exception) { emptyList<Wall>() }.filter { has(ctx, it) }
    fun save(ctx: Context, store: Store, k: Wall) = write(store, (listOf(k) + saved(ctx, store).filter { it != k }).take(MOST))
    fun forget(ctx: Context, store: Store, k: Wall) = write(store, saved(ctx, store).filter { it != k })
    private fun write(store: Store, l: List<Wall>) { store.walls = JSONArray(l.map { it.toJson() }).toString() }

    // ---- on the phone

    /** Whether the wallpaper on the home screen is the one AI Launcher put there last. */
    fun ours(ctx: Context, store: Store) = store.wall.isNotEmpty() && try { WallpaperManager.getInstance(ctx).getWallpaperId(WallpaperManager.FLAG_SYSTEM) == store.wallId } catch (_: Exception) { false }

    /** The same for the lock screen, which may show the wallpaper of the home screen. */
    private fun lockOurs(ctx: Context, store: Store): Boolean {
        if (store.lockWall.isEmpty()) return false
        val id = try { WallpaperManager.getInstance(ctx).getWallpaperId(WallpaperManager.FLAG_LOCK) } catch (_: Exception) { return false }
        return id == store.lockWallId && (id >= 0 || ours(ctx, store))
    }

    /** True while a wallpaper is being set, when Android's answers about it can't be trusted. */
    @Volatile var setting = false
        private set

    /** Sets it, and says what went wrong or null. [which] is made of WallpaperManager's flags. */
    @Synchronized fun put(ctx: Context, store: Store, k: Wall, which: Int, night: Boolean): String? = try {
        setting = true
        val m = WallpaperManager.getInstance(ctx)
        if (!m.isWallpaperSupported || !m.isSetWallpaperAllowed) "This phone doesn't allow changing the wallpaper"
        else {
            val (w, h) = canvas(ctx, store).let { it[0] to it[1] }
            val b = render(ctx, if (night && k.pair) k.nightly() else k, w, h)
            val lock = which and WallpaperManager.FLAG_LOCK != 0
            // Setting only the home screen gives a lock screen that shared its wallpaper one of its own, with a new number.
            val keptLock = !lock && lockOurs(ctx, store)
            if (b == null) "That photo is gone"
            else if (m.setBitmap(b, null, true, which) == 0) "Android didn't take this wallpaper"
            else {
                if (which and WallpaperManager.FLAG_SYSTEM != 0) {
                    store.wall = k.toJson().toString(); store.wallNight = night; store.wallLight = wantsDark(b)
                    // Android still gives the old colours for a while, so AI Launcher remembers these itself.
                    store.wallSeed = try { Tone.main(android.app.WallpaperColors.fromBitmap(b)) } catch (_: Exception) { null }
                    store.wallId = m.getWallpaperId(WallpaperManager.FLAG_SYSTEM)
                }
                if (lock) { store.lockWall = k.toJson().toString(); store.lockWallNight = night }
                if (lock || keptLock) store.lockWallId = m.getWallpaperId(WallpaperManager.FLAG_LOCK)
                null
            }
        }
    } catch (e: Exception) { android.util.Log.w("AiLauncher", "wallpaper failed", e); "Couldn't set that wallpaper" } catch (_: OutOfMemoryError) { "There isn't enough memory free for that" }
    finally { setting = false; letGo() }

    /** Swaps to the light or dark version of a pair, on the home screen and the lock screen. True when the home screen changed. Leaves a wallpaper alone that was set somewhere else since. */
    @Synchronized fun follow(ctx: Context, store: Store, night: Boolean): Boolean {
        val home = Wall.parse(store.wall)?.takeIf { it.pair && store.wallNight != night && ours(ctx, store) }
        val lock = Wall.parse(store.lockWall)?.takeIf { it.pair && store.lockWallNight != night && lockOurs(ctx, store) }
        if (home != null && home == lock) return put(ctx, store, home, WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK, night) == null
        val done = home != null && put(ctx, store, home, WallpaperManager.FLAG_SYSTEM, night) == null
        if (lock != null) put(ctx, store, lock, WallpaperManager.FLAG_LOCK, night)
        return done
    }

    // ---- can it be read

    /**
     * How well text stands out from what is behind it, from 0 to 1: the share of points with enough contrast, less what
     * a busy picture takes away. [px] is the part of the picture behind the text.
     */
    fun clarity(px: IntArray, w: Int, text: Int): Float {
        if (px.isEmpty() || w <= 1) return 1f
        val ink = light(text)
        var bad = 0; var jumps = 0.0; var n = 0; var last = 0.0
        for (i in px.indices) {
            val l = light(px[i])
            val c = (max(l, ink) + 0.05) / (min(l, ink) + 0.05)
            if (c < 3.0) bad++
            // Eyes see steps in brightness, not in light, so a square root comes close enough.
            val s = kotlin.math.sqrt(l)
            if (i % w != 0) { jumps += kotlin.math.abs(s - last); n++ }
            last = s
        }
        val busy = (jumps / max(1, n) - 0.03).coerceIn(0.0, 0.1) * 4
        return (1.0 - bad.toDouble() / px.size - busy).coerceIn(0.0, 1.0).toFloat()
    }
    /** True when dark text reads better than white where the clock is. Android only asks for dark text on nearly white pictures. */
    fun wantsDark(b: Bitmap): Boolean {
        val w = min(b.width, (b.height * 0.45f).toInt()); val y = b.height * 5 / 100; val h = b.height * 37 / 100
        val s = Bitmap.createScaledBitmap(Bitmap.createBitmap(b, (b.width - w) / 2, y, w, h), 60, 50, true); val px = IntArray(3000); s.getPixels(px, 0, 60, 0, 0, 60, 50)
        return clarity(px, 60, 0xFF1B1B1F.toInt()) > clarity(px, 60, Color.WHITE)
    }

    /** How much light a colour gives off, from 0 to 1, the way contrast is measured. */
    private fun light(c: Int): Double {
        fun f(v: Int): Double { val x = v / 255.0; return if (x <= 0.04045) x / 12.92 else Math.pow((x + 0.055) / 1.055, 2.4) }
        return 0.2126 * f(c shr 16 and 255) + 0.7152 * f(c shr 8 and 255) + 0.0722 * f(c and 255)
    }
    const val CLEAR = 0.86f
}

/** The colour AI Launcher takes from the wallpaper, or none. */
object Tone {
    /** Null is AI Launcher's own plain glass and light blue. */
    @Volatile var seed: Int? = null
        private set

    fun set(c: Int?): Boolean { val was = seed; seed = c; return was != c }

    /** The colour to work with: the liveliest of the wallpaper's main ones. */
    fun pick(all: List<Int>): Int? = all.maxByOrNull { val h = hsl(it); h[1] * (1f - kotlin.math.abs(2f * h[2] - 1f)) + 0.02f * (all.size - all.indexOf(it)) }

    fun main(w: android.app.WallpaperColors): Int? = pick(listOfNotNull(w.primaryColor, w.secondaryColor, w.tertiaryColor).map { it.toArgb() })

    fun want(store: Store, w: android.app.WallpaperColors?): Int? = when (store.tone) {
        "" -> null
        "auto" -> w?.let { main(it) }
        else -> Wall.colour(store.tone)
    }

    private fun hsl(c: Int) = FloatArray(3).also { ColorUtils.colorToHSL(c, it) }
    /** The seed's hue, as strong and as light as asked for. Greys stay grey. */
    fun of(seed: Int, strong: Float, light: Float): Int { val h = hsl(seed); h[1] = min(h[1], 1f).let { if (it < 0.08f) it else max(it, 0.35f) * strong }; h[2] = light; return ColorUtils.HSLToColor(h) }

    val accent get() = seed?.let { of(it, 0.95f, 0.81f) } ?: 0xFFA9CBFF.toInt()
}
