package app.tiffin.launcher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** One tile of see-through glass: small (icon), medium (icon + name), big (icon, name, usage) or the wide centre tile. */
class TileView(ctx: Context, private var look: Look) : View(ctx) {
    companion object {
        const val SMALL = 0
        const val MEDIUM = 1
        const val BIG = 2
        const val CENTRE = 3
        const val RECT = 0
        const val COOKIE = 1
        const val CLOVER = 2
        const val SOFT = 3
        private const val N = 220
    }

    var icon: Drawable? = null
        set(v) { if (field !== v) { field = v; invalidate() } }
    var label: String = ""
        set(v) { if (field != v) { field = v; invalidate() } }
    var usage: String = ""
        set(v) { if (field != v) { field = v; invalidate() } }
    /** A small dot by the icon: the app has a notification. */
    var badge = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var pinned = false
        set(v) { if (field != v) { field = v; invalidate() } }
    /** Small icons on a big tile that open on their own: what is in a folder, or an app's first shortcuts. */
    var minis: List<Drawable> = emptyList()
        set(v) { field = v; invalidate() }
    var onMini: ((Int) -> Unit)? = null
    var folder = false
        set(v) { if (field != v) { field = v; invalidate() } }
    /** Something is held over this tile and would go into it. */
    var hot = false
        set(v) { if (field != v) { field = v; animate().scaleX(if (v) 1.12f else 1f).scaleY(if (v) 1.12f else 1f).setDuration(140).start(); invalidate() } }
    private var tapX = -1f
    private var tapY = -1f

    private var mode = SMALL
    private var prevMode = SMALL
    private var contentT = 1f
    private var kind = RECT
    private var fromKind = RECT
    private var shapeT = 1f
    private var painter = GlassPainter(look)
    private val path = Path()
    private var pw = -1; private var ph = -1; private var pk = -1; private var pf = -1; private var pt = -1f
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private var anim: ValueAnimator? = null
    private var shapeAnim: ValueAnimator? = null
    private val sp = { v: Float -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics) }

    init {
        isClickable = true
        isLongClickable = true
    }

    /** The name is drawn, not in a text view, so a screen reader has to be told. */
    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Button"
        if (contentDescription.isNullOrEmpty() && label.isNotEmpty())
            info.contentDescription = listOfNotNull(label, "new notification".takeIf { badge }, "$usage today".takeIf { usage.isNotEmpty() && mode == BIG }).joinToString(", ")
    }

    fun applyLook(l: Look) { look = l; painter = GlassPainter(l); invalidate() }

    fun tierMode() = mode

    /** Sets the tile's kind and shape; animates the content and shape change when asked. */
    fun setTier(newMode: Int, newKind: Int, animate: Boolean) {
        if (newMode == mode && newKind == kind) return
        if (newMode != mode) {
            anim?.cancel()
            if (animate && width > 0) {
                prevMode = mode; mode = newMode; contentT = 0f
                anim = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 420
                    addUpdateListener { contentT = it.animatedValue as Float; invalidate() }
                    start()
                }
            } else { prevMode = newMode; mode = newMode; contentT = 1f }
        }
        if (newKind != kind) {
            shapeAnim?.cancel()
            if (animate && width > 0) {
                fromKind = kind; kind = newKind; shapeT = 0f
                shapeAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 520
                    addUpdateListener { shapeT = it.animatedValue as Float; invalidate() }
                    start()
                }
            } else { fromKind = newKind; kind = newKind; shapeT = 1f }
        }
        invalidate()
    }

    override fun setPressed(pressed: Boolean) {
        val was = isPressed
        super.setPressed(pressed)
        if (was != pressed) pressShrink(pressed)
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) { tapX = e.x; tapY = e.y }
        return super.onTouchEvent(e)
    }

    override fun performClick(): Boolean {
        val i = if (mode == BIG && tapX >= 0f) (0 until shownMinis).firstOrNull { miniAt(it).contains(tapX, tapY) } else null
        tapX = -1f; tapY = -1f
        val go = onMini
        if (i != null && go != null) { playSoundEffect(android.view.SoundEffectConstants.CLICK); go(i); return true }
        return super.performClick()
    }

    private val shownMinis get() = if (folder) min(minis.size, 4) else min(minis.size, 3)

    /** The place of a small icon, with the space around it that belongs to it. */
    private fun miniAt(i: Int): RectF {
        val w = width.toFloat(); val h = height.toFloat()
        if (folder) {
            val s = min(w, h * 0.84f) * 0.4f; val x0 = w / 2 - s; val y0 = h * 0.07f
            return RectF(x0 + (i % 2) * s, y0 + (i / 2) * s, x0 + (i % 2 + 1) * s, y0 + (i / 2 + 1) * s)
        }
        val n = shownMinis; val s = min((w - context.dp(12f)) / 3, h * 0.36f); val x0 = w / 2 - s * n / 2
        return RectF(x0 + i * s, h * 0.61f, x0 + (i + 1) * s, h * 0.61f + s)
    }

    private fun drawMinis(c: Canvas) {
        for (i in 0 until shownMinis) {
            val r = miniAt(i); val half = r.width() * (if (folder) 0.42f else 0.40f)
            if (!folder) { fill.color = withAlpha(look.text, 0x24); c.drawCircle(r.centerX(), r.centerY(), half, fill) }
            val d = if (folder) half else half * 0.62f
            minis[i].setBounds((r.centerX() - d).toInt(), (r.centerY() - d).toInt(), (r.centerX() + d).toInt(), (r.centerY() + d).toInt())
            minis[i].draw(c)
        }
    }

    private fun superR(th: Double, a: Float, b: Float, n: Double): Double {
        val c = abs(cos(th)).pow(n) / a.toDouble().pow(n)
        val s = abs(sin(th)).pow(n) / b.toDouble().pow(n)
        return (c + s).pow(-1.0 / n)
    }

    private fun roundRectR(th: Double, a: Float, b: Float, rad: Float): Double {
        val dx = cos(th); val dy = sin(th)
        val rx = if (abs(dx) < 1e-9) Double.MAX_VALUE else a / abs(dx)
        val ry = if (abs(dy) < 1e-9) Double.MAX_VALUE else b / abs(dy)
        val r0 = min(rx, ry)
        val hx = abs(dx) * r0; val hy = abs(dy) * r0
        if (hx <= a - rad || hy <= b - rad) return r0
        val cx = (a - rad).toDouble(); val cy = (b - rad).toDouble()
        val d = abs(dx) * cx + abs(dy) * cy
        val disc = d * d - (cx * cx + cy * cy - rad.toDouble() * rad)
        return d + sqrt(maxOf(0.0, disc))
    }

    private fun radial(k: Int, th: Double, a: Float, b: Float, rad: Float): Double = when (k) {
        COOKIE -> superR(th, a, b, 2.8) * (1 + 0.045 * cos(9 * th)) / 1.045
        CLOVER -> superR(th, a, b, 2.3) * (1 - 0.11 * cos(4 * th)) / 1.11
        SOFT -> superR(th, a, b, 4.2)
        else -> roundRectR(th, a, b, rad)
    }

    private fun buildPath() {
        val w = width; val h = height
        if (w == pw && h == ph && kind == pk && fromKind == pf && shapeT == pt) return
        pw = w; ph = h; pk = kind; pf = fromKind; pt = shapeT
        path.reset()
        val inset = 1f
        val a = w / 2f - inset; val b = h / 2f - inset
        val rad = context.dp(if (mode == BIG) 22f else 18f).coerceAtMost(min(a, b))
        if (kind == RECT && shapeT >= 1f) {
            path.addRoundRect(inset, inset, w - inset, h - inset, rad, rad, Path.Direction.CW)
            return
        }
        val cx = w / 2f; val cy = h / 2f
        for (i in 0 until N) {
            val th = i * 2 * Math.PI / N
            val r1 = radial(kind, th, a, b, rad)
            val r = if (shapeT < 1f) radial(fromKind, th, a, b, rad) * (1 - shapeT) + r1 * shapeT else r1
            val x = cx + (r * cos(th)).toFloat(); val y = cy + (r * sin(th)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
    }

    override fun onDraw(c: Canvas) {
        if (width == 0) return
        buildPath()
        painter.draw(c, path, width.toFloat(), height.toFloat())
        if (isPressed) { fill.color = look.press; c.drawPath(path, fill) }
        if (contentT < 1f) {
            val n = c.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), ((1 - contentT) * 255).toInt())
            drawContent(c, prevMode); c.restoreToCount(n)
            val m = c.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (contentT * 255).toInt())
            drawContent(c, mode); c.restoreToCount(m)
        } else drawContent(c, mode)
        if (hot) { fill.color = withAlpha(ACCENT, 0x55); c.drawPath(path, fill) }
        if (pinned) {
            fill.color = look.text
            c.drawCircle(width - context.dp(14f), context.dp(14f), context.dp(3f), fill)
        }
    }

    private fun text(c: Canvas, s: String, x: Float, baseline: Float, size: Float, color: Int, tf: android.graphics.Typeface, center: Boolean, maxW: Float) {
        tp.typeface = tf; tp.textSize = sp(size); tp.color = color
        tp.setShadowLayer(context.dp(3f + 1.5f * look.veil), 0f, context.dp(1f), look.shadow)
        tp.textAlign = if (center) Paint.Align.CENTER else Paint.Align.LEFT
        val t = TextUtils.ellipsize(s, tp, maxW, TextUtils.TruncateAt.END).toString()
        c.drawText(t, x, baseline, tp)
    }

    private fun drawIcon(c: Canvas, cx: Float, cy: Float, size: Float) {
        val d = icon ?: return
        val h = size / 2
        d.setBounds((cx - h).toInt(), (cy - h).toInt(), (cx + h).toInt(), (cy + h).toInt())
        d.draw(c)
        if (badge) { fill.color = Badges.COLOR; c.drawCircle(cx + h * 0.78f, cy - h * 0.78f, context.dp(4.5f), fill) }
    }

    private fun drawContent(c: Canvas, m: Int) {
        val w = width.toFloat(); val h = height.toFloat()
        when (m) {
            SMALL -> drawIcon(c, w / 2, h / 2, min(w, h) * 0.58f)
            MEDIUM, CENTRE -> {
                val sz = if (m == CENTRE) context.dp(26f) else min(min(h * 0.46f, w * 0.29f), context.dp(40f))
                val pad = context.dp(if (m == MEDIUM && w < context.dp(120f)) 8f else 12f)
                if (m == CENTRE && icon == null) drawPlus(c, pad + sz / 2, h / 2, sz) else drawIcon(c, pad + sz / 2, h / 2, sz)
                val tx = pad + sz + context.dp(8f)
                var size = 13f
                tp.typeface = Fonts.sansMedium; tp.textSize = sp(size)
                val maxW = w - tx - pad * 0.6f
                // A long name gets a little smaller before it is cut off.
                val widest = label.split(' ').maxOf { tp.measureText(it) }
                if (widest > maxW) { size = maxOf(10.5f, size * 0.97f * maxW / widest); tp.textSize = sp(size) }
                val fm = tp.fontMetrics
                val lh = fm.descent - fm.ascent
                // wrap onto two lines at a word boundary instead of ellipsising ("Google Play")
                var l1 = label; var l2 = ""
                if (tp.measureText(label) > maxW && label.contains(' ')) {
                    val words = label.split(' ')
                    var cut = 1
                    while (cut < words.size - 1 && tp.measureText(words.subList(0, cut + 1).joinToString(" ")) <= maxW) cut++
                    l1 = words.subList(0, cut).joinToString(" "); l2 = words.subList(cut, words.size).joinToString(" ")
                }
                if (l2.isEmpty()) text(c, l1, tx, h / 2 - (fm.ascent + fm.descent) / 2, size, look.text, Fonts.sansMedium, false, maxW)
                else {
                    val b1 = h / 2 - lh / 2 - fm.ascent
                    text(c, l1, tx, b1, size, look.text, Fonts.sansMedium, false, maxW)
                    text(c, l2, tx, b1 + lh, size, look.text, Fonts.sansMedium, false, maxW)
                }
            }
            BIG -> if (folder) {
                drawMinis(c)
                if (badge) { fill.color = Badges.COLOR; c.drawCircle(w - context.dp(20f), context.dp(20f), context.dp(4.5f), fill) }
                text(c, label, w / 2, h * 0.94f, 13f, look.text, Fonts.sansMedium, true, w - context.dp(20f))
            } else if (minis.isNotEmpty()) {
                drawIcon(c, w / 2, h * 0.25f, min(w, h) * 0.32f)
                text(c, label, w / 2, h * 0.545f, 13f, look.text, Fonts.sansMedium, true, w - context.dp(24f))
                drawMinis(c)
            } else {
                val sz = min(w, h) * 0.42f
                drawIcon(c, w / 2, h * 0.36f, sz)
                text(c, label, w / 2, h * 0.70f, 14f, look.text, Fonts.sansMedium, true, w - context.dp(24f))
                if (usage.isNotEmpty()) text(c, usage, w / 2, h * 0.70f + sp(19f), 14f, look.sub, Fonts.dot(context), true, w - context.dp(24f))
            }
        }
    }

    private fun drawPlus(c: Canvas, cx: Float, cy: Float, size: Float) {
        fill.style = Paint.Style.STROKE
        fill.color = look.text
        fill.strokeWidth = context.dp(2.4f)
        fill.strokeCap = Paint.Cap.ROUND
        fill.setShadowLayer(context.dp(3f + 1.5f * look.veil), 0f, context.dp(1f), look.shadow)
        val r = size * 0.3f
        c.drawLine(cx - r, cy, cx + r, cy, fill)
        c.drawLine(cx, cy - r, cx, cy + r, fill)
        fill.clearShadowLayer()
        fill.style = Paint.Style.FILL
    }
}

/** What goes into the grid: a view that is [sx] columns by [sy] rows. */
class BentoEntry(val key: String, val view: View, val sx: Int, val sy: Int, val reserved: Boolean = false, val widget: Boolean = false,
    /** Its place when the user arranges the home screen: column and row, or -1 for the first free spot. */
    val col: Int = -1, val row: Int = -1)

/** A 6-column grid that packs tiles of different sizes and glides them into new places. */
class BentoView(ctx: Context) : ViewGroup(ctx) {
    companion object { const val COLS = 6 }

    private val gap = ctx.dp(6f)
    private class Slot(val e: BentoEntry) {
        val from = RectF(); val to = RectF(); val cur = RectF()
    }
    private var slots = ArrayList<Slot>()
    private var pending: List<BentoEntry>? = null
    /** True when every entry stays where the user put it; false packs them tightly by size. */
    var arranged = false
    /** Arranged only: this entry gets its place first, and the ones in its way move aside. */
    var first: String? = null
    /** How tall a cell can get, as a share of its width. */
    var tallest = 1.12f
    /** Shorter moves while something is being dragged. */
    var quick = false
    private var placed: Map<BentoEntry, FloatArray> = emptyMap()
    private var placedRows = 1
    private var animator: ValueAnimator? = null

    fun setEntries(list: List<BentoEntry>, animate: Boolean) {
        if (width == 0 || height == 0) { pending = list; syncChildren(list); return }
        // Nothing to move when the same views keep the same sizes in the same order.
        val same = pending == null && list.size == slots.size && list.indices.all { i ->
            val a = list[i]; val b = slots[i].e
            a.key == b.key && a.view === b.view && a.sx == b.sx && a.sy == b.sy && a.col == b.col && a.row == b.row
        }
        if (same && arranged == wasArranged) return
        apply(list, animate)
    }

    private fun syncChildren(list: List<BentoEntry>) {
        val keep = list.map { it.view }.toSet()
        for (i in childCount - 1 downTo 0) if (getChildAt(i) !in keep) removeViewAt(i)
        // A tile can come from another page.
        for (e in list) if (e.view.parent !== this) { (e.view.parent as? ViewGroup)?.removeView(e.view); addView(e.view) }
    }

    /**
     * First-fit packing with the centre tile reserved near the middle of the bigger tiles, so small tiles that join later
     * never move it. A short last row is centred. Returns each entry's (col, row); the column can be a fraction.
     */
    private fun pack(list: List<BentoEntry>): Pair<Map<BentoEntry, FloatArray>, Int> {
        val grid = ArrayList<BooleanArray>()
        fun row(r: Int): BooleanArray { while (grid.size <= r) grid.add(BooleanArray(COLS)); return grid[r] }
        fun fits(c: Int, r: Int, sx: Int, sy: Int): Boolean {
            if (c + sx > COLS) return false
            for (y in r until r + sy) for (x in c until c + sx) if (row(y)[x]) return false
            return true
        }
        fun mark(c: Int, r: Int, sx: Int, sy: Int) { for (y in r until r + sy) for (x in c until c + sx) row(y)[x] = true }
        val steady = list.filter { it.sx * it.sy > 1 }.sumOf { it.sx * it.sy }
        val rowsEst = maxOf(1, (steady + COLS - 1) / COLS)
        val out = LinkedHashMap<BentoEntry, FloatArray>()
        for (e in list.filter { it.reserved }) {
            val c = ((COLS - e.sx) / 2).coerceAtLeast(0)
            val r = ((rowsEst - e.sy) / 2).coerceAtLeast(0)
            mark(c, r, e.sx, e.sy); out[e] = floatArrayOf(c.toFloat(), r.toFloat())
        }
        val rest = list.filter { !it.reserved }
            .sortedWith(compareBy({ if (it.widget) 0 else 1 }, { -(it.sx * it.sy) }, { -it.sx }))
        for (e in rest) {
            var r = 0
            search@ while (true) {
                for (c in 0..(COLS - e.sx)) if (fits(c, r, e.sx, e.sy)) { mark(c, r, e.sx, e.sy); out[e] = floatArrayOf(c.toFloat(), r.toFloat()); break@search }
                r++
            }
        }
        while (grid.isNotEmpty() && grid.last().none { it }) grid.removeAt(grid.size - 1)
        val last = grid.size - 1
        if (last > 0) {
            val inLast = out.entries.filter { it.value[1].toInt() + it.key.sy - 1 == last }
            val used = inLast.sumOf { it.key.sx }
            if (used < COLS && inLast.all { it.key.sy == 1 }) {
                var x = (COLS - used) / 2f
                for (en in inLast.sortedBy { it.value[0] }) { en.value[0] = x; x += en.key.sx }
            }
        }
        return out to grid.size
    }

    private var wasArranged = false
    private val cellW get() = (width - gap * (COLS - 1)) / COLS
    /** How many rows fit without squeezing the tiles. */
    private val roomRows get() = ((height + gap) / (cellW * 0.98f + gap)).toInt().coerceAtLeast(3)
    /** The same with rows as low as they can get before text is cut off. */
    private val lowRows get() = ((height + gap) / (cellW * 0.78f + gap)).toInt().coerceAtLeast(3)
    private var rowH = 1f
    private var topY = 0f

    /** Every entry where the user put it. Anything in the way, or without a place yet, goes to the nearest free spot. */
    private fun arrange(list: List<BentoEntry>): Pair<Map<BentoEntry, FloatArray>, Int> {
        // When there is a little less room than before, for a taller search bar say, the rows get lower and everything stays in its place.
        val room = keepRows(roomRows, lowRows, list.maxOfOrNull { if (it.row < 0) 0 else it.row + it.sy } ?: 0)
        val taken = Array(60) { BooleanArray(COLS) }
        fun fits(c: Int, r: Int, sx: Int, sy: Int): Boolean {
            if (c < 0 || r < 0 || c + sx > COLS || r + sy > taken.size) return false
            for (y in r until r + sy) for (x in c until c + sx) if (taken[y][x]) return false
            return true
        }
        val out = LinkedHashMap<BentoEntry, FloatArray>()
        var rows = room
        for (e in list.sortedBy { if (it.key == first) 0 else if (it.row >= 0) 1 else 2 }) {
            val sx = e.sx.coerceAtMost(COLS)
            var best: IntArray? = null
            var limit = room
            while (best == null) {
                var far = Float.MAX_VALUE
                for (r in 0..(limit - e.sy).coerceAtLeast(0)) for (c in 0..COLS - sx) {
                    if (!fits(c, r, sx, e.sy)) continue
                    val d = if (e.row < 0) r * 10f + c else (r - e.row) * (r - e.row) * 1.3f + (c - e.col) * (c - e.col)
                    if (d < far) { far = d; best = intArrayOf(c, r) }
                }
                limit++
            }
            for (y in best[1] until best[1] + e.sy) for (x in best[0] until best[0] + sx) taken[y][x] = true
            out[e] = floatArrayOf(best[0].toFloat(), best[1].toFloat())
            rows = maxOf(rows, best[1] + e.sy)
        }
        return out to rows
    }

    /** Where everything is now, by key, as whole columns and rows: what gets saved when the user arranges things. */
    fun cells(): Map<String, IntArray> {
        val down = if (arranged) 0 else ((roomRows - placedRows) / 2).coerceAtLeast(0)
        return placed.entries.associate { (e, p) -> e.key to intArrayOf(Math.round(p[0]).coerceIn(0, COLS - e.sx.coerceAtMost(COLS)), p[1].toInt() + down) }
    }

    /** The cell for something of this size whose top left corner is at x, y. */
    fun cellAt(x: Float, y: Float, sx: Int, sy: Int): IntArray = intArrayOf(
        Math.round(x / (cellW + gap)).coerceIn(0, COLS - sx.coerceAtMost(COLS)),
        Math.round((y - topY) / (rowH + gap)).coerceIn(0, (maxOf(placedRows, roomRows) - sy).coerceAtLeast(0)))

    /** Where an entry is, or is heading, in this view's own pixels. */
    fun spotOf(key: String): RectF? = slots.firstOrNull { it.e.key == key }?.to

    /** How far apart columns and rows are, and how many rows there are to work with. */
    val pitchX get() = cellW + gap
    val pitchY get() = rowH + gap
    val rows get() = maxOf(placedRows, roomRows)

    /** True when something of this size fits without squeezing what is here too much. */
    fun hasRoom(sx: Int, sy: Int): Boolean {
        if (width == 0) return true
        // The rows may get a little lower for it, but not so low that text gets cut off.
        val low = lowRows
        if (!arranged) {
            // Small tiles always fit in.
            if (sx * sy <= 2) return true
            return pack(slots.map { it.e } + BentoEntry("new", this, sx, sy, widget = true)).second <= low
        }
        // Free rows at the top can move out of view, see apply.
        val rows = if (sx * sy <= 2) rows else maxOf(rows, low + (placed.values.minOfOrNull { it[1].toInt() } ?: 0))
        val used = Array(rows) { BooleanArray(COLS) }
        for ((e, p) in placed) for (y in 0 until e.sy) for (x in 0 until e.sx) used.getOrNull(p[1].toInt() + y)?.let { r -> if (p[0].toInt() + x < COLS) r[p[0].toInt() + x] = true }
        for (r in 0..rows - sy) for (c in 0..COLS - sx.coerceAtMost(COLS))
            if ((0 until sy).all { y -> (0 until sx.coerceAtMost(COLS)).all { x -> !used[r + y][c + x] } }) return true
        return false
    }

    /** The thing under a point, and how far that point is from its middle as a share of its size. */
    fun under(x: Float, y: Float): Pair<BentoEntry, Float>? = slots.firstOrNull { it.to.contains(x, y) }?.let { s ->
        s.e to kotlin.math.hypot((x - s.to.centerX()) / s.to.width(), (y - s.to.centerY()) / s.to.height()) }

    /** True when something other than [but] has one of these cells. */
    fun taken(c: Int, r: Int, sx: Int, sy: Int, but: String): Boolean = placed.any { (e, p) ->
        e.key != but && p[0] < c + sx && p[0] + e.sx > c && p[1] < r + sy && p[1] + e.sy > r }

    /** Size in pixels of something this many cells big. */
    fun sizeOf(sx: Int, sy: Int) = floatArrayOf(sx * cellW + (sx - 1) * gap, sy * rowH + (sy - 1) * gap)

    private fun apply(list: List<BentoEntry>, animate: Boolean) {
        pending = null
        wasArranged = arranged
        syncChildren(list)
        val (pos, rows) = if (arranged) arrange(list) else pack(list)
        placed = pos; placedRows = rows
        val h = height.toFloat()
        // When it gets tight, free rows at the top move out of view before any tile is squeezed. They stay in the layout.
        val lead = if (arranged) min(rows - roomRows, pos.values.minOfOrNull { it[1].toInt() } ?: 0).coerceAtLeast(0) else 0
        val shown = rows - lead
        rowH = min(cellW * tallest, (h - gap * (shown - 1)) / shown)
        val total = shown * rowH + (shown - 1) * gap
        val top = (h - total) / 2f - lead * (rowH + gap)
        topY = top
        val old = slots.associateBy { it.e.key }
        val next = ArrayList<Slot>()
        for (e in list) {
            val s = Slot(e)
            val p = pos[e] ?: continue
            s.to.set(
                p[0] * (cellW + gap), top + p[1] * (rowH + gap),
                p[0] * (cellW + gap) + e.sx * cellW + (e.sx - 1) * gap,
                top + p[1] * (rowH + gap) + e.sy * rowH + (e.sy - 1) * gap
            )
            val o = old[e.key]
            if (o != null && animate) s.from.set(o.cur) else s.from.set(s.to)
            s.cur.set(s.from)
            if (o == null && animate) e.view.alpha = 0f
            next.add(s)
        }
        animator?.cancel()
        slots = next
        if (!animate) {
            for (s in slots) { s.cur.set(s.to); s.e.view.alpha = 1f }
            requestLayout()
            return
        }
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (quick) 260 else 520
            interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
            addUpdateListener {
                val t = it.animatedValue as Float
                for (s in slots) {
                    s.cur.set(
                        s.from.left + (s.to.left - s.from.left) * t, s.from.top + (s.to.top - s.from.top) * t,
                        s.from.right + (s.to.right - s.from.right) * t, s.from.bottom + (s.to.bottom - s.from.bottom) * t
                    )
                    if (s.e.view.alpha < 1f) s.e.view.alpha = t
                }
                requestLayout()
            }
            start()
        }
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(wSpec), MeasureSpec.getSize(hSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (w > 0 && h > 0) {
            val p = pending
            val cur = slots.map { it.e }
            if (p != null) apply(p, false) else if (cur.isNotEmpty()) apply(cur, false)
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (s in slots) {
            val v = s.e.view
            if (v.parent !== this) continue
            val w = s.cur.width().toInt(); val h = s.cur.height().toInt()
            v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            v.layout(s.cur.left.toInt(), s.cur.top.toInt(), s.cur.left.toInt() + w, s.cur.top.toInt() + h)
        }
    }
}

/** How many rows to work with when [room] fit well, [low] fit at the least height and [used] are in use. */
fun keepRows(room: Int, low: Int, used: Int) = if (used in room + 1..low) used else room
