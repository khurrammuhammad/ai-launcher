package app.tiffin.launcher

import android.app.Activity
import android.app.TimePickerDialog
import android.graphics.PorterDuff
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.CompoundButton
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Calendar
import kotlin.math.max

/** AI Launcher's light blue, or the wallpaper's own colour when it is matched. Always light, so dark text reads on it. */
val ACCENT get() = Tone.accent

/** A full page in the dark settings style: a bar with a back arrow and a title, and cards of rows under it. */
abstract class PageActivity : Activity() {
    lateinit var store: Store
    lateinit var pal: Pal
    val look = Look(false)
    protected lateinit var root: LinearLayout
    protected lateinit var body: FrameLayout

    /** The heading in the bar. */
    protected abstract fun title(): String
    /** Adds the page's cards. */
    protected abstract fun fill(col: LinearLayout)
    /** For a page that is not a scrolling column of cards: fills [body] itself and says so. */
    protected open fun fillBody() = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        store = Store.get(this)
        pal = Pal(this)
        turn()
        window.setDecorFitsSystemWindows(false)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = PageBack(getColor(R.color.settings_bg)) }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bar.addView(ImageView(this).apply {
            setImageDrawable(Glyph("left", look.text))
            setPadding(dpi(13), dpi(13), dpi(14), dpi(13))
            contentDescription = "Back"
            background = ripple(look.press, inside(GlassDrawable(look, dp(21f), false, dp(1f)), dpi(3)), inside(rect(-1, dp(21f)), dpi(3)))
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dpi(48), dpi(48)))
        heading = text(this, title(), 22f, look.text, true).apply { setPadding(headingAt(), 0, dpi(16), 0); isAccessibilityHeading = true; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        bar.addView(heading)
        root.addView(bar, LinearLayout.LayoutParams(-1, dpi(64)).apply { marginStart = dpi(12) })
        body = FrameLayout(this)
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        root.setOnApplyWindowInsetsListener { _, i ->
            val s = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val k = i.getInsets(WindowInsets.Type.ime())
            root.setPadding(s.left, s.top, s.right, 0)
            body.setPadding(0, 0, 0, max(0, k.bottom))
            bottom = s.bottom
            pad()
            WindowInsets.CONSUMED
        }
        setContentView(root)
        // One page fades into the next and moves a little the way it goes.
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, R.anim.page_in, R.anim.page_under)
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, R.anim.page_back, R.anim.page_out)
    }

    protected var bottom = 0
    protected var scroller: ViewGroup? = null
    protected open fun pad() { scroller?.let { it.setPadding(it.paddingLeft, it.paddingTop, it.paddingRight, bottom + dpi(24)) } }

    /** How much width the page has, in dp. On an unfolded phone or a tablet the cards stay as wide as is comfortable to read. */
    protected open fun room() = resources.configuration.screenWidthDp
    protected open fun column() = FrameLayout.LayoutParams(if (room() > 620) dpi(560) else -1, -1, Gravity.CENTER_HORIZONTAL)

    protected lateinit var heading: TextView
    /** On a wide page the title stands above the column, not in the far corner. */
    private fun headingAt() = dpi(max(10, if (room() > 620) (room() - 560) / 2 - 42 else 0))

    /** The page turned, or the phone was folded. It stays as it is, with what was typed, and only finds its new width. */
    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        turn()
        heading.setPadding(headingAt(), 0, dpi(16), 0)
        body.getChildAt(0)?.layoutParams = column()
    }

    /** Pages are rebuilt on return so counts such as "2 hidden" stay right. */
    override fun onResume() { super.onResume(); turn(); if (stale()) build() }

    private fun turn() { val t = Fold.turn(this, store); if (requestedOrientation != t) requestedOrientation = t }
    protected open fun stale() = true

    fun build() {
        val y = scroller?.scrollY ?: 0
        body.removeAllViews(); rows.clear()
        if (fillBody()) { pad(); return }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val sv = ScrollView(this).apply { clipToPadding = false; isVerticalScrollBarEnabled = false; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dpi(18)); overScrollMode = View.OVER_SCROLL_NEVER; setPadding(dpi(16), dpi(2), dpi(16), 0); addView(col) }
        scroller = sv
        body.addView(sv, column())
        fill(col)
        pad()
        if (y > 0) sv.post { sv.scrollTo(0, y) }
        intent.getStringExtra(SHOW)?.let { name -> intent.removeExtra(SHOW); rows[name]?.let { v -> sv.post { point(sv, v) } } }
    }

    /** The rows on this page by their names, so that search can lead to one. */
    protected val rows = LinkedHashMap<String, View>()

    /** Brings a row into view and lights it up for a moment. */
    private fun point(sv: ScrollView, v: View) {
        val r = android.graphics.Rect(0, 0, v.width, v.height)
        try { sv.offsetDescendantRectToMyCoords(v, r) } catch (_: Exception) { return }
        sv.scrollBy(0, r.top - sv.height / 3)
        v.glow(dp(16f))
        v.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
    }

    companion object {
        /** The name of the row to bring into view when the page opens. */
        const val SHOW = "show"
    }

    // ---- building blocks

    inner class Card(val box: LinearLayout) {
        /** A hairline above everything but the first thing in the card. */
        private fun line() { if (box.childCount > 0) box.addView(View(this@PageActivity).apply { setBackgroundColor(look.line) }, LinearLayout.LayoutParams(-1, max(1, dpi(1) / 2)).apply { marginStart = dpi(16); marginEnd = dpi(16) }) }

        fun row(title: String, sub: String?, icon: android.graphics.drawable.Drawable? = null, size: Int = 36): LinearLayout {
            val c = this@PageActivity
            line()
            val r = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dpi(56); setPadding(dpi(16), dpi(8), dpi(12), dpi(8)) }
            if (icon != null) r.addView(ImageView(c).apply { setImageDrawable(icon) }, LinearLayout.LayoutParams(dpi(size), dpi(size)).apply { marginEnd = dpi(14) })
            val t = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
            t.addView(text(c, title, 16f, look.text))
            if (sub != null) t.addView(text(c, sub, 13f, look.muted).apply { setLineSpacing(0f, 1.06f) }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dpi(3) })
            r.addView(t, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dpi(10) })
            box.addView(r, LinearLayout.LayoutParams(-1, -2))
            rows[title] = r
            return r
        }

        fun toggle(title: String, sub: String?, on: Boolean, set: (Boolean) -> Unit) {
            val r = row(title, sub)
            // The row is what a screen reader meets, as one switch.
            val s: CompoundButton = Switch(this@PageActivity).apply { isChecked = on; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; setOnCheckedChangeListener { _, c -> set(c) } }
            r.addView(s)
            r.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(v: View, i: android.view.accessibility.AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(v, i); i.className = "android.widget.Switch"; i.isCheckable = true; @Suppress("DEPRECATION") run { i.isChecked = s.isChecked } }
            }
            r.background = ripple(look.press, null, rect(-1, 0f))
            r.setOnClickListener { s.toggle(); Buzz.switch(r, s.isChecked) }
        }

        /** A row that leads somewhere. A short [value] stands at the end of the row, a longer one goes under the name. Without an [arrow] it is something to tap here. */
        fun link(title: String, value: String, arrow: Boolean = true, icon: android.graphics.drawable.Drawable? = null, tap: () -> Unit) {
            val beside = !arrow || value.length <= 24 && (title.length + value.length) * resources.configuration.fontScale <= if (icon == null) 34 else 30
            val r = row(title, if (beside) null else value, icon, 31)
            if (beside) r.addView(text(this@PageActivity, value, if (arrow) 14f else 15f, if (arrow) look.muted else ACCENT, !arrow).apply { gravity = Gravity.END; setPadding(0, 0, dpi(if (arrow) 6 else 4), 0) })
            if (arrow) r.addView(ImageView(this@PageActivity).apply { setImageDrawable(Glyph("right", withAlpha(look.muted, 0xB0))) }, LinearLayout.LayoutParams(dpi(18), dpi(18)))
            r.background = ripple(look.press, null, rect(-1, 0f))
            r.setOnClickListener { tap() }
        }

        fun stepper(title: String, sub: String, start: Int, range: IntRange, set: (Int) -> Unit) {
            val c = this@PageActivity
            val r = row(title, sub)
            var n = start
            val value = text(c, n.toString(), 17f, look.text, true).apply { gravity = Gravity.CENTER; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
            lateinit var both: List<View>
            fun show() { value.text = n.toString(); both[0].alpha = if (n > range.first) 1f else 0.4f; both[1].alpha = if (n < range.last) 1f else 0.4f }
            fun button(glyph: String, d: Int) = ImageView(c).apply {
                setImageDrawable(Glyph(glyph, look.text)); setPadding(dpi(16), dpi(16), dpi(16), dpi(16))
                background = ripple(look.press, inside(rect(look.plate, dp(18f)), dpi(6)), inside(rect(-1, dp(18f)), dpi(6)))
                contentDescription = if (d > 0) "More ${title.lowercase()}" else "Fewer ${title.lowercase()}"
                setOnClickListener { if (n + d in range) { n += d; performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); show(); set(n) } }
            }
            both = listOf(button("minus", -1), button("plus", 1))
            r.setPadding(r.paddingLeft, dpi(4), dpi(6), dpi(4))
            r.addView(both[0], LinearLayout.LayoutParams(dpi(48), dpi(48)))
            r.addView(value, LinearLayout.LayoutParams(dpi(28), -2))
            r.addView(both[1], LinearLayout.LayoutParams(dpi(48), dpi(48)))
            show()
        }

        /** The line under the weather at every level that gets one. A level that is switched off is faded. */
        fun airPreview() {
            val c = this@PageActivity
            val v = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(16), dpi(10), dpi(16), dpi(12)) }
            line()
            v.addView(text(c, "How the line looks", 13f, look.muted))
            for ((from, to) in Weather.AIR_LEVELS) {
                val n = Weather.airLine(from, true) ?: continue
                val on = Weather.airLine(from, store.aqiSensitive) != null
                val level = (if (to == null) "$from and up" else "$from to $to") + if (on) "" else ", off"
                val one = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dpi(10), 0, dpi(2)); alpha = if (on) 1f else 0.45f }
                one.addView(noticeLine(c, look, n))
                one.addView(text(c, level, 12f, look.muted).apply { setPadding(dpi(16), dpi(3), 0, 0) })
                v.addView(one)
            }
            box.addView(v, LinearLayout.LayoutParams(-1, -2))
        }

        fun choice(title: String, options: List<String>, at: Int, set: (Int) -> Unit) {
            val c = this@PageActivity
            line()
            val v = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(16), dpi(12), dpi(16), dpi(8)) }
            v.addView(text(c, title, 16f, look.text))
            v.addView(Segments(c, look, options, at, set).apply { contentDescription = title }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(4) })
            box.addView(v, LinearLayout.LayoutParams(-1, -2))
            rows[title] = v
        }

        fun days() {
            val c = this@PageActivity
            val line = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dpi(8), dpi(4), dpi(8), dpi(4)) }
            line()
            val names = listOf(Calendar.MONDAY to "Monday", Calendar.TUESDAY to "Tuesday", Calendar.WEDNESDAY to "Wednesday", Calendar.THURSDAY to "Thursday", Calendar.FRIDAY to "Friday", Calendar.SATURDAY to "Saturday", Calendar.SUNDAY to "Sunday")
            for ((d, n) in names) {
                val slot = FrameLayout(c)
                val t = text(c, n.take(1), 14f, look.text, true).apply { gravity = Gravity.CENTER; contentDescription = n }
                fun mark() {
                    val on = d in store.workDays
                    t.background = inside(rect(if (on) ACCENT else look.plate, dp(19f)), dpi(5))
                    t.setTextColor(if (on) ON_ACCENT else look.sub)
                    t.isSelected = on
                }
                mark()
                t.setOnClickListener { store.workDays = if (d in store.workDays) store.workDays - d else store.workDays + d; store.touchDrawer(); mark() }
                slot.addView(t, FrameLayout.LayoutParams(dpi(48), dpi(48), Gravity.CENTER))
                line.addView(slot, LinearLayout.LayoutParams(0, dpi(48), 1f))
            }
            box.addView(line, LinearLayout.LayoutParams(-1, -2))
        }
    }

    fun card(col: LinearLayout, title: String?, fill: Card.() -> Unit) {
        if (title != null) col.addView(text(this, title, 13f, look.muted, true).apply { setPadding(dpi(16), dpi(14), dpi(8), dpi(8)); isAccessibilityHeading = true })
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = groupBack(); outlineProvider = android.view.ViewOutlineProvider.BACKGROUND; clipToOutline = true }
        Card(box).fill()
        col.addView(box, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dpi(8) })
    }

    /** The surface a group of rows lies on. */
    fun groupBack() = rect(look.group, dp(22f)).apply { setStroke(max(1, dpi(1) / 2), 0x14FFFFFF) }

    fun note(col: LinearLayout, s: String) = col.addView(text(this, s, 13.5f, look.muted).apply { setPadding(dpi(16), dpi(8), dpi(12), dpi(10)); setLineSpacing(0f, 1.1f) })

    fun pill(s: String, tap: () -> Unit) = text(this, s, 14f, ACCENT, true).apply {
        gravity = Gravity.CENTER; minHeight = dpi(48)
        setPadding(dpi(16), 0, dpi(16), 0)
        val gap = dpi(6)
        background = ripple(look.press, Inset(rect(look.plate, dp(18f)), 0, gap), Inset(rect(-1, dp(18f)), 0, gap))
        setOnClickListener { tap() }
    }

    fun clock(min: Int): String {
        val c = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, min / 60); set(Calendar.MINUTE, min % 60) }
        return android.text.format.DateFormat.getTimeFormat(this).format(c.time)
    }

    fun time(at: Int, done: (Int) -> Unit) =
        TimePickerDialog(this, android.R.style.Theme_DeviceDefault_Dialog_Alert, { _, h, m -> done(h * 60 + m) }, at / 60, at % 60, android.text.format.DateFormat.is24HourFormat(this)).show()

}

/** A few choices side by side. The mark slides over to the one that is tapped. */
@android.annotation.SuppressLint("ViewConstructor")
class Segments(ctx: android.content.Context, private val look: Look, options: List<String>, private var at: Int, set: (Int) -> Unit) : LinearLayout(ctx) {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private var spot = at.toFloat()
    private var slide: android.animation.ValueAnimator? = null
    private val cells = options.map { text(ctx, it, 14f, look.text, true).apply { gravity = Gravity.CENTER; minHeight = ctx.dpi(48); setPadding(ctx.dpi(4), ctx.dpi(8), ctx.dpi(4), ctx.dpi(8)) } }

    init {
        orientation = HORIZONTAL; setWillNotDraw(false)
        cells.forEachIndexed { i, t -> addView(t, LayoutParams(0, -1, 1f)); t.setOnClickListener { if (i != at) { t.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); mark(i); set(i) } } }
        colours()
    }

    private fun colours() = cells.forEachIndexed { j, t -> t.setTextColor(if (j == at) look.onAccent else look.sub); t.isSelected = j == at }

    private fun mark(i: Int) {
        val from = if (at < 0) i.toFloat() else spot
        at = i; colours(); slide?.cancel()
        if (Feel.calm) { spot = i.toFloat(); invalidate(); return }
        slide = android.animation.ValueAnimator.ofFloat(from, i.toFloat()).apply { duration = 220; interpolator = Feel.ENTER; addUpdateListener { spot = it.animatedValue as Float; invalidate() }; start() }
    }

    override fun onDraw(c: android.graphics.Canvas) {
        val gap = context.dp(4f); val pad = context.dp(3f); val h = height - 2 * gap
        paint.color = look.plate
        c.drawRoundRect(0f, gap, width.toFloat(), height - gap, h / 2, h / 2, paint)
        if (at < 0) return
        val w = width.toFloat() / cells.size
        paint.color = look.accent
        c.drawRoundRect(spot * w + pad, gap + pad, (spot + 1) * w - pad, height - gap - pad, h / 2 - pad, h / 2 - pad, paint)
    }
}
