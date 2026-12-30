package app.tiffin.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/** Several widgets and cards in one spot. What is in a stack are items of their own, so each keeps its widget and its settings. */
object Stacks {
    const val MOST = 8
    /** After the user chose a card, it stays for this long. */
    private const val HOLD = 30 * 60_000L

    fun fits(i: Item) = i.type == "widget" || i.type == "card" || i.type == "stack"

    /** What a thing brings along: itself, or everything in it. */
    fun parts(i: Item): List<Item> = if (i.type == "stack") i.kids else listOf(i)

    fun roomFor(at: Item, new: Item) = parts(at).size + parts(new).size <= MOST

    /** Puts [new] in with [at], which becomes a stack if it isn't one yet. The stack has the place and size [at] had. */
    fun put(items: MutableList<Item>, at: Item, new: Item, id: () -> Long): Item {
        items.remove(new)
        val s = if (at.type == "stack") at else {
            val n = Item(id(), "stack", at.container, at.col, at.row).apply { page = at.page; spanX = at.spanX; spanY = at.spanY; kids.add(at) }
            items[items.indexOf(at)] = n
            n
        }
        for (k in parts(new)) if (k !in s.kids) { k.container = "home"; s.kids.add(k) }
        return s
    }

    /** Takes [kid] out. With one card left there is no stack any more, only that card, in the same place. */
    fun drop(items: MutableList<Item>, s: Item, kid: Item) {
        s.kids.remove(kid)
        val at = items.indexOf(s)
        if (at < 0) return
        if (s.kids.isEmpty()) items.removeAt(at)
        else if (s.kids.size == 1) items[at] = s.kids[0].apply { container = s.container; col = s.col; row = s.row; page = s.page; spanX = s.spanX; spanY = s.spanY }
    }

    // ---- which one is on top

    private fun json(store: Store, key: String) = try { JSONObject(store.sp.getString(key, "{}") ?: "{}") } catch (_: Exception) { JSONObject() }

    fun current(store: Store, s: Item): Long = json(store, "stackNow").optLong("${s.id}", -1).let { id -> if (s.kids.any { it.id == id }) id else s.kids.firstOrNull()?.id ?: -1 }

    /** Remembers what is on top. When the user chose it, it isn't changed for a while. */
    fun show(store: Store, stack: Long, kid: Long, user: Boolean = false) {
        if (user) chosen[stack] = System.currentTimeMillis()
        val live = store.items.filter { it.type == "stack" }.map { "${it.id}" }.toSet()
        val o = json(store, "stackNow").put("$stack", kid)
        for (k in o.keys().asSequence().toList()) if (k !in live) o.remove(k)
        store.sp.edit().putString("stackNow", o.toString()).apply()
    }

    private val chosen = HashMap<Long, Long>()

    /** The user swiped to this one and stayed: it is what they want around this time of the day. Kept on this phone only. */
    fun learn(store: Store, s: Item, kid: Long) {
        val o = json(store, "stackHabit")
        val slot = slot(LocalDateTime.now().hour)
        val all = s.kids.associate { it.id to counts(o, it.id) }
        val mine = all[kid] ?: return
        mine[slot]++
        // Old habits fade, so a new one can take over.
        if (all.values.sumOf { it[slot] } > 24) all.values.forEach { it[slot] = it[slot] / 2 }
        for ((id, c) in all) o.put("$id", JSONArray(c.toList()))
        val live = store.all().mapTo(HashSet()) { "${it.id}" }
        for (k in o.keys().asSequence().toList()) if (k !in live) o.remove(k)
        store.sp.edit().putString("stackHabit", o.toString()).apply()
    }

    fun slot(hour: Int) = hour / 3
    private fun counts(o: JSONObject, id: Long) = IntArray(8).also { c -> o.optJSONArray("$id")?.let { a -> for (i in 0 until minOf(8, a.length())) c[i] = a.optInt(i) } }

    /** How much a card has to say right now. 0 is nothing special, below that it can wait. */
    fun moment(c: CardSpec, now: LocalDateTime, rainSoon: Boolean): Float = when (c.kind) {
        CardKind.TODAY -> if (now.hour in 5..9) 3f else 0f
        CardKind.WEATHER -> if (rainSoon) 3.4f else if (now.hour in 6..8) 2f else 0f
        CardKind.COUNTDOWN -> Dates.next(c, now.toLocalDate())?.let { at ->
            val days = ChronoUnit.DAYS.between(now.toLocalDate(), at.toLocalDate())
            val mins = ChronoUnit.MINUTES.between(now, at)
            if (Dates.hasTime(c.date) && mins in 0..120) 6f else if (days == 0L && !(Dates.hasTime(c.date) && mins < 0)) 5f else if (days == 1L) 2.4f else 0f
        } ?: 0f
        CardKind.HABIT -> if (now.toLocalDate().toEpochDay() in c.days) -1f else if (now.hour >= 18) 3f else 0.4f
        CardKind.LIST -> if (c.items.isNotEmpty() && c.items.all { it.second }) -1f else 0.6f
        else -> 0f
    }

    /** News comes first, then what is close to its goal or needs the user. News that was read has nothing more to say. */
    fun watch(w: Watch, s: WatchState, unread: Int, now: Long): Float {
        val more = if (w.important) 1f else 0f
        return when (WatchJudge.mood(w, s, unread, now)) {
            WatchJudge.Mood.NEW -> 5f + more
            WatchJudge.Mood.HELP -> 1.5f + more
            WatchJudge.Mood.PAUSED, WatchJudge.Mood.DONE, WatchJudge.Mood.PAST, WatchJudge.Mood.OTHER -> -1f
            else -> more + (WatchChart.aim(w, s)?.let { a -> s.last[WatchSource.of(w.kind).chart]?.let { v -> if (s.met != 1 && a != 0.0 && abs(v - a) / abs(a) < 0.02) 2.2f else 0f } } ?: 0f)
        }
    }
    private fun watch(store: Store, id: String): Float { val w = Watches.find(store, id) ?: return -1f; val l = Watches.live(id) ?: return 0f; return watch(w, l.state, l.unread, System.currentTimeMillis()) }

    /** The best of [all]: what each has to say, plus how often it was wanted at this time, out of all that were. The one on top needs less to stay. */
    fun best(all: List<Triple<Long, Float, Int>>, top: Long): Long {
        val sum = all.sumOf { it.third } + 2f
        return all.maxByOrNull { (id, say, times) -> say + 5f * times / sum + if (id == top) 0.5f else 0f }?.first ?: top
    }

    /** What should be on top now, for a stack that may choose by itself. */
    fun pick(ctx: Context, store: Store, s: Item): Long {
        val top = current(store, s)
        if (!s.smart || s.kids.size < 2 || System.currentTimeMillis() - (chosen[s.id] ?: 0L) < HOLD) return top
        val now = LocalDateTime.now()
        val o = json(store, "stackHabit")
        val rain = try { Weather.from(store.weatherJson)?.ahead(System.currentTimeMillis())?.take(3)?.any { it.rain >= 50 } == true } catch (_: Exception) { false }
        val music by lazy { try { ctx.getSystemService(android.media.AudioManager::class.java).isMusicActive } catch (_: Exception) { false } }
        return best(s.kids.map { k ->
            val spec = if (k.type == "card") CardSpec.from(k.data) else null
            val say = if (spec?.kind == CardKind.WATCH) watch(store, spec.text) else if (spec != null) moment(spec, now, rain) else if (plays(ctx, k.pkg) && music) 4f else 0f
            Triple(k.id, say, counts(o, k.id)[slot(now.hour)])
        }, top)
    }

    private fun plays(ctx: Context, pkg: String?) = try { pkg != null && ctx.packageManager.getApplicationInfo(pkg, 0).category == android.content.pm.ApplicationInfo.CATEGORY_AUDIO } catch (_: Exception) { false }
}

/** A stack on the home screen. It takes a sideways swipe only while there is a card on that side; at its ends the page moves. */
@SuppressLint("ViewConstructor")
class StackView(ctx: Context, look: Look) : FrameLayout(ctx) {
    /** The user moved to another card. */
    var onShown: ((Long) -> Unit)? = null
    var look = look
        set(v) { field = v; invalidate() }
    private var ids: List<Long> = emptyList()
    private var names: List<String> = emptyList()
    private val leaves = ArrayList<FrameLayout>()
    private var pos = 0f
    private var index = 0
    private var dragging = false
    private var downX = 0f
    private var downY = 0f
    private var from = 0f
    private var inner = false
    private var vt: VelocityTracker? = null
    private var anim: android.animation.ValueAnimator? = null
    private var glow = 0.55f
    private var glowAnim: android.animation.ValueAnimator? = null
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val gap = ctx.dp(10f)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val round = ctx.dp(22f)

    init {
        outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, round) } }
        clipToOutline = true
    }

    val shownId get() = ids.getOrNull(index) ?: -1

    /** [all] are the cards in order: number, name and view. */
    fun set(all: List<Triple<Long, String, View>>, top: Long) {
        val new = all.map { it.first }
        names = all.map { it.second }
        val same = new == ids && all.indices.all { leaves[it].getChildAt(0) === all[it].third }
        if (!same) {
            anim?.cancel(); dragging = false
            removeAllViews(); leaves.forEach { it.removeAllViews() }; leaves.clear()
            for ((_, _, v) in all) {
                (v.parent as? ViewGroup)?.removeView(v)
                // It may come from a place of its own, where it was fading in or being dragged.
                v.alpha = 1f; v.visibility = VISIBLE; v.translationX = 0f
                // Cards leave room for the dots themselves; other widgets may have text right at the edge.
                val leaf = FrameLayout(context).apply { addView(v, LayoutParams(-1, -1).apply { if (v is WidgetHostView) bottomMargin = context.dpi(12) }) }
                leaves.add(leaf); addView(leaf, LayoutParams(-1, -1))
            }
            ids = new
        }
        // Not while it is being swiped.
        if (!same || (!dragging && anim?.isRunning != true && shownId != top)) { index = ids.indexOf(top).coerceAtLeast(0); pos = index.toFloat() }
        lay(); describe()
    }

    private fun describe() { contentDescription = "Stack, ${names.getOrNull(index) ?: ""}, ${index + 1} of ${ids.size}" }

    private fun lay() {
        val w = width + gap
        for ((i, l) in leaves.withIndex()) {
            val d = i - pos
            val on = abs(d) < 0.999f
            l.visibility = if (on) VISIBLE else INVISIBLE
            if (!on) continue
            l.translationX = d * w
            val s = 1f - 0.07f * abs(d)
            l.scaleX = s; l.scaleY = s
            l.alpha = 1f - 0.45f * abs(d)
        }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); lay() }

    /** Only the way there is something to see. */
    override fun canScrollHorizontally(direction: Int) = if (direction > 0) index < ids.size - 1 else index > 0

    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)
        val n = ids.size
        if (n < 2) return
        // Small dots at the bottom edge, inside the margin that cards leave free. The one on top is a longer line.
        val r = context.dp(2.1f); val step = context.dp(8f); val long = context.dp(8f)
        val wide = (n - 1) * step + long
        val y = height - context.dp(6f)
        var x = (width - wide) / 2f
        paint.color = withAlpha(if (look.light) Color.WHITE else Color.BLACK, (0x4A * glow).toInt())
        c.drawRoundRect(x - context.dp(6f), y - context.dp(4.2f), x + wide + context.dp(6f), y + context.dp(4.2f), context.dp(4.2f), context.dp(4.2f), paint)
        for (i in 0 until n) {
            val on = (1f - abs(i - pos)).coerceIn(0f, 1f)
            val w = r * 2 + (long - r * 2) * on
            paint.color = withAlpha(look.text, ((0x70 + (0xFF - 0x70) * on) * (0.5f + 0.5f * glow)).toInt())
            c.drawRoundRect(x, y - r, x + w, y + r, r, r, paint)
            x += w + step - r * 2
        }
    }

    private fun light(on: Boolean) {
        glowAnim?.cancel()
        glowAnim = android.animation.ValueAnimator.ofFloat(glow, if (on) 1f else 0.55f).apply { duration = if (on) 120 else 500; startDelay = if (on) 0 else 700; addUpdateListener { glow = it.animatedValue as Float; invalidate() }; start() }
    }

    // ---- swiping

    private fun acrossIn(v: View, x: Float, y: Float): Boolean {
        if (v.visibility != VISIBLE || x < 0 || y < 0 || x >= v.width || y >= v.height) return false
        if (v.canScrollHorizontally(1) || v.canScrollHorizontally(-1)) return true
        if (v is ViewGroup) for (i in v.childCount - 1 downTo 0) v.getChildAt(i).let { if (acrossIn(it, x - it.left + v.scrollX, y - it.top + v.scrollY)) return true }
        return false
    }

    private fun down(e: MotionEvent) {
        downX = e.x; downY = e.y; dragging = false
        // A widget with its own sideways list keeps its swipes.
        inner = leaves.getOrNull(index)?.let { acrossIn(it, e.x, e.y) } == true
        vt?.recycle(); vt = VelocityTracker.obtain().also { it.addMovement(e) }
    }

    /** True once this finger moves the cards. */
    private fun grab(e: MotionEvent): Boolean {
        if (dragging) return true
        val dx = e.x - downX; val dy = e.y - downY
        if (inner || ids.size < 2 || abs(dx) <= slop || abs(dx) < 1.2f * abs(dy) || !canScrollHorizontally(if (dx < 0) 1 else -1)) return false
        dragging = true
        anim?.cancel()
        downX += slop * sign(dx); from = pos
        parent?.requestDisallowInterceptTouchEvent(true)
        light(true)
        return true
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> down(e)
            MotionEvent.ACTION_MOVE -> { vt?.addMovement(e); return grab(e) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { vt?.recycle(); vt = null }
        }
        return false
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        vt?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (grab(e)) {
                var p = from - (e.x - downX) / (width + gap)
                // Past the ends it only gives a little.
                val last = ids.size - 1f
                if (p < 0f) p *= 0.25f else if (p > last) p = last + (p - last) * 0.25f
                pos = p; lay()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    vt?.computeCurrentVelocity(1000)
                    val v = vt?.xVelocity ?: 0f
                    val start = from.roundToInt()
                    val to = if (e.actionMasked == MotionEvent.ACTION_CANCEL) start else if (abs(v) > context.dp(320f)) start + (if (v < 0) 1 else -1) else pos.roundToInt()
                    dragging = false
                    go(to.coerceIn(start - 1, start + 1), true)
                }
                vt?.recycle(); vt = null
            }
        }
        return true
    }

    private fun go(to: Int, user: Boolean) {
        val i = to.coerceIn(0, (ids.size - 1).coerceAtLeast(0))
        val moved = i != index
        index = i
        describe()
        if (moved) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); if (user) onShown?.invoke(shownId) }
        anim?.cancel()
        anim = android.animation.ValueAnimator.ofFloat(pos, i.toFloat()).apply {
            duration = 300; interpolator = PathInterpolator(0.2f, 0.9f, 0.25f, 1f)
            addUpdateListener { pos = it.animatedValue as Float; lay() }
            start()
        }
        light(false)
    }

    /** Changes the card at once, while nobody is looking. */
    fun jump(id: Long) { val i = ids.indexOf(id); if (i >= 0 && i != index && !dragging) { anim?.cancel(); index = i; pos = i.toFloat(); lay(); describe() } }

    /** Turns to a card that was asked for in another place. */
    fun turnTo(id: Long) { val i = ids.indexOf(id); if (i >= 0 && i != index) { light(true); go(i, false) } }

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); anim?.end(); glowAnim?.cancel(); dragging = false }

    // ---- for screen readers

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isScrollable = ids.size > 1
        if (canScrollHorizontally(1)) info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, "Next in the stack"))
        if (canScrollHorizontally(-1)) info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, "Previous in the stack"))
    }

    override fun performAccessibilityAction(action: Int, args: Bundle?): Boolean {
        val d = when (action) { AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> 1; AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -1; else -> return super.performAccessibilityAction(action, args) }
        if (!canScrollHorizontally(d)) return false
        go(index + d, true)
        announceForAccessibility(contentDescription)
        return true
    }
}

/** What is in a stack: drag to change the order, take cards out, add more. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class StackSheet(private val act: HomeActivity, private val look: Look, private val item: Item, private val host: Host) : LinearLayout(act) {
    interface Host {
        fun name(i: Item): String
        fun about(i: Item): String
        fun icon(i: Item): Drawable?
        fun show(i: Item)
        fun order(ids: List<Long>)
        fun takeOut(i: Item)
        fun delete(i: Item)
        fun smart(on: Boolean)
        fun addWidget()
        fun addCard()
        fun addFromHome()
    }

    private val parts = ArrayList(Stacks.parts(item))
    private val single = item.type != "stack"

    init {
        orientation = VERTICAL
        val r = act.dp(32f)
        background = GlassDrawable(look, r, strong = true)
        elevation = act.dp(12f)
        outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, r) } }
        clipToOutline = true
        isClickable = true
        setPadding(act.dpi(14), act.dpi(16), act.dpi(14), act.dpi(14))
        addView(text(act, if (single) "Make a stack" else "Edit stack", 20f, look.text, true).apply { setPadding(act.dpi(8), 0, 0, 0); isAccessibilityHeading = true })
        addView(text(act, if (single) "Add something to swipe to in the same spot" else "Drag to change the order", 13f, withAlpha(look.text, 0xB4)).apply { setPadding(act.dpi(8), act.dpi(4), 0, act.dpi(10)) })
        list()
        if (!single) addView(LinearLayout(act).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(14), act.dpi(8), act.dpi(12), act.dpi(8))
            background = ripple(look.text, rect(look.part(), act.dp(18f)), rect(Color.WHITE, act.dp(18f)))
            val names = LinearLayout(act).apply { orientation = VERTICAL }
            names.addView(text(act, "Smart order", 15f, look.text))
            names.addView(text(act, "Brings up what fits the moment and what you usually swipe to. Learned on this phone, and only changes while you're away", 12f, withAlpha(look.text, 0xA8)).apply { setPadding(0, act.dpi(2), act.dpi(8), 0) })
            addView(names, LayoutParams(0, -2, 1f))
            val s = Switch(act).apply { isChecked = item.smart; contentDescription = "Smart order"; setOnCheckedChangeListener { _, on -> host.smart(on) } }
            addView(s); setOnClickListener { s.toggle() }
        }, LayoutParams(-1, -2).apply { topMargin = act.dpi(8) })
        val row = LinearLayout(act).apply { orientation = HORIZONTAL }
        val full = parts.size >= Stacks.MOST
        for ((label, glyph, go) in listOf<Triple<String, String, () -> Unit>>(Triple("Widget", "widgets") { host.addWidget() }, Triple("Card", "note") { host.addCard() }, Triple("From home", "grid") { host.addFromHome() }))
            row.addView(LinearLayout(act).apply {
                orientation = VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, act.dpi(12), 0, act.dpi(10))
                background = ripple(look.text, rect(look.part(), act.dp(18f)), rect(Color.WHITE, act.dp(18f)))
                addView(ImageView(act).apply { setImageDrawable(Glyph(glyph, look.text)) }, LayoutParams(act.dpi(22), act.dpi(22)))
                addView(text(act, label, 12f, look.text).apply { gravity = Gravity.CENTER; setPadding(0, act.dpi(6), 0, 0) })
                contentDescription = "Add: $label"; isEnabled = !full; alpha = if (full) 0.4f else 1f
                setOnClickListener { go() }
            }, LayoutParams(0, -2, 1f).apply { if (row.childCount > 0) marginStart = act.dpi(6) })
        addView(row, LayoutParams(-1, -2).apply { topMargin = act.dpi(8) })
        if (full) addView(text(act, "A stack holds up to ${Stacks.MOST}", 12f, withAlpha(look.text, 0xA8)).apply { gravity = Gravity.CENTER; setPadding(0, act.dpi(8), 0, 0) }, LayoutParams(-1, -2))
    }

    private class Line(val box: LinearLayout, val icon: ImageView, val name: android.widget.TextView, val about: android.widget.TextView, val out: View, val gone: View, val grip: View) : RecyclerView.ViewHolder(box)

    private fun list() {
        val rv = RecyclerView(act).apply { layoutManager = LinearLayoutManager(act); overScrollMode = OVER_SCROLL_NEVER; isVerticalScrollBarEnabled = false }
        var grab: (RecyclerView.ViewHolder) -> Unit = {}
        rv.adapter = object : RecyclerView.Adapter<Line>() {
            override fun getItemCount() = parts.size
            private fun button(glyph: String) = FrameLayout(act).apply {
                addView(ImageView(act).apply { setImageDrawable(Glyph(glyph, withAlpha(look.text, 0xC8))) }, FrameLayout.LayoutParams(act.dpi(20), act.dpi(20), Gravity.CENTER))
                background = ripple(look.text, null, rect(Color.WHITE, act.dp(22f)))
            }
            override fun onCreateViewHolder(p: ViewGroup, type: Int): Line {
                val icon = ImageView(act); val name = text(act, "", 15f, look.text).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
                val about = text(act, "", 12f, withAlpha(look.text, 0xA8)).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, act.dpi(2), 0, 0) }
                val out = button("up"); val gone = button("remove")
                // Three short lines to hold on to.
                val grip = FrameLayout(act).apply { addView(ImageView(act).apply { setImageResource(R.drawable.ic_drag); setColorFilter(withAlpha(look.text, 0x90)) }, FrameLayout.LayoutParams(act.dpi(20), act.dpi(20), Gravity.CENTER)) }
                val box = LinearLayout(act).apply {
                    orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(12), 0, 0, 0)
                    background = ripple(look.text, rect(look.part(), act.dp(18f)), rect(Color.WHITE, act.dp(18f)))
                    addView(icon, LayoutParams(act.dpi(34), act.dpi(34)).apply { marginEnd = act.dpi(12) })
                    addView(LinearLayout(act).apply { orientation = VERTICAL; addView(name); addView(about) }, LayoutParams(0, -2, 1f))
                    if (!single) { addView(out, LayoutParams(act.dpi(44), act.dpi(48))); addView(gone, LayoutParams(act.dpi(44), act.dpi(48))); addView(grip, LayoutParams(act.dpi(44), act.dpi(48))) }
                    layoutParams = RecyclerView.LayoutParams(-1, act.dpi(56)).apply { bottomMargin = act.dpi(6) }
                }
                return Line(box, icon, name, about, out, gone, grip).also { h -> grip.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) grab(h); false } }
            }
            override fun onBindViewHolder(h: Line, i: Int) {
                val k = parts[i]; val n = host.name(k)
                h.icon.setImageDrawable(host.icon(k)); h.name.text = n; h.about.text = host.about(k)
                h.out.contentDescription = "Put $n on the home screen"; h.gone.contentDescription = "Remove $n"; h.grip.contentDescription = "Move $n"
                h.out.setOnClickListener { host.takeOut(k) }
                h.gone.setOnClickListener { host.delete(k) }
                h.box.setOnClickListener { if (!single) host.show(k) }
                // Without dragging, for screen readers and switches.
                h.box.accessibilityDelegate = object : AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(v: View, info: AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(v, info)
                        if (h.bindingAdapterPosition > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.stack_up, "Move up"))
                        if (h.bindingAdapterPosition in 0 until parts.size - 1) info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.stack_down, "Move down"))
                    }
                    override fun performAccessibilityAction(v: View, action: Int, args: Bundle?): Boolean {
                        val d = when (action) { R.id.stack_up -> -1; R.id.stack_down -> 1; else -> return super.performAccessibilityAction(v, action, args) }
                        val a = h.bindingAdapterPosition; if (a + d !in parts.indices) return false
                        java.util.Collections.swap(parts, a, a + d); notifyItemMoved(a, a + d); host.order(parts.map { it.id })
                        return true
                    }
                }
            }
        }
        val touch = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun isLongPressDragEnabled() = !single
            override fun onSwiped(h: RecyclerView.ViewHolder, d: Int) {}
            override fun onMove(r: RecyclerView, a: RecyclerView.ViewHolder, b: RecyclerView.ViewHolder): Boolean {
                val i = a.bindingAdapterPosition; val j = b.bindingAdapterPosition
                if (i !in parts.indices || j !in parts.indices) return false
                parts.add(j, parts.removeAt(i)); r.adapter?.notifyItemMoved(i, j)
                a.itemView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                return true
            }
            override fun onSelectedChanged(h: RecyclerView.ViewHolder?, s: Int) { super.onSelectedChanged(h, s); h?.itemView?.animate()?.scaleX(1.03f)?.scaleY(1.03f)?.setDuration(120)?.start() }
            override fun clearView(r: RecyclerView, h: RecyclerView.ViewHolder) {
                super.clearView(r, h)
                h.itemView.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                host.order(parts.map { it.id })
            }
        })
        grab = { touch.startDrag(it) }
        touch.attachToRecyclerView(rv)
        // Up to four and a half lines, so it shows that there are more.
        addView(rv, LayoutParams(-1, if (parts.size <= 4) act.dpi(62 * parts.size) else act.dpi(62 * 4 + 32)))
    }

    fun enter() {
        translationY = act.dp(90f); alpha = 0f
        animate().alpha(1f).translationY(0f).setDuration(Feel.PANEL).setInterpolator(Feel.ENTER).start()
    }
}
