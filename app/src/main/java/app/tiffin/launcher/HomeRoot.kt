package app.tiffin.launcher

import android.content.Context
import android.graphics.Rect
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Root of the home screen. Detects the launcher gestures (swipe up for the drawer, swipe down for
 * notifications, sideways for Discover and the AI page, long-press on empty space, dragging a held icon) without stealing taps and scrolls from the views inside.
 */
class HomeRoot(ctx: Context) : FrameLayout(ctx) {
    interface Listener {
        /** A finger came down, before anything else is asked about it. */
        fun onTouchStart()
        fun gesturesEnabled(): Boolean
        fun onSwipeUpStart()
        fun onSwipeUpMove(dy: Float)
        fun onSwipeUpEnd(dy: Float, vy: Float)
        fun onSwipeDown()
        /** A sideways swipe began. [right] is a finger moving right. Return false to ignore it. */
        fun onSideStart(right: Boolean): Boolean
        fun onSideMove(dx: Float)
        fun onSideEnd(dx: Float, vx: Float)
        /** The swipe was taken away before the finger was lifted. */
        fun onSideCancel()
        /** An icon that was being held (see [armDrag]) started to move. */
        fun onDragStart(x: Float, y: Float)
        fun onDragMove(x: Float, y: Float)
        fun onDragEnd(x: Float, y: Float, cancelled: Boolean)
        /** Two fingers moved together. */
        fun onPinch()
        fun onEmptyLongPress(x: Float, y: Float)
        fun onEmptyDoubleTap()
        fun placing(): Boolean
        fun onPlaceTap(x: Float, y: Float)
    }

    var listener: Listener? = null
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val longPress = ViewConfiguration.getLongPressTimeout().toLong()
    private val downThreshold = ctx.dp(72f)

    private var downX = 0f
    private var downY = 0f
    private var downTime = -1L
    private var tracking = false
    private var hTrack = false
    private var sideOk = true
    /** The stack under the finger. It has the swipe while there is a card on that side. */
    private var stack: StackView? = null
    private var swiping = false
    private var swipeUp = false
    private var side = false
    private var armed = false
    var dragging = false
        private set
    private var holdX = 0f
    private var holdY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var fired = false
    private var vt: VelocityTracker? = null
    private var placeDown = false
    private var lastTapUp = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private val doubleTapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong()
    private val doubleTapSlop = ViewConfiguration.get(ctx).scaledDoubleTapSlop

    /** Call from a long press: if the same finger now moves, the held icon is dragged. */
    fun armDrag() { if (downTime >= 0 && vt != null) { armed = true; holdX = lastX; holdY = lastY } }

    /** Call when something was held: until the finger is lifted it can't swipe any more. */
    fun held() { if (vt != null) { fired = true; removeCallbacks(lp) } }

    /** Drops whatever is held, for example when the phone is locked in the middle of a drag. */
    fun cancelDrag() { if (dragging) { dragging = false; listener?.onDragEnd(lastX, lastY, true) }; armed = false }

    /** Follows a held icon. Returns true while it is being dragged. */
    private fun dragTrack(ev: MotionEvent): Boolean {
        lastX = ev.x; lastY = ev.y
        if (!armed) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && (abs(ev.x - holdX) > slop || abs(ev.y - holdY) > slop)) { dragging = true; listener?.onDragStart(holdX, holdY) }
                if (dragging) listener?.onDragMove(ev.x, ev.y)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                armed = false
                if (dragging) { dragging = false; listener?.onDragEnd(ev.x, ev.y, ev.actionMasked == MotionEvent.ACTION_CANCEL); end(); return true }
                end()
            }
        }
        return dragging
    }

    private var span = 0f

    /** Watches for two fingers. True from the second finger on, so nothing under them reacts any more. */
    private fun pinch(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) span = 0f
        fun wide() = kotlin.math.hypot(ev.getX(0) - ev.getX(1), ev.getY(0) - ev.getY(1))
        if (ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN && ev.pointerCount == 2 && span == 0f && !swiping && !dragging && !armed && listener?.gesturesEnabled() == true) {
            span = wide(); end(); lastTapUp = 0L
        }
        if (span > 0f && ev.actionMasked == MotionEvent.ACTION_MOVE && ev.pointerCount >= 2 && wide() < span - maxOf(context.dp(36f), span * 0.18f)) {
            span = -1f
            listener?.onPinch()
        }
        return span != 0f
    }

    private val lp = Runnable {
        if (!swiping) {
            fired = true
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            listener?.onEmptyLongPress(downX, downY)
        }
    }

    private fun begin(ev: MotionEvent) {
        if (ev.actionMasked != MotionEvent.ACTION_DOWN || ev.downTime == downTime) return
        downTime = ev.downTime
        downX = ev.x; downY = ev.y
        swiping = false; swipeUp = false; side = false; armed = false; dragging = false; lastX = ev.x; lastY = ev.y; fired = false; placeDown = false
        vt?.recycle(); vt = VelocityTracker.obtain()
        val l = listener
        l?.onTouchStart()
        tracking = l != null && l.gesturesEnabled() && !l.placing() && !scrollerAt(ev.rawX, ev.rawY)
        hTrack = l != null && l.gesturesEnabled() && !l.placing()
        stack = null; sideOk = !scrollerAt(ev.rawX, ev.rawY, true)
        placeDown = l?.placing() == true
    }

    private fun end() {
        removeCallbacks(lp)
        vt?.recycle(); vt = null
        tracking = false; hTrack = false; swiping = false; placeDown = false
    }

    /** True if a scrollable view (e.g. a list widget) is under the touch: one that scrolls down, or [across]. */
    private fun scrollerAt(rx: Float, ry: Float, across: Boolean = false): Boolean = scrollerIn(this, rx.toInt(), ry.toInt(), across)

    private fun scrollerIn(v: View, x: Int, y: Int, across: Boolean): Boolean {
        if (v.visibility != VISIBLE) return false
        val r = Rect(); val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        r.set(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
        if (!r.contains(x, y)) return false
        if (across && v is StackView) stack = v
        else if (v !== this && (if (across) v.canScrollHorizontally(1) || v.canScrollHorizontally(-1) else v.canScrollVertically(1))) return true
        if (v is ViewGroup) for (i in v.childCount - 1 downTo 0) if (scrollerIn(v.getChildAt(i), x, y, across)) return true
        return false
    }

    /** Shared by intercept and touch paths. Returns true when this event started/continues a swipe. */
    private fun track(ev: MotionEvent): Boolean {
        vt?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> Unit // the long-press timer starts only from onTouchEvent (empty space)
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (hTrack && !swiping && !fired) {
                    if (abs(dx) > slop || abs(dy) > slop) removeCallbacks(lp)
                    if (tracking && abs(dy) > 1.5f * slop && abs(dy) > 1.2f * abs(dx)) {
                        swiping = true
                        swipeUp = dy < 0
                        if (swipeUp) listener?.onSwipeUpStart()
                    } else if (sideOk && stack?.canScrollHorizontally(if (dx < 0) 1 else -1) != true && abs(dx) > 1.5f * slop && abs(dx) > 1.2f * abs(dy)) {
                        hTrack = false; tracking = false
                        if (listener?.onSideStart(dx > 0) == true) { swiping = true; side = true; downX = ev.x }
                    }
                }
                if (swiping) {
                    if (swipeUp) listener?.onSwipeUpMove(dy)
                    else if (side) listener?.onSideMove(ev.x - downX)
                    else if (dy > downThreshold && tracking) {
                        tracking = false
                        listener?.onSwipeDown()
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                if (swiping && swipeUp) {
                    vt?.computeCurrentVelocity(1000)
                    listener?.onSwipeUpEnd(ev.y - downY, vt?.yVelocity ?: 0f)
                } else if (swiping && side) {
                    vt?.computeCurrentVelocity(1000)
                    listener?.onSideEnd(ev.x - downX, vt?.xVelocity ?: 0f)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                if (swiping && swipeUp) listener?.onSwipeUpEnd(ev.y - downY, 0f)
                else if (swiping && side) listener?.onSideCancel()
            }
        }
        val s = swiping
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) end()
        return s
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        edge()
    }

    /** Whether the home screen itself is in front. A page over it gets the phone's Back from the whole edge. */
    var plain = true
        set(v) { if (field != v) { field = v; edge() } }

    /** Keeps the system back gesture off the left edge (mid-screen) so a swipe right from the edge still reaches us. */
    private fun edge() {
        val h = context.dpi(200)
        val top = (height / 2 - h / 2).coerceAtLeast(0)
        systemGestureExclusionRects = if (plain) listOf(Rect(0, top, context.dpi(28), top + h)) else emptyList()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (pinch(ev)) return true
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            begin(ev)
            if (placeDown) return true
        }
        begin(ev)
        if (dragTrack(ev)) return true
        if (armed) return false
        return track(ev)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (pinch(ev)) return true
        begin(ev)
        if (dragTrack(ev) || armed) return true
        if (placeDown) {
            if (ev.actionMasked == MotionEvent.ACTION_UP) {
                val x = ev.x; val y = ev.y
                end()
                listener?.onPlaceTap(x, y)
            } else if (ev.actionMasked == MotionEvent.ACTION_CANCEL) end()
            return true
        }
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            // Empty space: keep receiving the gesture.
            if (tracking) postDelayed(lp, longPress)
            return true
        }
        if (ev.actionMasked == MotionEvent.ACTION_UP && hTrack && !swiping && !fired &&
            abs(ev.x - downX) < slop * 2 && abs(ev.y - downY) < slop * 2) {
            // A short tap on empty space: two of them close together make a double tap.
            val twice = lastTapUp != 0L && ev.eventTime - lastTapUp <= doubleTapTimeout &&
                abs(ev.x - lastTapX) < doubleTapSlop && abs(ev.y - lastTapY) < doubleTapSlop
            if (twice) { lastTapUp = 0L; end(); listener?.onEmptyDoubleTap(); return true }
            lastTapUp = ev.eventTime; lastTapX = ev.x; lastTapY = ev.y
        } else if (ev.actionMasked == MotionEvent.ACTION_MOVE && (swiping || abs(ev.x - downX) > slop * 2 || abs(ev.y - downY) > slop * 2)) {
            lastTapUp = 0L
        }
        track(ev)
        return true
    }
}
