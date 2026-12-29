package app.tiffin.launcher

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import kotlin.math.max
import kotlin.math.min

/** Finds a place for each tile, row by row, in the first gap it fits. Sizes and places are in columns and rows. */
fun packTiles(sizes: List<Pair<Int, Int>>, cols: Int): List<Pair<Int, Int>> {
    val full = ArrayList<BooleanArray>()
    fun free(c: Int, r: Int) = r >= full.size || !full[r][c]
    return sizes.map { (w0, h) ->
        val w = w0.coerceAtMost(cols)
        var r = 0
        while (true) {
            val c = (0..cols - w).firstOrNull { c -> (0 until w).all { x -> (0 until h).all { y -> free(c + x, r + y) } } }
            if (c != null) {
                while (full.size < r + h) full.add(BooleanArray(cols))
                for (x in 0 until w) for (y in 0 until h) full[r + y][c + x] = true
                return@map c to r
            }
            r++
        }
        @Suppress("UNREACHABLE_CODE") (0 to 0)
    }
}

/**
 * The home screen in small, as it will be. Everything chosen during setup shows here at once, and moves to its place the
 * way it does on the real one.
 */
@SuppressLint("ViewConstructor")
class HomePreview(ctx: Context) : View(ctx) {
    class Mini(val key: String, val name: String, val icon: Drawable)
    /** What there is to show. [tiers] says how big each app is: 2, 1 or 0. */
    class Scene(
        val apps: List<Mini> = emptyList(), val tiers: List<Int> = emptyList(), val dock: List<Drawable> = emptyList(),
        val quick: String = "", val quickIcon: Drawable? = null, val search: Int = 2, val greeting: String = "", val weather: String = "", val rates: String = "",
        val drawer: Int = CLOSED, val shelves: List<Pair<String, List<Drawable>>> = emptyList(), val all: List<Drawable> = emptyList(),
    )
    companion object { const val CLOSED = 0; const val SHELVES = 1; const val LETTERS = 2; private const val TALL = 2.06f; private const val QUICK = "#quick" }

    private class Tile(var name: String, var icon: Drawable?, var from: RectF, var to: RectF, var gone: Boolean = false, var fresh: Boolean = false, var late: Float = 0f) { val now = RectF() }

    private var scene = Scene()
    private var look = Look(false)
    private var painter = GlassPainter(look, false, 1.2f)
    private var strong = GlassPainter(look, true, 1.2f)
    private var wall: Bitmap? = null
    private var before: Bitmap? = null
    private var fade = 1f
    private var move = 1f
    private var pillFrom = RectF(); private var pillTo = RectF()
    private var pillA0 = 1f; private var pillA1 = 1f
    private var up = 0f
    private var kind = SHELVES
    private val tiles = LinkedHashMap<String, Tile>()
    private var fadeRun: ValueAnimator? = null
    private var moveRun: ValueAnimator? = null
    private var upRun: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path(); private val shape = Path()
    private val r = RectF()

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES; contentDescription = "A small picture of your home screen" }

    private fun run(ms: Long, step: (Float) -> Unit, end: () -> Unit = {}): ValueAnimator? {
        if (Feel.calm || !isAttachedToWindow) { step(1f); end(); invalidate(); return null }
        return ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms; interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { step(it.animatedValue as Float); invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(a: android.animation.Animator) = end() })
            start()
        }
    }

    /** A new wallpaper fades in. [light] is for one that needs dark text. */
    fun paper(b: Bitmap, light: Boolean, veil: Float) {
        if (b === wall) { glass(light, veil); return }
        fadeRun?.cancel()
        before = wall; wall = b; glass(light, veil)
        fade = if (before == null) 1f else 0f
        fadeRun = run(420, { fade = it }) { before = null }
        invalidate()
    }

    /** Takes over the colours again after they changed. */
    fun glass(light: Boolean = look.light, veil: Float = look.veil) { look = Look(light, veil); painter = GlassPainter(look, false, 1.2f); strong = GlassPainter(look, true, 1.2f); invalidate() }

    /** [grand] lets the tiles come in one after the other. */
    fun show(s: Scene, grand: Boolean = false) {
        val was = scene
        scene = s
        place(grand)
        if (was.drawer != s.drawer) {
            if (s.drawer != CLOSED) kind = s.drawer
            val to = if (s.drawer == CLOSED) 0f else 1f; val from = up
            if (from != to) { upRun?.cancel(); upRun = run(460, { up = from + (to - from) * Feel.ENTER.getInterpolation(it) }) }
        }
        invalidate()
    }

    // ---- where things stand, for a screen one wide

    private fun pill(at: Int): RectF {
        val top = when (at) { 0 -> 0.13f; 1 -> 0.66f; 2 -> TALL - 0.385f; 3 -> TALL - 0.16f; else -> TALL - 0.385f }
        return RectF(0.055f, top, 0.945f, top + 0.105f)
    }
    private fun dockTop(s: Scene) = TALL - (if (s.search == 3) 0.36f else 0.235f)
    private fun headTop(s: Scene) = if (s.search == 0) 0.29f else 0.17f

    private fun place(grand: Boolean) {
        val s = scene
        moveRun?.cancel()
        for (t in tiles.values) t.from = RectF(t.now)
        val spans = listOf(2 to 1) + s.tiers.map { when (it) { 2 -> 2 to 2; 1 -> 2 to 1; else -> 1 to 1 } }
        // The big ones first, then the wide tile in the middle, as on the real page.
        val order = (0..s.apps.size).sortedByDescending { i -> if (i == 0) 3f else spans[i].let { (a, b) -> a * b.toFloat() } }
        val spots = packTiles(order.map { spans[it] }, 6)
        val gap = 0.018f; val cell = (0.89f - gap * 5) / 6; val high = 0.142f
        val top = headTop(s) + 0.5f + (if (s.search == 1) 0.14f else 0f)
        val floor = (if (s.search == 2) TALL - 0.4f else dockTop(s)) - 0.015f
        val seen = HashSet<String>()
        order.forEachIndexed { n, i ->
            val (c, row) = spots[n]; val (w, h) = spans[i]
            val to = RectF(0.055f + c * (cell + gap), top + row * (high + gap), 0f, 0f)
            to.right = to.left + w * cell + (w - 1) * gap; to.bottom = to.top + h * high + (h - 1) * gap
            if (to.bottom > floor) return@forEachIndexed
            val key = if (i == 0) QUICK else s.apps[i - 1].key
            val name = if (i == 0) s.quick else s.apps[i - 1].name; val icon = if (i == 0) s.quickIcon else s.apps[i - 1].icon
            seen.add(key)
            val old = tiles[key]
            if (old == null) tiles[key] = Tile(name, icon, RectF(to), to, fresh = true, late = if (grand) min(0.6f, n * 0.055f) else 0f)
            else { old.name = name; old.icon = icon; old.to = to; old.late = 0f; if (old.gone || grand) { old.from = RectF(to); old.fresh = true; old.gone = false; if (grand) old.late = min(0.6f, n * 0.055f) } else old.fresh = false }
        }
        for ((k, t) in tiles) if (k !in seen) { t.gone = true; t.fresh = false; t.late = 0f }
        pillFrom = if (pillTo.isEmpty) pill(s.search) else current(pillFrom, pillTo); pillTo = pill(s.search)
        pillA0 = pillA0 + (pillA1 - pillA0) * move; pillA1 = if (s.search == 4) 0f else 1f
        move = 0f
        moveRun = run(if (grand) 1150 else 460, { move = it }) { tiles.values.removeAll { it.gone } }
        if (moveRun == null) for (t in tiles.values) t.now.set(t.to)
    }

    private fun current(a: RectF, b: RectF): RectF { val t = Feel.ENTER.getInterpolation(move); return RectF(a.left + (b.left - a.left) * t, a.top + (b.top - a.top) * t, a.right + (b.right - a.right) * t, a.bottom + (b.bottom - a.bottom) * t) }

    // ---- drawing

    override fun onDraw(c: Canvas) {
        val w = min(width - context.dp(28f), (height - context.dp(14f)) / TALL)
        if (w <= 0) return
        val h = w * TALL; val x = (width - w) / 2; val y = (height - h) / 2
        // Light from the screen falls on what is around it.
        val reach = h * 0.62f
        paint.shader = RadialGradient(width / 2f, height / 2f, reach, intArrayOf(withAlpha(Tone.accent, 0x3A), withAlpha(Tone.accent, 0)), null, Shader.TileMode.CLAMP)
        // It fades out before the view ends, or its edge would show as a line.
        if (width < reach * 2) paint.shader.setLocalMatrix(android.graphics.Matrix().apply { setScale(width / 2f / reach, 1f, width / 2f, 0f) })
        if (!Feel.solid) c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null
        c.save(); c.translate(x, y)
        val round = w * 0.115f; val rim = max(2f, w * 0.018f)
        paint.style = Paint.Style.FILL; paint.color = 0xFF05070C.toInt()
        c.drawRoundRect(-rim, -rim, w + rim, h + rim, round + rim, round + rim, paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = context.dp(1f); paint.color = 0x59FFFFFF
        c.drawRoundRect(-rim, -rim, w + rim, h + rim, round + rim, round + rim, paint)
        paint.style = Paint.Style.FILL
        clip.rewind(); clip.addRoundRect(0f, 0f, w, h, round, round, Path.Direction.CW)
        c.clipPath(clip)
        paint.color = 0xFF10182A.toInt(); c.drawRect(0f, 0f, w, h, paint)
        before?.let { picture(c, it, w, h, 1f) }
        wall?.let { picture(c, it, w, h, fade) }
        // The home screen steps back while the apps come up, so the two never show through each other.
        if (up < 0.98f) {
            val layer = if (up > 0f) c.saveLayerAlpha(0f, 0f, w, h, ((1f - up) * 255).toInt()) else -1
            screen(c, w, h)
            if (layer >= 0) c.restoreToCount(layer)
        }
        if (up > 0f) drawer(c, w, h)
        c.restore()
    }

    private val fit = Matrix()
    private fun picture(c: Canvas, b: Bitmap, w: Float, h: Float, a: Float) {
        val s = max(w / b.width, h / b.height)
        fit.setScale(s, s); fit.postTranslate((w - b.width * s) / 2, (h - b.height * s) / 2)
        paint.color = Color.BLACK; paint.alpha = (a * 255).toInt()
        c.drawBitmap(b, fit, paint); paint.alpha = 255
    }

    private fun words(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, room: Float, bold: Boolean = false, mid: Boolean = false, face: android.graphics.Typeface? = null) {
        if (s.isEmpty() || size <= 0) return
        ink.textSize = size; ink.color = color; ink.typeface = face ?: if (bold) Fonts.sansMedium else Fonts.sans
        val t = TextUtils.ellipsize(s, ink, room, TextUtils.TruncateAt.END).toString()
        c.drawText(t, if (mid) x - ink.measureText(t) / 2 else x, y, ink)
    }

    private fun icon(c: Canvas, d: Drawable?, cx: Float, cy: Float, size: Float, alpha: Int = 255) {
        d ?: return
        d.setBounds((cx - size / 2).toInt(), (cy - size / 2).toInt(), (cx + size / 2).toInt(), (cy + size / 2).toInt())
        d.alpha = alpha; d.draw(c); d.alpha = 255
    }

    /** A pane of glass. */
    private fun pane(c: Canvas, b: RectF, radius: Float, over: Boolean = false) {
        c.save(); c.translate(b.left, b.top)
        shape.rewind(); shape.addRoundRect(0f, 0f, b.width(), b.height(), radius, radius, Path.Direction.CW)
        (if (over) strong else painter).draw(c, shape, b.width(), b.height())
        c.restore()
    }

    private fun screen(c: Canvas, w: Float, h: Float) {
        val s = scene; val l = 0.075f * w
        val head = headTop(s) * w
        val now = java.util.Calendar.getInstance()
        val clock = android.text.format.DateFormat.getTimeFormat(context).format(now.time).filter { it.isDigit() || it == ':' }
        words(c, s.greeting, l, head, w * 0.058f, look.sub, w * 0.85f)
        words(c, clock, l, head + w * 0.215f, w * 0.215f, look.text, w * 0.85f, face = Fonts.dot(context))
        words(c, s.weather, l, head + w * 0.32f, w * 0.052f, look.text, w * 0.85f)
        words(c, s.rates, l, head + w * (if (s.weather.isEmpty()) 0.32f else 0.4f), w * 0.047f, look.sub, w * 0.85f)
        for (t in tiles.values) tile(c, t, w)
        // The dock
        val top = dockTop(s) * w
        r.set(0.055f * w, top, 0.945f * w, top + 0.17f * w)
        pane(c, r, w * 0.07f)
        val n = max(1, s.dock.size); val each = r.width() / n
        s.dock.forEachIndexed { i, d -> icon(c, d, r.left + each * (i + 0.5f), r.centerY(), w * 0.112f) }
        val a = pillA0 + (pillA1 - pillA0) * move
        if (a > 0.02f) {
            val p = current(pillFrom, pillTo)
            r.set(p.left * w, p.top * w, p.right * w, p.bottom * w)
            val layer = if (a < 1f) c.saveLayerAlpha(0f, 0f, w, h, (a * 255).toInt()) else -1
            pane(c, r, r.height() / 2)
            icon(c, Glyph("search", look.text), r.left + w * 0.06f, r.centerY(), w * 0.05f)
            words(c, "Search", r.left + w * 0.11f, r.centerY() + w * 0.017f, w * 0.048f, look.sub, w * 0.4f)
            icon(c, Glyph("spark", look.text), r.right - w * 0.06f, r.centerY(), w * 0.05f)
            if (layer >= 0) c.restoreToCount(layer)
        }
    }

    private fun tile(c: Canvas, t: Tile, w: Float) {
        val k = if (t.late > 0f || moveRun != null && t.fresh) ((move - t.late) / (1f - 0.6f)).coerceIn(0f, 1f) else move
        val e = Feel.ENTER.getInterpolation(k)
        t.now.set(t.from.left + (t.to.left - t.from.left) * e, t.from.top + (t.to.top - t.from.top) * e, t.from.right + (t.to.right - t.from.right) * e, t.from.bottom + (t.to.bottom - t.from.bottom) * e)
        val seen = if (t.fresh) e else if (t.gone) 1f - e else 1f
        if (seen <= 0.01f) return
        r.set(t.now.left * w, t.now.top * w, t.now.right * w, t.now.bottom * w)
        c.save()
        if (seen < 1f) { val z = 0.7f + 0.3f * seen; c.scale(z, z, r.centerX(), r.centerY()); if (t.fresh) c.translate(0f, (1f - seen) * w * 0.05f) }
        val a = (seen * 255).toInt()
        val layer = if (a < 255) c.saveLayerAlpha(r.left - 4, r.top - 4, r.right + 4, r.bottom + 4, a) else -1
        pane(c, r, min(r.width(), r.height()) * 0.3f)
        val big = r.height() > w * 0.2f; val wide = r.width() > r.height() * 1.4f
        when {
            big -> { icon(c, t.icon, r.centerX(), r.top + r.height() * 0.42f, r.height() * 0.42f); words(c, t.name, r.centerX(), r.bottom - r.height() * 0.13f, w * 0.042f, look.text, r.width() * 0.86f, true, true) }
            wide -> { val i = r.height() * 0.56f; icon(c, t.icon, r.left + r.height() * 0.46f, r.centerY(), i); words(c, t.name, r.left + r.height() * 0.84f, r.centerY() + w * 0.014f, w * 0.039f, look.text, r.width() - r.height() * 0.95f, true) }
            else -> icon(c, t.icon, r.centerX(), r.centerY(), min(r.width(), r.height()) * 0.66f)
        }
        if (layer >= 0) c.restoreToCount(layer)
        c.restore()
    }

    private fun drawer(c: Canvas, w: Float, h: Float) {
        c.drawColor(withAlpha(Color.BLACK, (up * 90).toInt()))
        c.save(); c.translate(0f, (1f - up) * h)
        r.set(-2f, w * 0.12f, w + 2f, h + w * 0.2f)
        pane(c, r, w * 0.1f, true)
        paint.color = look.muted; c.drawRoundRect(w * 0.43f, w * 0.16f, w * 0.57f, w * 0.175f, w, w, paint)
        r.set(w * 0.055f, w * 0.22f, w * 0.945f, w * 0.325f)
        paint.color = look.plate; c.drawRoundRect(r, r.height() / 2, r.height() / 2, paint)
        words(c, "Search apps and more", w * 0.12f, r.centerY() + w * 0.017f, w * 0.046f, look.muted, w * 0.7f)
        if (kind == SHELVES) scene.shelves.forEachIndexed { i, (name, apps) ->
            val y = w * (0.37f + i * 0.31f)
            if (y > h) return@forEachIndexed
            r.set(w * 0.055f, y, w * 0.945f, y + w * 0.285f)
            paint.color = look.plate; c.drawRoundRect(r, w * 0.06f, w * 0.06f, paint)
            words(c, name, w * 0.095f, y + w * 0.075f, w * 0.046f, look.text, w * 0.7f, true)
            apps.take(5).forEachIndexed { n, d -> icon(c, d, w * (0.155f + n * 0.173f), y + w * 0.18f, w * 0.115f) }
        } else scene.all.take(40).forEachIndexed { n, d ->
            icon(c, d, w * (0.155f + (n % 5) * 0.173f), w * (0.45f + (n / 5) * 0.2f), w * 0.12f)
        }
        c.restore()
    }

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); fadeRun?.cancel(); moveRun?.cancel(); upRun?.cancel() }
}

/** Behind the setup pages: the chosen wallpaper, far out of focus and dimmed so everything on it reads well. */
class Backdrop(private val plain: Drawable) : Drawable() {
    private var now: Bitmap? = null
    private var was: Bitmap? = null
    private var t = 1f
    private var run: ValueAnimator? = null
    private val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val m = Matrix()
    private val veil = Paint()

    fun show(b: Bitmap?) {
        if (b === now || Feel.solid) return
        was = now; now = b; run?.cancel(); t = 0f
        if (Feel.calm) { t = 1f; was = null; invalidateSelf(); return }
        run = ValueAnimator.ofFloat(0f, 1f).apply { duration = 520; addUpdateListener { t = it.animatedValue as Float; invalidateSelf() }; start() }
    }

    override fun onBoundsChange(b: android.graphics.Rect) {
        plain.bounds = b
        val n = 0xFF0A0E18.toInt()
        veil.shader = LinearGradient(0f, 0f, 0f, b.height().toFloat(), intArrayOf(withAlpha(n, 0x9E), withAlpha(n, 0xC8), withAlpha(n, 0xE0)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
    }

    private fun one(c: Canvas, b: Bitmap?, a: Float) {
        if (a <= 0f) return
        if (b == null) return
        val s = max(bounds.width().toFloat() / b.width, bounds.height().toFloat() / b.height)
        m.setScale(s, s); m.postTranslate((bounds.width() - b.width * s) / 2, (bounds.height() - b.height * s) / 2)
        p.alpha = (a * 255).toInt(); c.drawBitmap(b, m, p)
    }

    override fun draw(c: Canvas) {
        plain.draw(c)
        if (now == null && was == null) return
        one(c, was, if (now == null) 1f - t else 1f)
        one(c, now, t)
        veil.alpha = if (now == null) ((1f - t) * 255).toInt() else if (was == null) (t * 255).toInt() else 255
        c.drawRect(bounds, veil)
    }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.OPAQUE
}

/** How far along the setup is. The bar runs on instead of jumping. */
class Steps(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var of = 1
    private var at = 0f
    private var run: ValueAnimator? = null

    fun set(on: Int, of: Int) {
        this.of = max(1, of)
        contentDescription = "Step $on of $of"
        val from = at; run?.cancel()
        if (Feel.calm || !isLaidOut) { at = on.toFloat(); invalidate(); return }
        run = ValueAnimator.ofFloat(from, on.toFloat()).apply { duration = 380; interpolator = Feel.ENTER; addUpdateListener { at = it.animatedValue as Float; invalidate() }; start() }
    }

    override fun onDraw(c: Canvas) {
        val gap = context.dp(5f); val w = (width - gap * (of - 1)) / of; val h = context.dp(5f); val y = (height - h) / 2
        for (i in 0 until of) {
            val x = i * (w + gap)
            p.color = 0x2EFFFFFF; c.drawRoundRect(x, y, x + w, y + h, h / 2, h / 2, p)
            val f = (at - i).coerceIn(0f, 1f)
            if (f > 0f) { p.color = ACCENT; c.drawRoundRect(x, y, x + max(h, w * f), y + h, h / 2, h / 2, p) }
        }
    }
}
