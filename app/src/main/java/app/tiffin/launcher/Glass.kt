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

/** Colours for text and glass that sit straight on the wallpaper. */
class Look(val light: Boolean) {
    val text = if (light) 0xFF1B1B1F.toInt() else Color.WHITE
    val sub = withAlpha(text, 0xD0)
    val faint = withAlpha(text, 0x33)
    val shadow = if (light) 0x66FFFFFF else 0x99000000.toInt()
    private val seed = Tone.seed
    val fill = if (seed != null) (if (light) withAlpha(Tone.of(seed, 0.8f, 0.9f), 0x8C) else withAlpha(Tone.of(seed, 0.7f, 0.68f), 0x3C)) else if (light) 0x5CFFFFFF else 0x2BFFFFFF
    val strongFill = if (seed != null) (if (light) withAlpha(Tone.of(seed, 0.6f, 0.95f), 0xE8) else withAlpha(Tone.of(seed, 0.34f, 0.135f), 0xF2)) else if (light) 0xE6FFFFFF.toInt() else 0xF0222226.toInt()
    val stroke = if (seed != null && !light) withAlpha(Tone.of(seed, 0.8f, 0.84f), 0x50) else if (light) 0xA0FFFFFF.toInt() else 0x44FFFFFF
    val press = if (light) 0x22000000 else 0x33FFFFFF
}

/** Paints see-through glass: a light tint, a diagonal sheen and a thin bright edge. */
class GlassPainter(private val look: Look, strong: Boolean = false, strokePx: Float = 2f) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (strong) look.strongFill else look.fill }
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = look.stroke; strokeWidth = strokePx }
    private var sw = -1f
    private var sh = -1f
    private val showSheen = !strong

    fun draw(c: Canvas, p: Path, w: Float, h: Float) {
        if (w != sw || h != sh) {
            sheen.shader = LinearGradient(
                0f, 0f, w * 0.85f, h,
                intArrayOf(0x44FFFFFF, 0x00FFFFFF, 0x14FFFFFF), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
            )
            sw = w; sh = h
        }
        c.drawPath(p, fill)
        if (showSheen) c.drawPath(p, sheen)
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
    setShadowLayer(context.dp(3f), 0f, context.dp(1f), look.shadow)
}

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
