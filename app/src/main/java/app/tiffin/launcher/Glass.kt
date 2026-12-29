package app.tiffin.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.TextView

/** Choices that hold for the whole app: how solid its glass is, and how it moves. */
object Feel {
    /** Reduce transparency: glass becomes a plain, opaque surface and nothing behind it is blurred. */
    @Volatile var solid = false
    /** The phone's own animations are off, so things change at once. */
    val calm get() = !android.animation.ValueAnimator.areAnimatorsEnabled()
    /** Slows down into place. */
    val ENTER = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
    const val MENU_IN = 220L
    const val MENU_OUT = 140L
    const val PANEL = 260L
}

/** Colours for text and glass that sit straight on the wallpaper. */
class Look(val light: Boolean, val veil: Float = 0f) {
    private val seed = Tone.seed
    val solid = Feel.solid
    val text = if (light) 0xFF101828.toInt() else 0xFFF7F9FF.toInt()
    /** How much is asked of the words, which are at their strongest long before the glass closes. */
    private val firm = minOf(1f, veil * 2.5f)
    val sub = withAlpha(text, ((if (light) 0xDB else 0xD6) + (if (light) 0x24 else 0x29) * firm).toInt())
    val faint = withAlpha(text, 0x33)
    /** Quieter words and hints on glass or on a page. */
    val muted = if (light) 0xFF46546A.toInt() else 0xFFBCC6D9.toInt()
    val shadow = if (light) withAlpha(Color.WHITE, (0x66 + 0x80 * firm).toInt()) else withAlpha(Color.BLACK, (0x99 + 0x5E * firm).toInt())
    /** Words straight on the wallpaper get a wider shadow the livelier it is. */
    val spread = 3f + 1.5f * firm
    /** What glass turns into when it may not be seen through. */
    val opaque = if (seed != null) (if (light) Tone.of(seed, 0.6f, 0.96f) else Tone.of(seed, 0.34f, 0.16f)) else if (light) 0xFFF7F9FF.toInt() else 0xFF1C2536.toInt()
    /** Tiles, dock and search bar, which lie on the wallpaper. */
    val fill = if (solid) opaque else glass(light).let { Veil.tint(it.first, it.second, veil) }
    /** Controls that float above everything else: menus, sheets, the box you type in. */
    val strongFill = if (solid) opaque else if (seed != null) (if (light) withAlpha(Tone.of(seed, 0.6f, 0.95f), 0xE0) else withAlpha(Tone.of(seed, 0.42f, 0.13f), 0xC7)) else if (light) 0xE0F7F9FF.toInt() else 0xC7141D30.toInt()
    val stroke = if (seed != null && !light) withAlpha(Tone.of(seed, 0.8f, 0.84f), 0x50) else if (light) 0xA0FFFFFF.toInt() else 0x44FFFFFF
    val press = if (light) 0x22000000 else 0x33FFFFFF
    /** Fills of the parts inside a glass panel. */
    val plate = if (light) 0x12101F39 else 0x17FFFFFF
    /** The hairline between rows. */
    val line = if (light) 0x220D1B30 else 0x1EFFFFFF
    /** A group of rows on a page of settings, or a card to read. Never see-through. */
    val group = if (light) Color.WHITE else if (seed != null) Tone.of(seed, 0.28f, 0.15f) else 0xFF1B2230.toInt()
    val accent get() = if (light) 0xFF1455B5.toInt() else ACCENT
    val onAccent get() = if (light) Color.WHITE else ON_ACCENT
    val danger = if (light) 0xFFAB2323.toInt() else DANGER

    companion object {
        /** Glass on the wallpaper at its clearest, and the colour it closes with. */
        fun glass(light: Boolean): Pair<Int, Int> {
            val s = Tone.seed
            return if (s == null) { if (light) 0x66FFFFFF to 0xFFF7F9FF.toInt() else 0x26E6EEFF to 0xFF101725.toInt() }
            else if (light) withAlpha(Tone.of(s, 0.8f, 0.9f), 0x8C) to Tone.of(s, 0.6f, 0.96f) else withAlpha(Tone.of(s, 0.7f, 0.68f), 0x38) to Tone.of(s, 0.5f, 0.11f)
        }
    }
}

/** Paints glass: a tint, light falling in from the upper left, and an edge that catches it at two corners. */
class GlassPainter(private val look: Look, private val strong: Boolean = false, strokePx: Float = 2f) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (strong) look.strongFill else look.fill }
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = look.line; strokeWidth = strokePx }
    /** The thickness of the pane, just inside its edge. Only panels that float are thick enough to show it. */
    private val bevel = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = strokePx * 5f }
    private var sw = -1f
    private var sh = -1f

    private fun light(w: Float, h: Float) {
        sw = w; sh = h
        val l = look.light
        // The light comes in at the same slant however wide the pane is.
        val reach = minOf(w, h) * 1.1f + 1f
        sheen.shader = LinearGradient(0f, 0f, reach * 0.45f, reach, intArrayOf(if (l) 0x5CFFFFFF else 0x20FFFFFF, if (l) 0x18FFFFFF else 0x08FFFFFF, 0), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        line.shader = LinearGradient(0f, 0f, w, h,
            if (l) intArrayOf(0xFFFFFFFF.toInt(), 0x9CFFFFFF.toInt(), 0x66FFFFFF, 0xE0FFFFFF.toInt()) else intArrayOf(0x8CFFFFFF.toInt(), 0x2EFFFFFF, 0x1AFFFFFF, 0x57FFFFFF),
            floatArrayOf(0f, 0.38f, 0.68f, 1f), Shader.TileMode.CLAMP)
        bevel.shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(if (l) 0x73FFFFFF else 0x1CFFFFFF, 0, 0, if (l) 0x40FFFFFF else 0x0DFFFFFF), floatArrayOf(0f, 0.3f, 0.75f, 1f), Shader.TileMode.CLAMP)
    }

    fun draw(c: Canvas, p: Path, w: Float, h: Float) {
        c.drawPath(p, fill)
        if (!look.solid) {
            if (w != sw || h != sh) light(w, h)
            c.drawPath(p, sheen)
            if (strong) { c.save(); c.clipPath(p); c.drawPath(p, bevel); c.restore() }
        }
        c.drawPath(p, line)
    }
}

/** A rounded rectangle of glass, for the search pill, dock and menus. */
class GlassDrawable(look: Look, private val radius: Float, strong: Boolean = false, strokePx: Float = 2f) : Drawable() {
    private val painter = GlassPainter(look, strong, strokePx)
    private val path = Path()
    private val r = RectF()

    override fun onBoundsChange(b: android.graphics.Rect) {
        r.set(b.left + 1f, b.top + 1f, b.right - 1f, b.bottom - 1f)
        path.reset()
        val rr = minOf(radius, r.height() / 2f, r.width() / 2f)
        path.addRoundRect(r, rr, rr, Path.Direction.CW)
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        painter.draw(canvas, path, bounds.width().toFloat(), bounds.height().toFloat())
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

object Fonts {
    private var dot: Typeface? = null
    /** DotGothic16, the dot-matrix font used for the clock and every number. */
    fun dot(ctx: Context): Typeface = dot ?: (try { ctx.resources.getFont(R.font.dotgothic16) } catch (_: Exception) { Typeface.MONOSPACE }).also { dot = it }
    val sans: Typeface get() = Typeface.create("sans-serif", Typeface.NORMAL)
    val sansMedium: Typeface get() = Typeface.create("sans-serif-medium", Typeface.NORMAL)
}

/** Soft shadow so text reads straight on the wallpaper. */
fun TextView.softShadow(look: Look) {
    setShadowLayer(context.dp(look.spread), 0f, context.dp(1f), look.shadow)
}

/** What a touch feels like, the same everywhere. The phone's own setting for touch feedback still decides whether there is any. */
object Buzz {
    private fun go(v: View, kind: Int) { v.performHapticFeedback(kind) }
    /** Something was picked from a few. */
    fun tick(v: View) = go(v, android.view.HapticFeedbackConstants.SEGMENT_TICK)
    /** A button that moves things along. */
    fun press(v: View) = go(v, android.view.HapticFeedbackConstants.CONTEXT_CLICK)
    fun switch(v: View, on: Boolean) = go(v, if (on) android.view.HapticFeedbackConstants.TOGGLE_ON else android.view.HapticFeedbackConstants.TOGGLE_OFF)
    /** It worked. */
    fun done(v: View) = go(v, android.view.HapticFeedbackConstants.CONFIRM)
    fun no(v: View) = go(v, android.view.HapticFeedbackConstants.REJECT)
}

/** Gives a button the small give under the finger that tiles have. */
@android.annotation.SuppressLint("ClickableViewAccessibility")
fun <T : View> T.springy(): T { setOnTouchListener { v, e -> when (e.actionMasked) { 0 -> v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start(); 1, 3 -> v.animate().scaleX(1f).scaleY(1f).setDuration(200).setInterpolator(Feel.ENTER).start() }; false }; return this }

/** Shrinks a view slightly while it is pressed. */
fun View.pressShrink(pressed: Boolean) {
    val s = if (pressed) 0.94f else 1f
    animate().scaleX(s).scaleY(s).setDuration(if (pressed) 90L else 160L).start()
}

/** A thin bar showing how much of the day has passed. */
class DayBar(ctx: Context) : View(ctx) {
    var look: Look = Look(false)
    var frac = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onDraw(c: Canvas) {
        val h = context.dp(3f)
        val top = (height - h) / 2f
        rect.set(0f, top, width.toFloat(), top + h)
        p.color = look.faint
        c.drawRoundRect(rect, h / 2, h / 2, p)
        p.color = withAlpha(look.text, 0xE6)
        rect.right = maxOf(h, width * frac)
        c.drawRoundRect(rect, h / 2, h / 2, p)
    }
}
