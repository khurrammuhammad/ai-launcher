package app.tiffin.launcher

import android.animation.TimeAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.text.TextPaint
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.animation.PathInterpolator
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** The drawer settings that change how shelves and cells are drawn. */
class DrawerStyle(ctx: Context, store: Store, val pal: Pal, /** The drawer has two halves: the shelves and all apps. */ split: Boolean = false, wide: Boolean = split) {
    val shelfCols = store.shelfCols
    val shelfRows = store.shelfRows
    /** Columns on a half-width shelf: as many as fit without making a tap target narrower than 48dp. */
    val halfCols = run {
        val inner = (ctx.resources.displayMetrics.widthPixels / (if (split) 2 else 1) - 2 * ctx.dpi(ShelfRow.SIDE) - ctx.dpi(ShelfRow.GAP)) / 2 - 2 * ctx.dp(ShelfView.HALF_PAD)
        (inner / ctx.dp(ShelfView.TAP)).toInt().coerceIn(1, shelfCols)
    }
    /** A small shelf only sits next to another one when it has no more apps than this, so all its icons show. */
    val halfRoom = min(halfCols * shelfRows, 7)
    val icons = store.iconSize
    val labels = store.drawerLabels
    val themed = store.themed
    val cols = if (wide && !split) store.drawerCols * 2 else store.drawerCols
    fun same(o: DrawerStyle) = shelfCols == o.shelfCols && shelfRows == o.shelfRows && halfCols == o.halfCols && icons == o.icons && labels == o.labels && themed == o.themed && cols == o.cols
}

/** Apps installed in the last three days. Reading the install time is slow, so it happens off the main thread. */
object Fresh {
    private const val DAYS = 3 * 24 * 60 * 60 * 1000L
    const val DOT = 0xFF8FC2FF.toInt()
    @Volatile private var keys: Set<String> = emptySet()
    fun load() {
        val since = System.currentTimeMillis() - DAYS
        val apps = AppRepo.apps
        val new = apps.filter { try { it.info.firstInstallTime > since } catch (_: Exception) { false } }.mapTo(HashSet()) { it.key }
        // On a phone that was just set up nearly everything is new, and a dot on every icon says nothing.
        keys = if (new.size > apps.size / 5) emptySet() else new
    }
    fun has(e: AppEntry) = e.key in keys
    fun signature() = keys.hashCode()
}

val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)

/**
 * Calls [step] with 0 to 1 over [ms], then [end]. Cancelling it skips [end].
 * Normal animators jump to their last frame when animations are switched off in Android's settings;
 * the drawer still has to open and unfold smoothly, so it keeps its own time.
 */
fun glide(ms: Long, end: () -> Unit = {}, step: (Float) -> Unit): TimeAnimator = TimeAnimator().apply {
    setTimeListener { a, total, _ ->
        val x = min(1f, total / ms.toFloat())
        step(x)
        if (x >= 1f) { a.cancel(); end() }
    }
    start()
}

private fun iconOf(v: View, e: AppEntry, style: DrawerStyle, done: (Bitmap) -> Unit): Bitmap? {
    IconCache.bitmap(e, style.themed)?.let { return it }
    IconCache.loadAsync(v.context, e, style.pal, style.themed) { d -> (d as? BitmapDrawable)?.bitmap?.let(done) }
    return null
}

/** One frosted glass shelf. Drawn as a single view so opening, closing and scrolling stay cheap. */
class ShelfView(ctx: Context, private val look: Look, private val cb: Callbacks) : View(ctx) {
    interface Callbacks {
        fun onShelfApp(e: AppEntry, v: View, at: Rect)
        fun onShelfAppLong(e: AppEntry, v: View, at: Rect)
        fun onShelfName(ui: ShelfUi, v: ShelfView)
        fun onShelfNameLong(ui: ShelfUi, v: View, at: Rect)
    }

    private class Cell(val e: AppEntry, val fresh: Boolean) { var label = ""; var bmp: Bitmap? = null }

    var ui: ShelfUi? = null
        private set
    private var style: DrawerStyle? = null
    private var wide = true
    private var cells: List<Cell> = emptyList()
    private var t = 0f
    private var grow: TimeAnimator? = null

    private val painter = GlassPainter(look, false, ctx.dp(1f))
    private val path = Path()
    private val box = RectF()
    private val dst = RectF()
    private val radius = ctx.dp(24f)
    private val head = ctx.dp(TAP)
    private val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = look.text; typeface = Fonts.sansMedium }
    private val countPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(look.text, 0x99); typeface = Fonts.dot(ctx); textSize = sp(12f) }
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = look.sub; textAlign = Paint.Align.CENTER; typeface = Fonts.sans }
    private val hintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(look.text, 0x99); textSize = sp(12f); typeface = Fonts.sans }
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Fresh.DOT }
    private val chevron = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = withAlpha(look.text, 0xB0); style = Paint.Style.STROKE; strokeWidth = ctx.dp(1.8f)
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val chevronPath = Path()
    private val pressFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x14FFFFFF }

    private var pad = 0f
    private var cellW = 0f
    private var cellH = 0f
    private var iconPx = 0f
    private var name = ""
    private var laidFor = -1

    private val cols get() = style?.let { if (wide) it.shelfCols else it.halfCols } ?: 4
    private val limit get() = cols * (style?.shelfRows ?: 2)
    private val canOpen get() = cells.size > limit
    val isOpen get() = target == 1f
    private var target = 0f

    private fun sp(v: Float) = v * resources.displayMetrics.density * min(1.15f, resources.configuration.fontScale)

    init { isFocusable = true }

    fun bind(ui: ShelfUi, wide: Boolean, open: Boolean, style: DrawerStyle) {
        val sameApps = this.ui?.apps === ui.apps && this.style === style
        grow?.cancel(); grow = null
        this.ui = ui; this.style = style
        if (!sameApps || this.wide != wide) laidFor = -1
        this.wide = wide
        if (!sameApps) {
            val old = cells.associateBy { it.e }
            cells = ui.apps.map { e -> Cell(e, Fresh.has(e)).apply { bmp = IconCache.bitmap(e, style.themed) ?: old[e]?.bmp } }
        }
        target = if (open && canOpen) 1f else 0f
        t = target
        alpha = if (ui.faded) 0.6f else 1f
        pressed = NONE
        a11y.invalidateRoot()
        requestLayout()
        invalidate()
    }

    /** Opens or closes the shelf in place. */
    fun animateOpen(open: Boolean, done: () -> Unit = {}) {
        val to = if (open && canOpen) 1f else 0f
        if (to == target && grow == null) { done(); return }
        target = to
        grow?.cancel()
        val rows = max(1, rows(cells.size) - rows(limit))
        val from = t
        grow = glide(220L + 22L * min(rows, 7), { grow = null; a11y.invalidateRoot(); done() }) { x ->
            t = from + (to - from) * EASE.getInterpolation(x)
            requestLayout()
            invalidate()
        }
    }

    private fun rows(n: Int) = (n + cols - 1) / cols

    private fun heightOf(rows: Int) = head + max(1, rows) * cellH + context.dp(6f)

    private fun prepare(w: Int) {
        val st = style ?: return
        if (laidFor == w) return
        laidFor = w
        pad = context.dp(if (wide) 10f else HALF_PAD)
        cellW = (w - 2 * pad) / cols
        // More columns: smaller icons and labels. Small, medium and large keep their steps at every count.
        val sizes = when {
            !wide -> floatArrayOf(32f, 37f, 42f)
            cols >= 6 -> floatArrayOf(36f, 41f, 46f)
            cols == 5 -> floatArrayOf(40f, 45f, 50f)
            else -> floatArrayOf(44f, 50f, 56f)
        }
        iconPx = min(context.dp(sizes[st.icons]), cellW - context.dp(6f))
        labelPaint.textSize = sp(when { !wide -> 9.5f; cols >= 6 -> 10f; cols == 5 -> 10.5f; else -> 11f })
        val labelH = if (st.labels) labelPaint.textSize * 1.25f + context.dp(if (wide) 5f else 4f) else 0f
        cellH = max(context.dp(TAP), iconPx + labelH + context.dp(if (wide) 12f else 10f))
        val room = cellW - context.dp(if (wide && cols == 4) 5f else 4f)
        for (c in cells) c.label = if (st.labels) TextUtils.ellipsize(c.e.label, labelPaint, room, TextUtils.TruncateAt.END).toString() else ""
        namePaint.textSize = sp(if (wide) 16f else 14.5f)
        val count = countPaint.measureText(cells.size.toString())
        val left = w - context.dp(if (wide) 16f else 13f) * 2 - count - context.dp(if (canOpen) 32f else 8f)
        name = TextUtils.ellipsize(ui?.shelf?.name ?: "", namePaint, left, TextUtils.TruncateAt.END).toString()
    }

    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws)
        prepare(w)
        val a = heightOf(rows(min(cells.size, limit)))
        val b = heightOf(rows(cells.size))
        setMeasuredDimension(w, (a + (b - a) * t).roundToInt())
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        box.set(1f, 1f, w - 1f, h - 1f)
        path.reset()
        path.addRoundRect(box, radius, radius, Path.Direction.CW)
    }

    override fun onDraw(c: Canvas) {
        val st = style ?: return
        painter.draw(c, path, width.toFloat(), height.toFloat())
        val x0 = context.dp(if (wide) 16f else 13f)
        val mid = head / 2f + context.dp(1f)
        if (pressed == HEAD && pressT > 0f) {
            pressFill.alpha = (0x22 * pressT).toInt()
            c.save(); c.clipRect(0f, 0f, width.toFloat(), head); c.drawPath(path, pressFill); c.restore()
        }
        val base = mid - (namePaint.ascent() + namePaint.descent()) / 2f
        c.drawText(name, x0, base, namePaint)
        c.drawText(cells.size.toString(), x0 + namePaint.measureText(name) + context.dp(7f), base, countPaint)
        if (canOpen) {
            val s = context.dp(4.5f)
            val cx = width - x0 - s
            c.save()
            c.rotate(180f * t, cx, mid)
            chevronPath.reset()
            chevronPath.moveTo(cx - s, mid - s / 2); chevronPath.lineTo(cx, mid + s / 2); chevronPath.lineTo(cx + s, mid - s / 2)
            c.drawPath(chevronPath, chevron)
            c.restore()
        }
        if (cells.isEmpty()) {
            val s = TextUtils.ellipsize(if (wide) "Long-press an app, then Move to shelf" else "Empty. Move apps here", hintPaint, width - 2 * x0, TextUtils.TruncateAt.END)
            c.drawText(s, 0, s.length, x0, head + cellH / 2.4f, hintPaint)
            return
        }
        val moving = t > 0f && t < 1f
        if (moving) { c.save(); c.clipRect(0f, 0f, width.toFloat(), height - context.dp(3f)) }
        val shown = if (t == 0f) min(cells.size, limit) else cells.size
        for (i in 0 until shown) {
            val cell = cells[i]
            val cx = pad + cellW * (i % cols + 0.5f)
            val top = head + (i / cols) * cellH
            if (top > height) break
            val a = if (i >= limit) t else 1f
            val s = if (pressed == i) 1f - 0.1f * pressT else 1f
            val half = iconPx / 2f * s
            val cy = top + iconPx / 2f
            val b = cell.bmp ?: iconOf(this, cell.e, st) { cell.bmp = it; invalidate() }.also { cell.bmp = it }
            icon.alpha = (255 * a).toInt()
            if (b != null) { dst.set(cx - half, cy - half, cx + half, cy + half); c.drawBitmap(b, null, dst, icon) }
            val waiting = Badges.has(cell.e)
            if (waiting || cell.fresh) { dot.color = if (waiting) Badges.COLOR else Fresh.DOT; dot.alpha = icon.alpha; c.drawCircle(cx + iconPx * 0.42f, cy - iconPx * 0.42f, context.dp(if (wide) 4f else 3f), dot) }
            if (st.labels) {
                labelPaint.alpha = (0xE0 * a).toInt()
                c.drawText(cell.label, cx, top + iconPx + context.dp(if (wide) 5f else 4f) - labelPaint.ascent(), labelPaint)
            }
        }
        if (moving) c.restore()
    }

    // ---- touch

    private var pressed = NONE
    private var pressT = 0f
    private var pressAnim: TimeAnimator? = null
    private var held = false
    private val hold = Runnable {
        held = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val p = pressed
        press(false)
        activate(p, true)
    }

    private fun press(on: Boolean) {
        pressAnim?.cancel()
        val from = pressT
        val to = if (on) 1f else 0f
        pressAnim = glide(if (on) 90L else 170L) { x -> pressT = from + (to - from) * x; invalidate() }
    }

    private fun hit(x: Float, y: Float): Int {
        if (y < head) return HEAD
        if (cells.isEmpty() || cellW <= 0f || cellH <= 0f) return NONE
        val col = ((x - pad) / cellW).toInt()
        val row = ((y - head) / cellH).toInt()
        if (x < pad || col !in 0 until cols) return NONE
        val i = row * cols + col
        return if (i < (if (target == 0f) min(cells.size, limit) else cells.size)) i else NONE
    }

    private fun rectOf(i: Int): Rect {
        if (i == HEAD) return Rect(0, 0, width, head.toInt())
        val cx = pad + cellW * (i % cols + 0.5f)
        val top = head + (i / cols) * cellH
        return Rect((cx - iconPx / 2).toInt(), top.toInt(), (cx + iconPx / 2).toInt(), (top + iconPx).toInt())
    }

    /** The whole area that answers a tap. */
    private fun tapArea(i: Int): Rect {
        if (i == HEAD) return rectOf(HEAD)
        val l = pad + cellW * (i % cols)
        val top = head + (i / cols) * cellH
        return Rect(l.toInt(), top.toInt(), (l + cellW).toInt(), (top + cellH).toInt())
    }

    private fun activate(i: Int, long: Boolean) {
        val u = ui ?: return
        when {
            i == HEAD -> if (long) cb.onShelfNameLong(u, this, rectOf(HEAD)) else cb.onShelfName(u, this)
            i in cells.indices -> if (long) cb.onShelfAppLong(cells[i].e, this, rectOf(i)) else cb.onShelfApp(cells[i].e, this, rectOf(i))
        }
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = hit(ev.x, ev.y)
                held = false
                if (pressed == NONE) return false
                press(true)
                postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> if (!held && pressed != NONE && hit(ev.x, ev.y) != pressed) { removeCallbacks(hold); press(false); held = true }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(hold)
                if (!held) { press(false); playSoundEffect(android.view.SoundEffectConstants.CLICK); activate(pressed, false) }
            }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(hold); if (!held) press(false) }
        }
        return true
    }

    // ---- TalkBack and other tools see the name and every app as separate buttons

    private val a11y = object : ExploreByTouchHelper(this) {
        override fun getVirtualViewAt(x: Float, y: Float): Int = when (val h = hit(x, y)) { NONE -> INVALID_ID; HEAD -> 0; else -> h + 1 }
        override fun getVisibleVirtualViews(ids: MutableList<Int>) {
            ids.add(0)
            for (i in 0 until (if (target == 0f) min(cells.size, limit) else cells.size)) ids.add(i + 1)
        }
        override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
            val i = if (id == 0) HEAD else id - 1
            node.className = "android.widget.Button"
            node.contentDescription = if (i == HEAD) "${ui?.shelf?.name}, ${cells.size} apps" + (if (!canOpen) "" else if (target == 1f) ", open" else ", closed")
            else cells.getOrNull(i)?.e?.label ?: ""
            node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
            node.addAction(AccessibilityNodeInfoCompat.ACTION_LONG_CLICK)
            node.isClickable = true; node.isLongClickable = true
            @Suppress("DEPRECATION") node.setBoundsInParent(tapArea(i).apply { if (isEmpty) set(0, 0, 1, 1) })
        }
        override fun onPerformActionForVirtualView(id: Int, action: Int, args: Bundle?): Boolean {
            val i = if (id == 0) HEAD else id - 1
            when (action) {
                AccessibilityNodeInfoCompat.ACTION_CLICK -> activate(i, false)
                AccessibilityNodeInfoCompat.ACTION_LONG_CLICK -> activate(i, true)
                else -> return false
            }
            return true
        }
    }

    init { ViewCompat.setAccessibilityDelegate(this, a11y) }

    override fun dispatchHoverEvent(e: MotionEvent) = a11y.dispatchHoverEvent(e) || super.dispatchHoverEvent(e)
    override fun dispatchKeyEvent(e: KeyEvent) = a11y.dispatchKeyEvent(e) || super.dispatchKeyEvent(e)

    companion object {
        private const val NONE = -2
        private const val HEAD = -1
        /** The smallest comfortable tap target, in dp. */
        const val TAP = 48f
        const val HALF_PAD = 7f
    }
}

/** One full-width shelf, or two small ones side by side. */
class ShelfRow(ctx: Context, look: Look, cb: ShelfView.Callbacks) : ViewGroup(ctx) {
    val left = ShelfView(ctx, look, cb)
    val right = ShelfView(ctx, look, cb)
    private val gap = ctx.dpi(GAP)

    init { addView(left); addView(right); clipChildren = false }

    fun bind(a: ShelfUi, b: ShelfUi?, open: Set<String>, style: DrawerStyle) {
        left.bind(a, b == null, a.id in open, style)
        right.visibility = if (b == null) GONE else VISIBLE
        if (b != null) right.bind(b, false, b.id in open, style)
    }

    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws)
        val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        if (right.visibility == GONE) {
            left.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), any)
            setMeasuredDimension(w, left.measuredHeight)
        } else {
            val half = MeasureSpec.makeMeasureSpec((w - gap) / 2, MeasureSpec.EXACTLY)
            left.measure(half, any); right.measure(half, any)
            setMeasuredDimension(w, max(left.measuredHeight, right.measuredHeight))
        }
    }

    override fun onLayout(ch: Boolean, l: Int, t: Int, r: Int, b: Int) {
        left.layout(0, 0, left.measuredWidth, left.measuredHeight)
        if (right.visibility != GONE) right.layout(r - l - right.measuredWidth, 0, r - l, right.measuredHeight)
    }

    companion object {
        /** Space at the sides of the shelves and between two small ones, in dp. */
        const val SIDE = 14
        const val GAP = 10
    }
}

/** An icon with its label in the All apps grid. */
class AppCell(ctx: Context, look: Look) : View(ctx) {
    var entry: AppEntry? = null
        private set
    private var style: DrawerStyle? = null
    private var bmp: Bitmap? = null
    private var label = ""
    private var fresh = false
    private var iconPx = 0f
    private var laidFor = -1
    private val dst = RectF()
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Fresh.DOT }
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = look.sub; textAlign = Paint.Align.CENTER; typeface = Fonts.sans }

    init { isClickable = true; isLongClickable = true; isFocusable = true }

    fun bind(e: AppEntry, st: DrawerStyle) {
        if (entry !== e || style !== st) laidFor = -1
        entry = e; style = st
        fresh = Fresh.has(e)
        contentDescription = e.label
        bmp = iconOf(this, e, st) { if (entry === e) { bmp = it; invalidate() } }
        requestLayout(); invalidate()
    }

    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws)
        val st = style
        if (st != null && laidFor != w) {
            laidFor = w
            val want = context.dp(floatArrayOf(44f, 50f, 56f)[st.icons])
            iconPx = min(want, w - context.dp(8f))
            paint.textSize = (if (st.cols >= 6) 10f else 11.5f) * resources.displayMetrics.density * min(1.15f, resources.configuration.fontScale)
            label = if (st.labels) TextUtils.ellipsize(entry?.label ?: "", paint, w - context.dp(3f), TextUtils.TruncateAt.END).toString() else ""
        }
        val text = if (st?.labels == true) paint.textSize * 1.25f + context.dp(6f) else 0f
        setMeasuredDimension(w, (iconPx + text + context.dp(18f)).roundToInt())
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = context.dp(6f) + iconPx / 2f
        val half = iconPx / 2f
        bmp?.let { dst.set(cx - half, cy - half, cx + half, cy + half); c.drawBitmap(it, null, dst, icon) }
        val waiting = entry?.let { Badges.has(it) } == true
        if (waiting || fresh) { dot.color = if (waiting) Badges.COLOR else Fresh.DOT; c.drawCircle(cx + iconPx * 0.42f, cy - iconPx * 0.42f, context.dp(4f), dot) }
        if (label.isNotEmpty()) c.drawText(label, cx, cy + half + context.dp(6f) - paint.ascent(), paint)
    }

    fun iconRect() = Rect((width / 2f - iconPx / 2).toInt(), context.dpi(6), (width / 2f + iconPx / 2).toInt(), (context.dp(6f) + iconPx).toInt())

    override fun setPressed(p: Boolean) { if (p != isPressed) pressShrink(p); super.setPressed(p) }
}

/** A to Z down the lower part of the right edge, bent towards the thumb. Letters near the finger grow and slide out from under it. */
class AlphaStrip(ctx: Context, private val look: Look) : View(ctx) {
    var onLetter: (Char) -> Unit = {}
    var onDrag: (Boolean) -> Unit = {}
    var has: Set<Char> = emptySet()
        set(v) { field = v; invalidate() }
    var current: Char = ' '
        set(v) { if (field != v) { field = v; if (!dragging) invalidate() } }

    private val letters = LETTERS
    private var dragging = false
    private var f = 0f
    private var press = 0f
    private var anim: TimeAnimator? = null
    private var last = ' '
    private var y0 = 0f
    private var step = 0f
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Fonts.sansMedium }
    private val bubble = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF2E9F1FF.toInt() }
    private val base = ctx.dp(11.5f)

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val bottom = h - paddingBottom - context.dp(18f)
        val span = min((h - paddingBottom) * 0.72f, context.dp(17.5f) * (letters.length - 1))
        y0 = bottom - span
        step = span / (letters.length - 1)
        systemGestureExclusionRects = listOf(Rect(w - context.dpi(40), (y0 - step).toInt(), w, bottom.toInt()))
    }

    private fun xAt(i: Int) = width - context.dp(13f) - context.dp(13f) * sin(Math.PI * i / (letters.length - 1)).toFloat()

    override fun onDraw(c: Canvas) {
        if (step <= 0f) return
        for (i in letters.indices) {
            val d = i - f
            val near = press * exp(-d * d / 5f)
            val ch = letters[i]
            paint.textSize = base * (1f + 1.25f * near)
            paint.color = when {
                near > 0.75f || (ch == current && !dragging) -> 0xFFBFDCFF.toInt()
                ch in has -> withAlpha(look.text, 0xD0)
                else -> withAlpha(look.text, 0x50)
            }
            c.drawText(letters, i, i + 1, xAt(i) - context.dp(34f) * near, y0 + i * step - (paint.ascent() + paint.descent()) / 2f, paint)
        }
        if (press > 0f) {
            val i = f.roundToInt().coerceIn(letters.indices)
            val r = context.dp(33f) * (0.6f + 0.4f * press)
            val cx = xAt(i) - context.dp(104f)
            val cy = (y0 + f * step).coerceIn(r, height - r)
            bubble.alpha = (0xF2 * press).toInt()
            c.drawCircle(cx, cy, r, bubble)
            paint.textSize = context.dp(34f) * (0.6f + 0.4f * press)
            paint.color = withAlpha(0xFF10233F.toInt(), (255 * press).toInt())
            c.drawText(letters, i, i + 1, cx, cy - (paint.ascent() + paint.descent()) / 2f, paint)
        }
    }

    private fun show(on: Boolean) {
        dragging = on
        onDrag(on)
        anim?.cancel()
        val from = press
        val to = if (on) 1f else 0f
        anim = glide(if (on) 130L else 200L) { x -> press = from + (to - from) * EASE.getInterpolation(x); invalidate() }
    }

    private fun move(y: Float) {
        f = ((y - y0) / step).coerceIn(0f, letters.length - 1f)
        val ch = letters[f.roundToInt()]
        if (ch != last) { last = ch; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); onLetter(ch) }
        invalidate()
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (ev.x < width - context.dp(40f) || ev.y < y0 - step || ev.y > y0 + step * letters.length) return false
                parent.requestDisallowInterceptTouchEvent(true)
                last = ' '
                f = ((ev.y - y0) / step).coerceIn(0f, letters.length - 1f)
                show(true)
                move(ev.y)
            }
            MotionEvent.ACTION_MOVE -> if (dragging) move(ev.y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) show(false)
        }
        return true
    }

    override fun onInitializeAccessibilityEvent(e: AccessibilityEvent) { super.onInitializeAccessibilityEvent(e); e.className = "android.widget.SeekBar" }

    companion object {
        const val LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ#"
        fun of(label: String): Char {
            val c = Search.fold(label).firstOrNull()?.uppercaseChar() ?: '#'
            return if (c in 'A'..'Z') c else '#'
        }
        /** The letter itself, or the closest one that has apps. */
        fun closest(c: Char, has: Set<Char>): Char? {
            val i = LETTERS.indexOf(c)
            return LETTERS.indices.filter { LETTERS[it] in has }.minByOrNull { abs(it - i) * 2 + (if (it < i) 1 else 0) }?.let { LETTERS[it] }
        }
    }
}
