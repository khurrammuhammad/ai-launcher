package app.tiffin.launcher

import android.animation.TimeAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.exp

/** A full page that sits beside the home screen and follows the finger in: from the left, or from the right. */
open class SidePanel(ctx: Context, private val fromLeft: Boolean) : FrameLayout(ctx) {
    /** 0 away, 1 covering the home screen. */
    var p = 0f
        private set
    var onProgress: (Float) -> Unit = {}
    /** Called when a movement ends, with true when the page is fully in. */
    var onRest: (Boolean) -> Unit = {}
    val isOpen get() = p > 0f
    private var anim: TimeAnimator? = null
    private var toOpen = false
    /** On its way out by itself. */
    val leaving get() = anim != null && !toOpen

    init { visibility = INVISIBLE; isClickable = true }

    private fun set(v: Float) {
        p = v.coerceIn(0f, 1f)
        val vis = if (p > 0f) VISIBLE else INVISIBLE
        if (visibility != vis) visibility = vis
        place()
        onProgress(p)
    }

    private fun place() { translationX = (if (fromLeft) -1 else 1) * (1f - p) * width }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); place() }

    fun drag(to: Float) { anim?.cancel(); anim = null; set(maxOf(0.0001f, to)) }

    /** Lets go. [vx] is the finger's speed in pixels a second; the page carries on at that speed and settles without a bounce. */
    fun settle(open: Boolean, vx: Float) {
        anim?.cancel()
        val end = if (open) 1f else 0f
        if (Feel.calm) { anim = null; set(end); onRest(open); return }
        val from = p
        toOpen = open
        val w = 19.0
        val v0 = ((if (fromLeft) vx else -vx) / maxOf(1, width)).toDouble().coerceIn(-12.0, 12.0)
        val a = (from - end).toDouble()
        val b = v0 + w * a
        val an = TimeAnimator()
        an.setTimeListener { _, total, _ ->
            if (anim !== an) return@setTimeListener
            val t = total / 1000.0
            val x = end + (a + b * t) * exp(-w * t)
            if (t > 0.8 || (abs(x - end) < 0.002 && t > 0.03) || (open && x >= 1.0) || (!open && x <= 0.0)) {
                anim = null; an.cancel(); set(end); onRest(open)
            } else set(maxOf(0.0001f, x.toFloat()))
        }
        anim = an
        an.start()
    }

    fun jump(open: Boolean) { anim?.cancel(); anim = null; set(if (open) 1f else 0f) }

    /** Decides from how far and how fast the page was pulled. */
    fun release(vx: Float) {
        val v = if (fromLeft) vx else -vx
        val fast = context.dp(300f)
        settle(if (v > fast) true else if (v < -fast) false else p > 0.4f, vx)
    }

    // ---- swiping the page away again

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var pulling = false
    /** A sideways swipe the other way, which goes nowhere. It is taken from what is under the finger, so that isn't pressed. */
    private var idle = false
    private var theirs = false
    private val spot = IntArray(2)
    private var vt: VelocityTracker? = null

    /** Whether a swipe that starts now, at this place on the screen, may move the page. */
    protected open fun mayPull(x: Float, y: Float) = true
    private var stuck = false

    /** Whether something under the finger can scroll sideways, or has words in it to go through. */
    private fun scrolls(g: ViewGroup, way: Int): Boolean = (0 until g.childCount).any { i ->
        val v = g.getChildAt(i)
        if (v.visibility != VISIBLE) return@any false
        v.getLocationOnScreen(spot)
        downX >= spot[0] && downX < spot[0] + v.width && downY >= spot[1] && downY < spot[1] + v.height && (v.canScrollHorizontally(way) || v is android.widget.EditText && v.length() > 0 || v is ViewGroup && scrolls(v, way))
    }

    /** Shared by both touch paths. True once the page itself is being pulled. */
    private fun pull(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = ev.rawX; downY = ev.rawY; pulling = false; idle = false; theirs = false; stuck = !mayPull(ev.rawX, ev.rawY); vt?.recycle(); vt = VelocityTracker.obtain() }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - downX
                val away = if (fromLeft) -dx else dx
                // A row that can still scroll that way keeps the swipe.
                if (!pulling && !idle && !theirs && abs(dx) > slop && abs(dx) > abs(ev.rawY - downY)) theirs = scrolls(this, if (dx < 0) 1 else -1)
                if (idle || theirs) Unit
                // The page stays, but what is under the finger isn't pressed by a swipe. A finger that rested first is marking words.
                else if (stuck) { if (abs(dx) > 1.5f * slop && abs(dx) > 1.4f * abs(ev.rawY - downY)) { if (ev.eventTime - ev.downTime < ViewConfiguration.getLongPressTimeout()) idle = true else theirs = true } }
                else if (!pulling && -away > 1.5f * slop && -away > 1.4f * abs(ev.rawY - downY)) idle = true
                else if (!pulling && away > 1.5f * slop && away > 1.4f * abs(ev.rawY - downY)) { pulling = true; downX = ev.rawX; hideKeyboard() }
                else if (pulling) drag(1f - away / maxOf(1, width))
            }
        }
        // The page moves under the finger, so speed is measured on the screen, not on the page.
        MotionEvent.obtain(ev).let { it.setLocation(ev.rawX, ev.rawY); vt?.addMovement(it); it.recycle() }
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            vt?.computeCurrentVelocity(1000)
            // A swipe that was taken away, by the phone's own Back for example, leaves the page where it was.
            if (pulling) { if (ev.actionMasked == MotionEvent.ACTION_UP) release(vt?.xVelocity ?: 0f) else settle(true, 0f) }
            vt?.recycle(); vt = null
            val was = pulling || idle; pulling = false; idle = false
            return was
        }
        return pulling || idle
    }

    override fun onInterceptTouchEvent(ev: MotionEvent) = pull(ev)
    override fun onTouchEvent(ev: MotionEvent): Boolean { pull(ev); return true }
}

/**
 * What the finger pulls in on the way to Discover: a blank page of cards in the colours of the Google app. Google only
 * draws its feed inside launchers that are part of the phone (since version 17.82 of its app), so the real page opens
 * on top of this one the moment it is in place, and this one slides away again on the way back.
 */
class FeedCurtain(ctx: Context) : SidePanel(ctx, true) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG)
    var night = true
        set(v) { field = v; invalidate() }

    init { setWillNotDraw(false) }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val u = context.dp(1f)
        c.drawColor(if (night) 0xFF202125.toInt() else 0xFFFFFFFF.toInt())
        fill.color = if (night) 0xFF303136.toInt() else 0xFFF0F2F5.toInt()
        // The same places as in the Google app: search box, three chips, the row of cards, then stories.
        c.drawRoundRect(16 * u, 174 * u, w - 16 * u, 249 * u, 38 * u, 38 * u, fill)
        val chip = (w - 64 * u) / 3
        for (i in 0..2) c.drawRoundRect(25 * u + i * (chip + 7 * u), 266 * u, 25 * u + i * (chip + 7 * u) + chip, 321 * u, 28 * u, 28 * u, fill)
        for (i in 0..2) c.drawRoundRect((16 + i * 170) * u, 350 * u, (178 + i * 170) * u, 432 * u, 14 * u, 14 * u, fill)
        var y = 445 * u
        while (y < height) {
            c.drawRect(0f, y, w, y + 202 * u, fill)
            c.drawRoundRect(16 * u, y + 220 * u, w - 40 * u, y + 234 * u, 7 * u, 7 * u, fill)
            c.drawRoundRect(16 * u, y + 244 * u, w * 0.7f, y + 258 * u, 7 * u, 7 * u, fill)
            y += 312 * u
        }
        edge.color = 0x22000000
        c.drawRect(w - u, 0f, w, height.toFloat(), edge)
    }
}
