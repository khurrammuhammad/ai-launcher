package app.tiffin.launcher

import android.animation.TimeAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.RectF
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/** A picture of a view as it looks now. It goes through the graphics chip, because widgets can hold images that only that can draw. */
fun pictureOf(v: View, scale: Float = 1f): Bitmap? {
    val w = (v.width * scale).toInt(); val h = (v.height * scale).toInt()
    if (w <= 0 || h <= 0) return null
    return try {
        val p = Picture()
        val c = p.beginRecording(w, h)
        c.scale(scale, scale)
        v.draw(c)
        p.endRecording()
        Bitmap.createBitmap(p)
    } catch (_: Exception) { null }
}

/** The home pages, side by side. Only the ones on screen are drawn. */
class HomePager(ctx: Context) : FrameLayout(ctx) {
    /** Where the view is: 1.5 is halfway between the second and the third page. */
    var pos = 0f
        private set
    /** The page the user is on, or on the way to. */
    var page = 0
        private set
    var onMove: (Float) -> Unit = {}
    private var anim: TimeAnimator? = null

    /** How many pages are next to each other: two on an unfolded phone. Then [pos] and [page] count pairs of them. */
    var across = 1
        set(v) { if (field != v) { field = v; anim?.cancel(); anim = null; pos = 0f; page = 0; requestLayout() } }
    /** How far the phone is open: under 1 the two pages lean towards the crease like those of a book. */
    var open = 1f
        set(v) { if (field != v) { field = v; if (across == 2) set(pos) } }
    val stops get() = if (across == 1) childCount else maxOf(1, (childCount + 1) / 2)

    init { clipChildren = false }

    /** The first child on screen at a stop. The last stop never shows an empty half. */
    fun firstAt(stop: Int) = if (across == 1) stop else minOf(stop * 2, childCount - 2).coerceAtLeast(0)
    /** Where a child is once the pages rest, from the left of this view. */
    fun restX(child: Int) = (child - firstAt(page)) * width / across
    fun stopOf(child: Int) = (0 until stops).firstOrNull { child - firstAt(it) in 0 until across } ?: 0

    private fun offset(v: Float): Float {
        if (across == 1) return v
        val end = stops - 1
        if (v <= 0f) return v * 2
        if (v >= end) return firstAt(end) + (v - end) * 2
        val i = v.toInt()
        return firstAt(i) + (firstAt(i + 1) - firstAt(i)) * (v - i)
    }

    private fun set(v: Float) {
        pos = v
        val o = offset(v)
        val one = width / across.toFloat()
        for (i in 0 until childCount) getChildAt(i).let { c ->
            val x = i - o
            c.translationX = x * one
            val lean = if (across == 2) 1f - open else 0f
            if (lean > 0f || c.rotationY != 0f) {
                val left = x < 0.5f
                c.pivotX = if (left) one else 0f; c.pivotY = height / 2f
                c.cameraDistance = 24000f * resources.displayMetrics.density / 3f
                c.rotationY = (if (left) 1 else -1) * 46f * lean
                c.alpha = 1f - 0.75f * lean
            }
            val vis = if (x > -0.999f && x < across - 0.001f) VISIBLE else INVISIBLE
            if (c.visibility != vis) c.visibility = vis
        }
        onMove(v)
    }

    override fun measureChildWithMargins(c: View, w: Int, uw: Int, h: Int, uh: Int) =
        super.measureChildWithMargins(c, if (across == 1) w else MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(w) / across, MeasureSpec.EXACTLY), uw, h, uh)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(changed, l, t, r, b); if (anim == null) set(pos) }

    fun drag(from: Int, dx: Float) {
        anim?.cancel(); anim = null
        // The last pair can be only one page further on.
        val step = if (across == 1) 1f else (abs(firstAt((from + if (dx < 0) 1 else -1).coerceIn(0, stops - 1)) - firstAt(from)) / 2f).let { if (it == 0f) 1f else it }
        val x = from - dx / (maxOf(1, width) * step)
        // Past the ends it only gives a little.
        val end = stops - 1f
        set(if (x < 0) x * 0.25f else if (x > end) end + (x - end) * 0.25f else x)
    }

    fun release(from: Int, vx: Float) {
        val fast = context.dp(300f)
        val to = if (vx < -fast) from + 1 else if (vx > fast) from - 1 else pos.roundToInt()
        goTo(to.coerceIn(from - 1, from + 1), true, vx)
    }

    fun goTo(to: Int, animate: Boolean, vx: Float = 0f) {
        anim?.cancel(); anim = null
        val end = to.coerceIn(0, maxOf(0, stops - 1))
        page = end
        if (!animate || width == 0) { set(end.toFloat()); return }
        val a = (pos - end).toDouble()
        val w = 17.0
        val b = (-vx / width).toDouble().coerceIn(-9.0, 9.0) + w * a
        val an = TimeAnimator()
        an.setTimeListener { _, total, _ ->
            if (anim !== an) return@setTimeListener
            val t = total / 1000.0
            val x = (a + b * t) * exp(-w * t)
            if (t > 0.9 || (abs(x) < 0.001 && t > 0.05)) { anim = null; an.cancel(); set(end.toFloat()) } else set((end + x).toFloat())
        }
        anim = an
        an.start()
    }
}

/** One small dot for each home page. */
class PageDots(ctx: Context) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var look: Look = Look(false)
        set(v) { field = v; invalidate() }
    var count = 1
        set(v) { if (field != v) { field = v; visibility = if (v > 1) VISIBLE else GONE; invalidate() } }
    var pos = 0f
        set(v) { if (field != v) { field = v; if (count > 1) invalidate() } }

    init { visibility = GONE; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onDraw(c: Canvas) {
        val r = context.dp(3f); val step = context.dp(14f)
        val x0 = width / 2f - (count - 1) * step / 2
        for (i in 0 until count) {
            val near = (1f - abs(i - pos)).coerceIn(0f, 1f)
            paint.color = withAlpha(look.text, (0x55 + (0xFF - 0x55) * near).toInt())
            val long = context.dp(4f) * near
            c.drawRoundRect(x0 + i * step - r - long, height / 2f - r, x0 + i * step + r + long, height / 2f + r, r, r, paint)
        }
    }
}

/**
 * The outline around a held tile or widget. Its [sides] can be pulled; everything else falls through to what is under it.
 * With [follows] a pulled side goes along with the finger, or else the outline waits for [show].
 */
class ResizeFrame(ctx: Context, private val look: Look, private val moved: (side: Int, dx: Float, dy: Float) -> Unit, private val began: () -> Unit, private val ended: () -> Unit,
    private val sides: Set<Int> = setOf(0, 1, 2, 3), private val follows: Boolean = true) : View(ctx) {
    companion object { const val LEFT = 0; const val TOP = 1; const val RIGHT = 2; const val BOTTOM = 3 }
    val box = RectF()
    private val live = RectF()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ctx.dp(2f); color = ACCENT }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ctx.dp(2f); color = 0xFF0D1B30.toInt() }
    private var side = -1
    private var x0 = 0f
    private var y0 = 0f
    private var glide: android.animation.ValueAnimator? = null

    /** Settles around the place the tile got. */
    fun fit(r: RectF, animate: Boolean) {
        glide?.cancel()
        box.set(r)
        if (!animate) { show(r); return }
        val from = RectF(live)
        glide = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180
            addUpdateListener { val t = it.animatedValue as Float
                live.set(from.left + (r.left - from.left) * t, from.top + (r.top - from.top) * t, from.right + (r.right - from.right) * t, from.bottom + (r.bottom - from.bottom) * t); invalidate() }
            start()
        }
    }

    fun show(r: RectF) { live.set(r); keepBack(); invalidate() }

    /** Near the edge of the screen, a pull at a side is not the phone's Back. */
    private fun keepBack() {
        val reach = context.dpi(26)
        systemGestureExclusionRects = spots().withIndex().filter { it.index in sides && (it.index == LEFT || it.index == RIGHT) }
            .map { (_, p) -> android.graphics.Rect(p.first.toInt() - reach, p.second.toInt() - reach, p.first.toInt() + reach, p.second.toInt() + reach) }
    }

    private fun spots() = listOf(live.left to live.centerY(), live.centerX() to live.top, live.right to live.centerY(), live.centerX() to live.bottom)

    override fun onDraw(c: Canvas) {
        c.drawRoundRect(live, context.dp(22f), context.dp(22f), line)
        for ((i, p) in spots().withIndex()) if (i in sides) { val (x, y) = p; c.drawCircle(x, y, context.dp(7f), knob); c.drawCircle(x, y, context.dp(7f), rim) }
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val near = spots().withIndex().filter { it.index in sides }.minBy { (_, p) -> abs(p.first - ev.x) + abs(p.second - ev.y) }
                val reach = context.dp(26f)
                if (abs(near.value.first - ev.x) > reach || abs(near.value.second - ev.y) > reach) return false
                side = near.index; x0 = ev.x; y0 = ev.y
                glide?.cancel()
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                began()
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - x0; val dy = ev.y - y0; val min = context.dp(30f)
                if (follows) live.set(box)
                if (follows) when (side) {
                    LEFT -> live.left = minOf(box.left + dx, box.right - min)
                    TOP -> live.top = minOf(box.top + dy, box.bottom - min)
                    RIGHT -> live.right = maxOf(box.right + dx, box.left + min)
                    BOTTOM -> live.bottom = maxOf(box.bottom + dy, box.top + min)
                }
                invalidate()
                moved(side, dx, dy)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { side = -1; ended() }
        }
        return true
    }
}

/** All home pages at a glance, after pinching: add, remove, reorder, and the way to everything else that can be changed. */
class PagesView(private val act: HomeActivity, private val shots: MutableList<Bitmap?>, private val now: Int, private val host: Host) : FrameLayout(act) {
    interface Host {
        fun openPage(i: Int)
        fun addPage()
        fun movePage(from: Int, to: Int)
        fun removePage(i: Int, done: () -> Unit)
        fun tools(): List<Triple<String, String, (() -> Unit)?>>
        fun leavePages()
    }

    private val look = Look(false)
    private val order = shots.indices.toMutableList()
    private val list = RecyclerView(act).apply {
        layoutManager = LinearLayoutManager(act, RecyclerView.HORIZONTAL, false)
        overScrollMode = OVER_SCROLL_NEVER; clipToPadding = false
    }
    private var cardW = 0
    private var cardH = 0

    init {
        setBackgroundColor(0xD60B0E15.toInt())
        isClickable = true
        setOnClickListener { host.leavePages() }
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(act, "Home pages", 22f, look.text, true).apply { gravity = Gravity.CENTER; isAccessibilityHeading = true }, LinearLayout.LayoutParams(-1, act.dpi(56)))
        col.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        col.addView(text(act, "Hold a page to move it. The first one has the clock and stays first.", 13f, look.sub).apply { gravity = Gravity.CENTER; setPadding(act.dpi(24), act.dpi(10), act.dpi(24), act.dpi(14)) }, LinearLayout.LayoutParams(-1, -2))
        val bar = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setPadding(act.dpi(10), 0, act.dpi(10), 0) }
        for ((glyph, name, go) in host.tools()) bar.addView(LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            background = ripple(look.press, null, rect(-1, act.dp(18f)))
            contentDescription = name
            addView(ImageView(act).apply { setImageDrawable(Glyph(glyph, look.text)); background = rect(0x1FFFFFFF, act.dp(24f)); setPadding(act.dpi(12), act.dpi(12), act.dpi(12), act.dpi(12)) }, LinearLayout.LayoutParams(act.dpi(48), act.dpi(48)))
            addView(text(act, name, 12.5f, look.text).apply { gravity = Gravity.CENTER; setPadding(0, act.dpi(7), 0, 0); maxLines = 1 })
            if (go == null) { alpha = 0.38f; isEnabled = false } else setOnClickListener { go() }
        }, LinearLayout.LayoutParams(0, act.dpi(92), 1f))
        col.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = act.dpi(10) })
        addView(col, LayoutParams(-1, -1))
        list.adapter = Cards()
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0) {
            private var from = -1
            override fun getMovementFlags(r: RecyclerView, h: RecyclerView.ViewHolder) =
                if (h.bindingAdapterPosition in 1 until order.size) makeMovementFlags(ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0) else 0
            override fun onMove(r: RecyclerView, a: RecyclerView.ViewHolder, b: RecyclerView.ViewHolder): Boolean {
                val i = a.bindingAdapterPosition; val j = b.bindingAdapterPosition
                if (i !in 1 until order.size || j !in 1 until order.size) return false
                if (from < 0) from = i
                shots.add(j, shots.removeAt(i))
                list.adapter!!.notifyItemMoved(i, j)
                a.itemView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                return true
            }
            override fun onSwiped(h: RecyclerView.ViewHolder, d: Int) {}
            override fun clearView(r: RecyclerView, h: RecyclerView.ViewHolder) {
                super.clearView(r, h)
                val to = h.bindingAdapterPosition
                if (from > 0 && to > 0 && to != from) host.movePage(from, to)
                from = -1
                list.post { list.adapter!!.notifyDataSetChanged() }
            }
        }).attachToRecyclerView(list)
    }

    fun setInsets(top: Int, bottom: Int) = setPadding(0, top, 0, bottom)

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        val one = shots.firstOrNull() ?: return
        cardH = (h * 0.56f).toInt()
        cardW = (cardH * one.width / one.height.toFloat()).toInt().coerceAtMost((w * 0.68f).toInt())
        cardH = (cardW * one.height / one.width.toFloat()).toInt()
        val side = (w - cardW) / 2 - act.dpi(7)
        list.setPadding(side, 0, side, 0)
        list.post { list.translationY = maxOf(0f, (list.height - cardH - act.dpi(50)) / 2f) }
        post { list.adapter!!.notifyDataSetChanged(); (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(now, 0) }
    }

    /** A page was added at the end. */
    fun added(b: Bitmap?) {
        shots.add(b); order.add(order.size)
        list.adapter!!.notifyDataSetChanged()
        list.smoothScrollToPosition(shots.size - 1)
    }

    private inner class Cards : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = if (cardW == 0) 0 else shots.size + 1
        override fun getItemViewType(i: Int) = if (i < shots.size) 0 else 1
        override fun onCreateViewHolder(p: ViewGroup, type: Int): RecyclerView.ViewHolder {
            val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            val card = FrameLayout(act).apply {
                background = GlassDrawable(look, act.dp(26f), strong = true)
                outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, act.dp(26f)) }
                clipToOutline = true
            }
            if (type == 0) card.addView(ImageView(act).apply { scaleType = ImageView.ScaleType.FIT_XY }, LayoutParams(-1, -1))
            else {
                card.addView(ImageView(act).apply { setImageDrawable(Glyph("plus", look.text)) }, LayoutParams(act.dpi(44), act.dpi(44), Gravity.CENTER))
                card.contentDescription = "Add a page"
            }
            box.addView(card, LinearLayout.LayoutParams(cardW, cardH))
            box.addView(text(act, "", 14f, look.text, true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-2, act.dpi(44)).apply { topMargin = act.dpi(6) })
            box.layoutParams = RecyclerView.LayoutParams(-2, -2).apply { marginStart = act.dpi(7); marginEnd = act.dpi(7) }
            return object : RecyclerView.ViewHolder(box) {}
        }
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
            val box = h.itemView as LinearLayout
            val card = box.getChildAt(0) as FrameLayout
            val foot = box.getChildAt(1) as android.widget.TextView
            foot.background = null; foot.setOnClickListener(null); foot.isClickable = false
            foot.setPadding(act.dpi(18), 0, act.dpi(18), 0)
            if (i == shots.size) { foot.text = "Add a page"; card.setOnClickListener { host.addPage() }; return }
            (card.getChildAt(0) as ImageView).setImageBitmap(shots[i])
            card.contentDescription = "Page ${i + 1}"
            card.setOnClickListener { host.openPage(h.bindingAdapterPosition) }
            if (i == 0) { foot.text = "Main page"; foot.setTextColor(look.sub); return }
            foot.text = "Remove"; foot.setTextColor(ACCENT); foot.contentDescription = "Remove page ${i + 1}"
            foot.background = ripple(look.press, null, rect(-1, act.dp(20f)))
            foot.setOnClickListener {
                val at = h.bindingAdapterPosition
                host.removePage(at) { shots.removeAt(at); order.removeAt(order.size - 1); notifyDataSetChanged() }
            }
        }
    }
}
