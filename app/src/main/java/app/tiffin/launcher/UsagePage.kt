package app.tiffin.launcher

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** What the AI services were used for and what that cost, by day, week, month or year. Reached from the AI page and from AI services. */
class UsageActivity : PageActivity() {
    private var span = Span.MONTH
    private var back = 0
    /** The bar that was tapped, or -1. Everything on the page is then about that bar. */
    private var bar = -1
    /** Whether the bars are money or tokens, or null for whichever says something. */
    private var money: Boolean? = null
    private var whole = false
    private var open: String? = null
    private var grow = true
    private val watcher = { if (!isDestroyed) build() }

    override fun title() = "Usage and cost"

    override fun onCreate(b: android.os.Bundle?) {
        super.onCreate(b)
        span = Span.entries.getOrElse(store.sp.getInt("usageSpan", Span.MONTH.ordinal)) { Span.MONTH }
        Usage.watchers.add(watcher); Usage.load(this)
    }
    override fun onDestroy() { Usage.watchers.remove(watcher); super.onDestroy() }

    private fun day(t: Long): LocalDate = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).toLocalDate()
    private fun go(s: Span = span, b: Int = 0) { span = s; back = b; bar = -1; whole = false; open = null; grow = true; build() }

    override fun fill(col: LinearLayout) {
        val all = Usage.all; val today = LocalDate.now(); val first = all.firstOrNull()?.let { day(it.at) } ?: today
        val w = Window.of(span, back, today, first)
        val mine = all.filter { w.has(it.at) }
        val seen = if (bar >= 0) mine.filter { w.slot(it.at) == bar } else mine

        col.addView(spans(), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dpi(4) })
        col.addView(period(w, first), LinearLayout.LayoutParams(-1, dpi(52)))
        if (all.isEmpty()) {
            card(col, null) { row("Nothing to show yet", "Ask something on the AI page. Each answer is written down here with its model, its size and what it cost.", Glyph("chart", ACCENT)) }
            note(col, HOW)
            return
        }
        hero(col, w, mine, seen, all)
        if (seen.isNotEmpty()) {
            models(col, seen)
            kinds(col, seen)
            latest(col, seen)
        }
        note(col, HOW)
        card(col, null) { link("Clear usage history", "Clear", false) {
            MaterialAlertDialogBuilder(this@UsageActivity).setTitle("Clear usage history?").setMessage("The record of ${all.size} answer${if (all.size == 1) "" else "s"} is removed from this phone. Your chats stay. This can't be undone.")
                .setPositiveButton("Clear") { _, _ -> Usage.clear(this@UsageActivity); go() }.setNegativeButton("Cancel", null).show()
        } }
    }

    private fun spans() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; background = rect(0x17FFFFFF, dp(21f)); setPadding(dpi(3), dpi(3), dpi(3), dpi(3))
        for (s in Span.entries) addView(text(context, s.title, 13.5f, if (s == span) 0xFF0D1B30.toInt() else look.sub, true).apply {
            gravity = Gravity.CENTER; maxLines = 1; isSelected = s == span
            background = if (s == span) rect(ACCENT, dp(18f)) else ripple(look.press, null, rect(-1, dp(18f)))
            setOnClickListener { store.sp.edit().putInt("usageSpan", s.ordinal).apply(); go(s) }
        }, LinearLayout.LayoutParams(0, dpi(38), 1f))
    }

    private fun arrow(label: String, left: Boolean, on: Boolean, tap: () -> Unit) = FrameLayout(this).apply {
        addView(ImageView(context).apply { setImageResource(R.drawable.ic_next); setColorFilter(look.text); imageAlpha = if (on) 255 else 60; if (left) rotation = 180f }, FrameLayout.LayoutParams(dpi(22), dpi(22), Gravity.CENTER))
        contentDescription = label; isEnabled = on
        if (on) { background = ripple(look.press, null, rect(-1, dp(24f))); setOnClickListener { tap() } }
    }

    private fun period(w: Window, first: LocalDate) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        if (span != Span.ALL) addView(arrow("Earlier", true, w.starts.first().toLocalDate() > first) { go(b = back + 1) }, LinearLayout.LayoutParams(dpi(48), dpi(48)))
        addView(text(context, w.title, 15f, look.text, true).apply { gravity = Gravity.CENTER; maxLines = 1 }, LinearLayout.LayoutParams(0, -2, 1f))
        if (span != Span.ALL) addView(arrow("Later", false, back > 0) { go(b = back - 1) }, LinearLayout.LayoutParams(dpi(48), dpi(48)))
    }

    private fun answers(n: Int) = "$n answer${if (n == 1) "" else "s"}"

    /** The total, how it compares, and the bars. */
    private fun hero(col: LinearLayout, w: Window, mine: List<Use>, seen: List<Use>, all: List<Use>) = card(col, null) {
        val c = this@UsageActivity
        val paid = seen.sumOf { it.paid }; val tokens = seen.sumOf { it.tokens }
        val cash = money ?: (mine.isEmpty() || mine.any { it.paid > 0 })
        val v = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(18), dpi(12), dpi(18), dpi(12)) }

        val top = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(text(c, if (bar >= 0) w.name(bar) else if (cash) "Spent" else "Tokens", 13f, withAlpha(look.text, 0xA8), true).apply { maxLines = 1 }, LinearLayout.LayoutParams(0, -2, 1f))
        for ((name, on) in listOf("Cost" to true, "Tokens" to false)) top.addView(text(c, name, 12.5f, if (cash == on) look.text else look.sub, true).apply {
            gravity = Gravity.CENTER; setPadding(dpi(12), 0, dpi(12), 0); isSelected = cash == on
            background = ripple(look.press, if (cash == on) rect(0x24FFFFFF, dp(16f)) else null, rect(-1, dp(16f)))
            setOnClickListener { money = on; grow = true; build() }
        }, LinearLayout.LayoutParams(-2, dpi(40)))
        v.addView(top)

        v.addView(text(c, if (cash) Usage.money(paid) else Usage.count(tokens), 46f, look.text).apply { typeface = Fonts.dot(c); includeFontPadding = false; maxLines = 1; setPadding(0, dpi(4), 0, dpi(4)) })
        val own = if (cash && paid >= 0.01 && store.baseCurrency != "USD") Money.rates(store)?.let { r -> Money.rate(r, "USD", store.baseCurrency) * paid }?.takeIf { it.isFinite() }?.let { "about ${Money.show(store.baseCurrency, it)}" } else null
        v.addView(text(c, listOfNotNull(own, answers(seen.size), if (cash) "${Usage.count(tokens)} tokens" else "${Usage.money(paid)} spent").joinToString("  ·  "), 13f, withAlpha(look.text, 0xB0)))
        if (bar < 0 && cash) versus(w, paid, all)?.let { v.addView(text(c, it, 13f, withAlpha(look.text, 0xB0)).apply { setPadding(0, dpi(4), 0, 0) }) }
        val worth = seen.filter { it.plan }
        if (worth.isNotEmpty()) v.addView(text(c, answers(worth.size) + " on a plan you already pay for" + worth.sumOf { it.spent.cost ?: 0.0 }.let { if (it >= 0.001) ", worth about ${Usage.money(it)} at API prices" else "" }, 13f, ACCENT).apply { setPadding(0, dpi(8), 0, 0); setLineSpacing(0f, 1.12f) })
        val dark = seen.filter { !it.priced && !it.plan }
        if (dark.isNotEmpty()) v.addView(text(c, "What ${answers(dark.size)} from ${dark.map { it.service }.distinct().mapNotNull { Service.of(it)?.title }.joinToString(" and ")} cost isn't known", 13f, withAlpha(look.text, 0xB0)).apply { setPadding(0, dpi(8), 0, 0); setLineSpacing(0f, 1.12f) })

        val sums = DoubleArray(w.starts.size); for (u in mine) sums[w.slot(u.at)] += if (cash) u.paid else u.tokens.toDouble()
        if (sums.any { it > 0 }) {
            val show: (Double) -> String = { if (cash) Usage.money(it).let { m -> if (it < 0.1 && m.length == 6) m.removeSuffix("0") else m } else Usage.count(it.toLong()) }
            v.addView(UsageChart(c, look, sums, List(sums.size) { w.tick(it) }, bar, show, grow) { i -> bar = if (i == bar) -1 else i; open = null; build() }.apply {
                contentDescription = "Bar chart. " + sums.indices.filter { sums[it] > 0 }.joinToString(", ") { "${w.name(it)}: ${show(sums[it])}" }
            }, LinearLayout.LayoutParams(-1, dpi(172)).apply { topMargin = dpi(14) })
        }
        grow = false
        if (bar >= 0) v.addView(pill("Show all of ${w.title}") { bar = -1; open = null; build() }.apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-2, dpi(40)).apply { topMargin = dpi(10); gravity = Gravity.CENTER_HORIZONTAL })
        box.addView(v, LinearLayout.LayoutParams(-1, -2))
    }

    /** Against the stretch before it. One that isn't over yet is held against the same part of the last one. */
    private fun versus(w: Window, paid: Double, all: List<Use>): String? {
        if (span == Span.ALL) return null
        val p = Window.of(span, back + 1, LocalDate.now()); val until = if (back == 0) minOf(p.until, p.from + System.currentTimeMillis() - w.from) else p.until
        val was = all.filter { it.at >= p.from && it.at < until }.sumOf { it.paid }
        if (was < 0.001) return null
        val name = when (span) { Span.DAY -> if (back == 0) "yesterday by now" else "the day before"; Span.WEEK -> "the 7 days before"; Span.MONTH -> if (back == 0) "last month by now" else "the month before"; else -> if (back == 0) "last year by now" else "the year before" }
        val d = paid - was
        return if (abs(d) < 0.001) "The same as $name" else "${Usage.money(abs(d))} ${if (d > 0) "more" else "less"} than $name"
    }

    private fun models(col: LinearLayout, seen: List<Use>) = card(col, "Models") {
        val sets = seen.groupBy { "${it.service}|${it.model}|${it.plan}" }.toList().sortedWith(compareByDescending<Pair<String, List<Use>>> { (_, l) -> l.sumOf { it.paid } }.thenByDescending { (_, l) -> l.sumOf { it.tokens } })
        val cash = seen.any { it.paid > 0 }
        fun size(l: List<Use>) = if (cash) l.sumOf { it.paid } else l.sumOf { it.tokens }.toDouble()
        val top = sets.maxOf { size(it.second) }
        for ((key, l) in sets) {
            val u = l.last(); val s = Service.of(u.service); val paid = l.sumOf { it.paid }
            val r = row(u.name, listOf(answers(l.size), if (l.any { it.tokens > 0 }) "${Usage.count(l.sumOf { it.tokens })} tokens" else s?.title ?: "").joinToString("  ·  "), s?.let { MarkDrawable(it) })
            r.addView(text(this@UsageActivity, if (u.plan) "In plan" else if (l.none { it.priced }) "Not known" else Usage.money(paid), 15.5f, if (u.plan || l.none { it.priced }) look.sub else look.text, true).apply { setPadding(0, 0, dpi(4), 0) })
            r.background = ripple(look.press, null, rect(-1, dp(22f)))
            r.setOnClickListener { open = if (open == key) null else key; build() }
            val part = if (top > 0) (size(l) / top).toFloat() else 0f
            if (part > 0) {
                val track = LinearLayout(this@UsageActivity).apply { background = rect(0x14FFFFFF, dp(2f)); weightSum = 1f; addView(View(context).apply { background = rect(ACCENT, dp(2f)) }, LinearLayout.LayoutParams(0, -1, maxOf(part, 0.015f))) }
                box.addView(track, LinearLayout.LayoutParams(-1, dpi(4)).apply { marginStart = dpi(70); marginEnd = dpi(18); bottomMargin = dpi(10) })
            }
            if (open == key) detail(l)
        }
    }

    private fun Card.detail(l: List<Use>) {
        val c = this@UsageActivity
        val v = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(70), 0, dpi(18), dpi(12)) }
        fun line(a: String, b: String) = v.addView(LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dpi(4), 0, dpi(4)); addView(text(c, a, 13f, look.sub), LinearLayout.LayoutParams(0, -2, 1f)); addView(text(c, b, 13f, look.text)) })
        val kept = l.sumOf { it.spent.cached }
        line("Read", "${Usage.count(l.sumOf { it.tokens - it.spent.out })} tokens")
        if (kept > 0) line("Of which cached, for less", "${Usage.count(kept)} tokens")
        line("Written, with thinking", "${Usage.count(l.sumOf { it.spent.out })} tokens")
        l.sumOf { it.spent.searches }.let { if (it > 0) line("Web searches", "$it") }
        l.filter { it.priced }.let { p -> if (p.isNotEmpty() && p.sumOf { it.spent.cost!! } > 0) line(if (l.first().plan) "Worth per answer" else "Average per answer", Usage.money(p.sumOf { it.spent.cost!! } / p.size)) }
        line("Cost", if (l.first().plan) "In your plan" else if (l.none { it.priced }) "Not reported" else if (l.all { it.sure == Use.Sure.SAID }) "As billed" else "Worked out from list prices")
        box.addView(v, LinearLayout.LayoutParams(-1, -2))
    }

    private fun kinds(col: LinearLayout, seen: List<Use>) {
        val by = seen.groupBy { it.kind }
        if (by.size < 2) return
        card(col, "What for") { for (k in Use.Kind.entries) by[k]?.let { l -> row(k.title, answers(l.size)).addView(text(this@UsageActivity, l.sumOf { it.paid }.let { Usage.money(it) }, 15.5f, look.text, true).apply { setPadding(0, 0, dpi(4), 0) }) } }
    }

    private fun latest(col: LinearLayout, seen: List<Use>) = card(col, "Latest answers") {
        val f = DateTimeFormatter.ofPattern("d MMM"); val h = DateTimeFormatter.ofPattern("HH:mm"); val today = LocalDate.now()
        val l = seen.asReversed()
        for (u in l.take(if (whole) 200 else 5)) {
            val t = Instant.ofEpochMilli(u.at).atZone(ZoneId.systemDefault())
            val sub = listOf((if (t.toLocalDate() == today) "" else t.format(f) + ", ") + t.format(h), when (u.kind) { Use.Kind.CHAT -> ""; Use.Kind.COMBINE -> "Combined"; Use.Kind.CREATE -> "Created"; Use.Kind.DICTATE -> "Dictated" }, if (u.tokens > 0) "${Usage.count(u.tokens)} tokens" else "",
                u.spent.searches.let { if (it == 0) "" else "$it search${if (it == 1) "" else "es"}" }).filter { it.isNotEmpty() }.joinToString("  ·  ")
            row(u.name, sub, Service.of(u.service)?.let { MarkDrawable(it) }).addView(text(this@UsageActivity, bill(u.plan, u.spent.cost), 14.5f, if (u.plan) look.sub else look.text).apply { setPadding(0, 0, dpi(4), 0) })
        }
        if (l.size > 5 && !whole) link("Show more", "${l.size - 5} more", false) { whole = true; build() }
    }

    companion object {
        private const val HOW = "Grok, Perplexity and OpenRouter say what each answer cost. For the others AI Launcher counts the tokens and searches they report at today's list price, so your bill can differ a little, for example because of free allowances. " +
            "Questions opened in a sheet aren't counted. This record stays on this phone and never holds what you asked."
        fun bill(plan: Boolean, cost: Double?) = if (plan) "In plan" else if (cost == null) "Not known" else Usage.money(cost)
    }
}

/** Bars over time, one colour, with a line at the top and in the middle. A tap or a slide along them picks one. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class UsageChart(ctx: Context, look: Look, private val sums: DoubleArray, private val ticks: List<String?>, private val bar: Int, private val show: (Double) -> String, grow: Boolean, private val pick: (Int) -> Unit) : View(ctx) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grid = Paint().apply { color = 0x1FFFFFFF; strokeWidth = ctx.dp(1f) }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(look.text, 0x99); textSize = ctx.dp(11f) * ctx.resources.configuration.fontScale.coerceAtMost(1.3f) }
    private val path = Path()
    private val most = nice(sums.max())
    private var up = 1f
    private var at = -1

    init {
        if (grow && ValueAnimator.areAnimatorsEnabled()) { up = 0f; ValueAnimator.ofFloat(0f, 1f).apply { duration = 420; interpolator = DecelerateInterpolator(1.8f); addUpdateListener { up = it.animatedValue as Float; invalidate() } }.start() }
    }

    private val side get() = maxOf(words.measureText(show(most)), words.measureText(show(most / 2))) + context.dp(8f)
    private val slot get() = (width - side) / sums.size

    override fun onDraw(c: Canvas) {
        val low = height - words.textSize - context.dp(8f); val high = words.textSize * 0.5f + context.dp(2f); val right = width - side; val r = context.dp(4f)
        for (k in 0..2) { val y = low + (high - low) * k / 2; c.drawLine(0f, y, right, y, grid); if (k > 0) c.drawText(show(most * k / 2), right + context.dp(8f), y + words.textSize * 0.36f, words) }
        val wide = minOf(slot - context.dp(2f), slot * 0.72f + 1, context.dp(26f))
        for (i in sums.indices) {
            val x = slot * (i + 0.5f)
            if (sums[i] > 0) {
                val h = maxOf(((low - high) * (sums[i] / most)).toFloat(), context.dp(2f)) * up; val e = minOf(r, wide / 2, h)
                fill.color = if (bar < 0 || bar == i) ACCENT else withAlpha(ACCENT, 0x55)
                path.rewind(); path.addRoundRect(x - wide / 2, low - h, x + wide / 2, low, floatArrayOf(e, e, e, e, 0f, 0f, 0f, 0f), Path.Direction.CW)
                c.drawPath(path, fill)
            }
            ticks[i]?.let { t -> val w = words.measureText(t); c.drawText(t, (x - w / 2).coerceIn(0f, width - w), height - context.dp(2f), words) }
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> at = -1
            MotionEvent.ACTION_UP -> {
                // The finger is wider than a bar, so the nearest one that has something counts.
                val x = e.x / slot - 0.5f
                at = sums.indices.filter { sums[it] > 0 }.minByOrNull { abs(it - x) } ?: -1
                if (at >= 0) { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); pick(at) }
            }
        }
        return true
    }

    companion object {
        /** The next round number up. */
        fun nice(d: Double): Double { if (d <= 0) return 1.0; val p = 10.0.pow(floor(log10(d))); val m = d / p; return p * listOf(1, 2, 3, 4, 6, 8, 10).first { m <= it + 1e-7 } }
    }
}
