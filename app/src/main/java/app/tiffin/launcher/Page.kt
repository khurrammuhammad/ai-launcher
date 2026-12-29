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
import com.google.android.material.materialswitch.MaterialSwitch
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
        window.setDecorFitsSystemWindows(false)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(getColor(R.color.settings_bg)) }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bar.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_back)
            setColorFilter(look.text, PorterDuff.Mode.SRC_IN)
            setPadding(dpi(12), dpi(12), dpi(12), dpi(12))
            contentDescription = "Back"
            background = ripple(look.press, null, rect(-1, dp(24f)))
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dpi(48), dpi(48)))
        bar.addView(text(this, title(), 22f, look.text, true).apply { setPadding(dpi(6), 0, 0, 0) })
        root.addView(bar, LinearLayout.LayoutParams(-1, dpi(60)).apply { marginStart = dpi(6) })
        body = FrameLayout(this)
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        root.setOnApplyWindowInsetsListener { _, i ->
            val s = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val k = i.getInsets(WindowInsets.Type.ime())
            root.setPadding(0, s.top, 0, 0)
            body.setPadding(0, 0, 0, max(0, k.bottom))
            bottom = s.bottom
            pad()
            WindowInsets.CONSUMED
        }
        setContentView(root)
    }

    protected var bottom = 0
    protected var scroller: ViewGroup? = null
    protected fun pad() { scroller?.let { it.setPadding(it.paddingLeft, it.paddingTop, it.paddingRight, bottom + dpi(24)) } }

    /** Pages are rebuilt on return so counts such as "2 hidden" stay right. */
    override fun onResume() { super.onResume(); if (stale()) build() }
    protected open fun stale() = true

    fun build() {
        val y = scroller?.scrollY ?: 0
        body.removeAllViews()
        if (fillBody()) { pad(); return }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val sv = ScrollView(this).apply { clipToPadding = false; overScrollMode = View.OVER_SCROLL_NEVER; setPadding(dpi(14), dpi(4), dpi(14), 0); addView(col) }
        scroller = sv
        // On an unfolded phone the cards stay as wide as a page is comfortable to read.
        val room = resources.configuration.screenWidthDp
        body.addView(sv, FrameLayout.LayoutParams(if (room > 620) dpi(560) else -1, -1, Gravity.CENTER_HORIZONTAL))
        fill(col)
        pad()
        if (y > 0) sv.post { sv.scrollTo(0, y) }
    }

    // ---- building blocks

    inner class Card(val box: LinearLayout) {
        fun row(title: String, sub: String?, icon: android.graphics.drawable.Drawable? = null): LinearLayout {
            val c = this@PageActivity
            val r = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dpi(62); setPadding(dpi(18), dpi(10), dpi(14), dpi(10)) }
            if (icon != null) r.addView(ImageView(c).apply { setImageDrawable(icon) }, LinearLayout.LayoutParams(dpi(38), dpi(38)).apply { marginEnd = dpi(14) })
            val t = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
            t.addView(text(c, title, 16f, look.text))
            if (sub != null) t.addView(text(c, sub, 12.5f, withAlpha(look.text, 0xA0)), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dpi(2) })
            r.addView(t, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dpi(10) })
            box.addView(r, LinearLayout.LayoutParams(-1, -2))
            return r
        }

        fun toggle(title: String, sub: String?, on: Boolean, set: (Boolean) -> Unit) {
            val r = row(title, sub)
            val s: CompoundButton = MaterialSwitch(this@PageActivity).apply { isChecked = on; contentDescription = title; setOnCheckedChangeListener { _, c -> set(c) } }
            r.addView(s)
            r.background = ripple(look.press, null, rect(-1, dp(22f)))
            r.setOnClickListener { s.toggle() }
        }

        fun link(title: String, value: String, arrow: Boolean = true, tap: () -> Unit) {
            val r = if (arrow) row(title, value) else row(title, null)
            if (arrow) r.addView(ImageView(this@PageActivity).apply { setImageResource(R.drawable.ic_next); setColorFilter(look.sub, PorterDuff.Mode.SRC_IN) }, LinearLayout.LayoutParams(dpi(22), dpi(22)))
            else r.addView(text(this@PageActivity, value, 16f, ACCENT, true).apply { setPadding(0, 0, dpi(6), 0) })
            r.background = ripple(look.press, null, rect(-1, dp(22f)))
            r.setOnClickListener { tap() }
        }

        fun stepper(title: String, sub: String, start: Int, range: IntRange, set: (Int) -> Unit) {
            val c = this@PageActivity
            val r = row(title, sub)
            var n = start
            val value = text(c, n.toString(), 18f, look.text, true).apply { gravity = Gravity.CENTER; typeface = Fonts.dot(c) }
            fun button(s: String, d: Int) = text(c, s, 20f, look.text, true).apply {
                gravity = Gravity.CENTER
                background = ripple(look.press, rect(0x1FFFFFFF, dp(19f)))
                contentDescription = if (d > 0) "More ${title.lowercase()}" else "Fewer ${title.lowercase()}"
                setOnClickListener { if (n + d in range) { n += d; value.text = n.toString(); set(n) } }
            }
            r.addView(button("−", -1), LinearLayout.LayoutParams(dpi(38), dpi(38)))
            r.addView(value, LinearLayout.LayoutParams(dpi(40), -2))
            r.addView(button("+", 1), LinearLayout.LayoutParams(dpi(38), dpi(38)))
        }

        /** The line under the weather at every level that gets one. A level that is switched off is faded. */
        fun airPreview() {
            val c = this@PageActivity
            val v = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(18), dpi(4), dpi(18), dpi(6)) }
            v.addView(text(c, "How the line looks", 13f, withAlpha(look.text, 0x99)))
            for ((from, to) in Weather.AIR_LEVELS) {
                val n = Weather.airLine(from, true) ?: continue
                val on = Weather.airLine(from, store.aqiSensitive) != null
                val level = (if (to == null) "$from and up" else "$from to $to") + if (on) "" else ", off"
                val one = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dpi(10), 0, dpi(2)); alpha = if (on) 1f else 0.45f }
                one.addView(noticeLine(c, look, n))
                one.addView(text(c, level, 12f, withAlpha(look.text, 0x99)).apply { setPadding(dpi(16), dpi(3), 0, 0) })
                v.addView(one)
            }
            box.addView(v, LinearLayout.LayoutParams(-1, -2))
        }

        fun choice(title: String, options: List<String>, at: Int, set: (Int) -> Unit) {
            val c = this@PageActivity
            val v = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(18), dpi(12), dpi(18), dpi(12)) }
            v.addView(text(c, title, 16f, look.text))
            val track = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; background = rect(0x17FFFFFF, dp(20f)); setPadding(dpi(3), dpi(3), dpi(3), dpi(3)) }
            val cells = options.map { text(c, it, 14f, look.text, true).apply { gravity = Gravity.CENTER } }
            fun mark(i: Int) = cells.forEachIndexed { j, t ->
                t.background = if (i == j) rect(ACCENT, dp(17f)) else null
                t.setTextColor(if (i == j) 0xFF0D1B30.toInt() else look.sub)
                t.isSelected = i == j
            }
            cells.forEachIndexed { i, t -> track.addView(t, LinearLayout.LayoutParams(0, dpi(34), 1f)); t.setOnClickListener { mark(i); set(i) } }
            mark(at)
            v.addView(track, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(10) })
            box.addView(v, LinearLayout.LayoutParams(-1, -2))
        }

        fun days() {
            val c = this@PageActivity
            val line = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dpi(14), dpi(6), dpi(14), dpi(8)) }
            val names = listOf(Calendar.MONDAY to "Monday", Calendar.TUESDAY to "Tuesday", Calendar.WEDNESDAY to "Wednesday", Calendar.THURSDAY to "Thursday", Calendar.FRIDAY to "Friday", Calendar.SATURDAY to "Saturday", Calendar.SUNDAY to "Sunday")
            for ((d, n) in names) {
                val slot = FrameLayout(c)
                val t = text(c, n.take(1), 14f, look.text, true).apply { gravity = Gravity.CENTER; contentDescription = n }
                fun mark() {
                    val on = d in store.workDays
                    t.background = rect(if (on) ACCENT else 0x1FFFFFFF, dp(19f))
                    t.setTextColor(if (on) 0xFF0D1B30.toInt() else look.sub)
                    t.isSelected = on
                }
                mark()
                t.setOnClickListener { store.workDays = if (d in store.workDays) store.workDays - d else store.workDays + d; store.touchDrawer(); mark() }
                slot.addView(t, FrameLayout.LayoutParams(dpi(38), dpi(38), Gravity.CENTER))
                line.addView(slot, LinearLayout.LayoutParams(0, dpi(44), 1f))
            }
            box.addView(line, LinearLayout.LayoutParams(-1, -2))
        }
    }

    fun card(col: LinearLayout, title: String?, fill: Card.() -> Unit) {
        if (title != null) col.addView(text(this, title, 13f, withAlpha(look.text, 0xA0), true).apply { setPadding(dpi(8), dpi(12), 0, dpi(8)) })
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = GlassDrawable(look, dp(24f), false, dp(1f)); setPadding(0, dpi(4), 0, dpi(4)); clipToOutline = false }
        Card(box).fill()
        col.addView(box, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dpi(8) })
    }

    fun note(col: LinearLayout, s: String) = col.addView(text(this, s, 14f, look.sub).apply { setPadding(dpi(8), dpi(10), dpi(8), dpi(10)) })

    fun pill(s: String, tap: () -> Unit) = text(this, s, 14f, ACCENT, true).apply {
        setPadding(dpi(16), dpi(9), dpi(16), dpi(9))
        background = ripple(look.press, rect(0x1FFFFFFF, dp(19f)))
        setOnClickListener { tap() }
    }

    fun clock(min: Int): String {
        val c = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, min / 60); set(Calendar.MINUTE, min % 60) }
        return android.text.format.DateFormat.getTimeFormat(this).format(c.time)
    }

    fun time(at: Int, done: (Int) -> Unit) =
        TimePickerDialog(this, android.R.style.Theme_DeviceDefault_Dialog_Alert, { _, h, m -> done(h * 60 + m) }, at / 60, at % 60, android.text.format.DateFormat.is24HourFormat(this)).show()

}
