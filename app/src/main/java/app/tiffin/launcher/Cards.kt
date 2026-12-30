package app.tiffin.launcher

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.Spannable
import android.text.SpannableString
import android.text.TextUtils
import android.text.style.StrikethroughSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Everything a card can be. A card is data only: nothing in it is ever run or loaded. */
enum class CardKind(val id: String, val title: String, val about: String, val glyph: String, val sx: Int, val sy: Int, val example: String) {
    TODAY("today", "Today", "Weather ahead, next alarm and screen time in a sentence", "sun", 6, 2, "my day at a glance"),
    COUNTDOWN("countdown", "Countdown", "Days until something, or since", "glass", 3, 2, "countdown to New Year"),
    LIST("list", "Checklist", "Tick things off right on the home screen", "check", 3, 3, "shopping list: milk, eggs, bread"),
    CLOCKS("clocks", "World clock", "The time in up to four places", "clock", 3, 2, "time in London and Tokyo"),
    HABIT("habit", "Habit", "One tap a day, and a streak to keep", "bolt", 3, 2, "track reading every day"),
    NOTE("note", "Note", "A few lines you want in sight", "note", 3, 2, "note: call the plumber"),
    PROMPT("prompt", "AI button", "One tap asks your question again", "spark", 3, 1, "button that asks for a dinner idea"),
    WEATHER("weather", "Weather", "Now and the hours ahead", "sun", 3, 2, "weather"),
    RATES("rates", "Exchange rate", "An amount in other currencies", "swap", 3, 2, "100 usd to eur and gbp"),
    PROGRESS("progress", "Progress", "How far along the year, month or a stretch of your own is", "chart", 3, 2, "year progress"),
    /** Shows a watch. The card only knows its number; everything else is in [Watches]. */
    WATCH("watch", "AI Watch", "Something to keep an eye on", "watch", 3, 2, "tell me when 1 USD is above 0.95 EUR");
    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } }
}

val CARD_COLOURS = listOf(0 to "Glass", 0xFF4C7DFF.toInt() to "Blue", 0xFF23A26D.toInt() to "Green", 0xFFE0922F.toInt() to "Amber", 0xFFE5604D.toInt() to "Coral", 0xFF9A62E8.toInt() to "Violet")

/** What a card shows. Only the fields its kind uses are kept. */
class CardSpec(val kind: CardKind) {
    var title = ""
    var colour = 0
    /** Countdown: a day, or a day and time. Progress: the end of a stretch. */
    var date = ""
    /** Progress: where the stretch starts, or "year", "month" or "day". */
    var from = ""
    var yearly = false
    var text = ""
    var zones: List<Pair<String, String>> = emptyList()
    var items: List<Pair<String, Boolean>> = emptyList()
    var amount = 1.0
    var base = ""
    var to: List<String> = emptyList()
    /** Habit: the days it was done, as day numbers. */
    var days: Set<Long> = emptySet()

    fun toJson(): String = JSONObject().apply {
        put("k", kind.id); put("t", title); put("c", colour)
        when (kind) {
            CardKind.COUNTDOWN -> { put("d", date); put("y", yearly) }
            CardKind.PROGRESS -> { put("d", date); put("f", from) }
            CardKind.LIST -> put("i", JSONArray().also { a -> items.forEach { a.put(JSONArray().put(it.first).put(it.second)) } })
            CardKind.CLOCKS -> put("z", JSONArray().also { a -> zones.forEach { a.put(JSONArray().put(it.first).put(it.second)) } })
            CardKind.NOTE, CardKind.PROMPT, CardKind.WATCH -> put("x", text)
            CardKind.RATES -> { put("a", amount); put("b", base); put("to", JSONArray(to)) }
            CardKind.HABIT -> put("n", JSONArray(days.sorted().takeLast(400)))
            else -> {}
        }
    }.toString()

    fun copy(): CardSpec = from(toJson())!!

    /** Why this can't be shown yet, or null when it is complete. */
    fun missing(): String? = when (kind) {
        CardKind.COUNTDOWN -> if (Dates.parse(date) == null) "Choose a date" else null
        CardKind.LIST -> if (items.isEmpty()) "Add something to the list" else null
        CardKind.CLOCKS -> if (zones.isEmpty()) "Add a place" else null
        CardKind.HABIT -> if (title.isBlank()) "Give it a name" else null
        CardKind.NOTE -> if (text.isBlank()) "Write something" else null
        CardKind.PROMPT -> if (text.isBlank()) "Write what to ask" else null
        CardKind.RATES -> if (base.isEmpty() || to.isEmpty()) "Choose the currencies" else null
        CardKind.WATCH -> if (text.isBlank()) "Choose what to watch" else null
        CardKind.PROGRESS -> if (from in SPANS || (Dates.parse(from) != null && Dates.parse(date) != null && Dates.parse(from)!! < Dates.parse(date)!!)) null else "Choose a start and a later end"
        else -> null
    }

    fun name() = title.ifBlank { kind.title }

    companion object {
        val SPANS = listOf("year", "month", "week", "day")

        /** Reads a card, and leaves out anything that isn't what it should be. */
        fun from(s: String?): CardSpec? = try {
            val o = JSONObject(s ?: "")
            CardKind.of(o.optString("k"))?.let { k ->
                CardSpec(k).apply {
                    title = o.optString("t").take(80)
                    colour = o.optInt("c").coerceIn(0, CARD_COLOURS.size - 1)
                    date = o.optString("d"); from = o.optString("f"); yearly = o.optBoolean("y"); text = o.optString("x").take(4000)
                    zones = pairs(o.optJSONArray("z")) { a -> a.getString(1).takeIf { zone(it) != null }?.let { a.getString(0).take(40) to it } }.take(4)
                    items = pairs(o.optJSONArray("i")) { a -> a.getString(0).take(200) to a.optBoolean(1) }.take(60)
                    amount = o.optDouble("a", 1.0).takeIf { it.isFinite() } ?: 1.0
                    base = o.optString("b"); to = o.optJSONArray("to")?.let { a -> List(a.length()) { a.getString(it) } }?.take(6) ?: emptyList()
                    days = o.optJSONArray("n")?.let { a -> List(a.length()) { a.getLong(it) } }?.toSet() ?: emptySet()
                }
            }
        } catch (_: Exception) { null }

        private fun <T> pairs(a: JSONArray?, f: (JSONArray) -> T?): List<T> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { f(a.getJSONArray(it)) }
        fun zone(id: String): ZoneId? = try { ZoneId.of(id) } catch (_: Exception) { null }
    }
}

/** Reads dates the way cards keep them: 2027-01-31 or 2027-01-31T18:30. */
object Dates {
    fun parse(s: String): LocalDateTime? = try { if (s.contains('T')) LocalDateTime.parse(s) else LocalDate.parse(s).atStartOfDay() } catch (_: Exception) { null }
    fun hasTime(s: String) = s.contains('T')
    /** The day meant now: a yearly one moves on to the next time it comes round. */
    fun next(spec: CardSpec, now: LocalDate): LocalDateTime? {
        val d = parse(spec.date) ?: return null
        if (!spec.yearly) return d
        // 29 February falls on the 28th in other years.
        var n = d.withYear(now.year)
        if (n.toLocalDate() < now) n = d.withYear(now.year + 1)
        return n
    }
    fun long(d: LocalDateTime, year: Boolean): String = d.format(DateTimeFormatter.ofPattern(if (year) "EEE d MMM yyyy" else "EEE d MMM", Locale.getDefault()))
}

/** A frame that knows when it is held, even while something inside it can be tapped. */
open class HoldFrame(ctx: Context) : FrameLayout(ctx) {
    var onLong: (() -> Unit)? = null
    private var fired = false
    private var dx = 0f
    private var dy = 0f
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val lp = Runnable { if (onLong != null) { fired = true; onLong?.invoke() } }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { fired = false; dx = ev.x; dy = ev.y; postDelayed(lp, ViewConfiguration.getLongPressTimeout().toLong()) }
            MotionEvent.ACTION_MOVE -> if (abs(ev.x - dx) > slop || abs(ev.y - dy) > slop) removeCallbacks(lp)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(lp)
        }
        return fired
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_MOVE && (abs(ev.x - dx) > slop || abs(ev.y - dy) > slop)) removeCallbacks(lp)
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) removeCallbacks(lp)
        if (fired) { isPressed = false; return true }
        return super.onTouchEvent(ev)
    }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(lp) }
}

/** Rows that don't fit are left out whole, never cut in half. */
class FitColumn(ctx: Context) : LinearLayout(ctx) {
    init { orientation = VERTICAL }
    override fun onLayout(c: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(c, l, t, r, b)
        // Centred, a list that is too long would start above the top.
        val over = if (childCount > 0) minOf(0, getChildAt(0).top) else 0
        if (over < 0) for (i in 0 until childCount) getChildAt(i).offsetTopAndBottom(-over)
        for (i in 0 until childCount) getChildAt(i).let { it.visibility = if (it.bottom <= b - t + 1) VISIBLE else INVISIBLE }
    }
}

/** Text that ends in dots where its box ends. */
class FitText(ctx: Context) : TextView(ctx) {
    override fun onLayout(c: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(c, l, t, r, b)
        val n = max(1, (b - t) / max(1, lineHeight))
        if (n != maxLines) post { maxLines = n }
    }
}

/** A thick rounded bar. */
class Meter(ctx: Context, private val ink: Int, private val frac: Float) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        val h = height.toFloat()
        p.color = withAlpha(ink, 0x33); c.drawRoundRect(0f, 0f, width.toFloat(), h, h / 2, h / 2, p)
        p.color = ink; c.drawRoundRect(0f, 0f, max(h, width * frac.coerceIn(0f, 1f)), h, h / 2, h / 2, p)
    }
}

/** One of AI Launcher's own cards, drawn from its [CardSpec]. */
@SuppressLint("ViewConstructor")
class CardView(ctx: Context, private val store: Store, private var look: Look) : HoldFrame(ctx) {
    interface Host { fun onCardTap(v: CardView, spec: CardSpec); fun onCardChanged(v: CardView, spec: CardSpec) }
    var host: Host? = null
    var spec: CardSpec = CardSpec(CardKind.NOTE)
        private set
    private var sx = 3
    private var sy = 2
    private var shown = ""
    /** Two rows can be too low for three lines of text on a full page. */
    private val low get() = sy > 1 && height in 1 until context.dpi(106)
    private val body = FrameLayout(ctx)
    private val ink get() = look.text
    private val sub get() = withAlpha(look.text, 0xBE)

    init {
        addView(body, LayoutParams(-1, -1))
        isClickable = true
        setOnClickListener { tap() }
    }

    private fun tap() {
        if (spec.kind == CardKind.HABIT) {
            val today = LocalDate.now().toEpochDay()
            spec.days = if (today in spec.days) spec.days - today else spec.days + today
            performHapticFeedback(if (today in spec.days) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.CLOCK_TICK)
            changed()
        } else host?.onCardTap(this, spec)
    }

    private fun changed() { draw(); host?.onCardChanged(this, spec) }

    override fun setPressed(pressed: Boolean) { val was = isPressed; super.setPressed(pressed); if (was != pressed) pressShrink(pressed) }

    fun applyLook(l: Look) { look = l; shown = ""; bind(spec, sx, sy) }

    fun bind(s: CardSpec, w: Int, h: Int) { spec = s; sx = w; sy = h; draw() }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) { super.onSizeChanged(w, h, oldW, oldH); post { draw() } }

    /** Time moves on: draws again when something on the card reads differently now. */
    fun tick() = draw()

    /** What is on screen, so the same thing is never drawn twice. */
    private fun state(): String {
        val now = LocalDateTime.now()
        val time = when (spec.kind) {
            CardKind.COUNTDOWN -> if (Dates.hasTime(spec.date)) now.truncatedTo(ChronoUnit.MINUTES) else now.toLocalDate()
            CardKind.CLOCKS -> now.truncatedTo(ChronoUnit.MINUTES)
            CardKind.HABIT, CardKind.PROGRESS -> now.truncatedTo(ChronoUnit.HOURS)
            CardKind.TODAY -> now.truncatedTo(ChronoUnit.HOURS).toString() + now.minute / 5 + store.weatherJson?.hashCode()
            CardKind.WEATHER -> now.truncatedTo(ChronoUnit.HOURS).toString() + store.weatherJson?.hashCode()
            CardKind.RATES -> store.ratesTs
            CardKind.WATCH -> "${Watches.version}|${System.currentTimeMillis() / 60_000}|$width|$height"
            else -> ""
        }
        return "${spec.toJson()}|$sx|$sy|$low|${look.light}|$time|${android.text.format.DateFormat.is24HourFormat(context)}"
    }

    private fun draw() {
        val now = state()
        if (now == shown) return
        shown = now
        val r = context.dp(22f)
        val tint = CARD_COLOURS[spec.colour].first
        background = if (tint == 0) GlassDrawable(look, r) else LayerDrawable(arrayOf(
            GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(withAlpha(tint, 0xB8), withAlpha(tint, 0x66))).apply { cornerRadius = r }, GlassDrawable(look, r)))
        body.removeAllViews()
        val pad = context.dpi(if (sy == 1) 10 else 14)
        body.setPadding(context.dpi(14), pad, context.dpi(14), pad)
        when (spec.kind) {
            CardKind.COUNTDOWN -> countdown(); CardKind.LIST -> list(); CardKind.CLOCKS -> clocks(); CardKind.HABIT -> habit()
            CardKind.NOTE -> note(); CardKind.PROMPT -> prompt(); CardKind.WEATHER -> weather(); CardKind.RATES -> rates()
            CardKind.PROGRESS -> progress(); CardKind.TODAY -> today(); CardKind.WATCH -> watch()
        }
    }

    // ---- parts

    private fun t(s: CharSequence, sp: Float, color: Int = ink, bold: Boolean = false, lines: Int = 1) = text(context, s, sp, color, bold).apply { maxLines = lines; ellipsize = TextUtils.TruncateAt.END; softShadow(look) }
    private fun dot(s: String, sp: Float, color: Int = ink) = t(s, sp, color).apply { typeface = Fonts.dot(context); ellipsize = null }
    /** As big as its box allows. */
    private fun big(s: String, most: Int) = dot(s, 20f).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.START; setAutoSizeTextTypeUniformWithConfiguration(12, most, 1, TypedValue.COMPLEX_UNIT_SP) }
    private fun column(f: LinearLayout.() -> Unit) = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; f() }.also { body.addView(it, LayoutParams(-1, -1)) }
    private fun line(f: LinearLayout.() -> Unit) = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; f() }
    private val fill get() = LinearLayout.LayoutParams(-1, 0, 1f)
    private val wide get() = LinearLayout.LayoutParams(0, -2, 1f)
    private fun head(s: String, end: String? = null) = line {
        addView(ImageView(context).apply { setImageDrawable(Glyph(spec.kind.glyph, sub)) }, LinearLayout.LayoutParams(context.dpi(15), context.dpi(15)).apply { marginEnd = context.dpi(7) })
        addView(t(s, 13f, sub, true), wide)
        if (end != null) addView(dot(end, 13f, sub))
    }
    private fun say(s: String) { contentDescription = s }

    private fun time(z: ZonedDateTime): String = z.format(DateTimeFormatter.ofPattern(if (android.text.format.DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a", Locale.getDefault()))

    // ---- one for each kind

    private fun countdown() {
        val now = LocalDateTime.now()
        val at = Dates.next(spec, now.toLocalDate())
        if (at == null) { empty("Choose a date"); return }
        val days = ChronoUnit.DAYS.between(now.toLocalDate(), at.toLocalDate())
        val mins = ChronoUnit.MINUTES.between(now, at)
        val soon = Dates.hasTime(spec.date) && mins in 0 until 24 * 60
        val number = if (soon) "${mins / 60}h ${(mins % 60).toString().padStart(2, '0')}m" else if (days == 0L) "Today" else "${abs(days)}"
        val unit = if (soon) "to go" else if (days == 0L) "" else (if (abs(days) == 1L) "day " else "days ") + if (days > 0) "to go" else "ago"
        val whenText = Dates.long(at, at.year != now.year)
        say("${spec.name()}: $number $unit, $whenText")
        if (sy == 1) { body.addView(line { addView(big(number, 30), LinearLayout.LayoutParams(-2, -1).apply { marginEnd = context.dpi(10) }); addView(t("${spec.name()} · $unit", 13f, sub, lines = 2), wide) }, LayoutParams(-1, -1)); return }
        column {
            addView(head(spec.name()))
            addView(big(number, if (sx >= 3) 64 else 44), fill)
            addView(t(if (sx >= 3) listOf(unit, whenText).filter { it.isNotEmpty() }.joinToString(" · ") else unit.ifEmpty { whenText }, 12.5f, sub))
        }
    }

    private fun list() {
        val done = spec.items.count { it.second }
        say("${spec.name()}, $done of ${spec.items.size} done")
        column {
            addView(head(spec.name(), "$done/${spec.items.size}"))
            if (sy == 1) { addView(t(spec.items.filter { !it.second }.joinToString(", ") { it.first }.ifEmpty { "All done" }, 13f, ink), fill); return@column }
            addView(FitColumn(context).apply {
                // What is left comes first, and what is done sinks to the bottom.
                for ((i, it) in spec.items.withIndex().sortedBy { it.value.second }) addView(line {
                    addView(ImageView(context).apply { setImageDrawable(Glyph(if (it.second) "done" else "ring", if (it.second) sub else ink)) }, LinearLayout.LayoutParams(context.dpi(20), context.dpi(20)).apply { marginEnd = context.dpi(9) })
                    val s = SpannableString(it.first)
                    if (it.second) s.setSpan(StrikethroughSpan(), 0, s.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    addView(t(s, 14.5f, if (it.second) sub else ink), wide)
                    background = ripple(look.text, null, rect(-1, context.dp(12f)))
                    contentDescription = it.first + if (it.second) ", done" else ", not done"
                    setOnClickListener { v ->
                        v.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        spec.items = spec.items.mapIndexed { j, x -> if (j == i) x.first to !x.second else x }
                        changed()
                    }
                }, LinearLayout.LayoutParams(-1, context.dpi(36)))
            }, fill.apply { topMargin = context.dpi(4) })
        }
    }

    private fun clocks() {
        val here = ZonedDateTime.now()
        val all = spec.zones.mapNotNull { (n, z) -> CardSpec.zone(z)?.let { n to here.withZoneSameInstant(it) } }
        if (all.isEmpty()) { empty("Add a place"); return }
        say(all.joinToString { "${it.first} ${time(it.second)}" })
        fun gap(z: ZonedDateTime): String {
            val m = (z.offset.totalSeconds - here.offset.totalSeconds) / 60
            val day = ChronoUnit.DAYS.between(here.toLocalDate(), z.toLocalDate())
            val d = if (day > 0) ", tomorrow" else if (day < 0) ", yesterday" else ""
            return (if (m == 0) "Same time" else (if (m > 0) "+" else "−") + (if (m % 60 == 0) "${abs(m) / 60}h" else "${abs(m) / 60}h ${abs(m) % 60}m")) + d
        }
        if (all.size == 1 && sy > 1) column {
            addView(head(all[0].first)); addView(big(time(all[0].second), 48), fill); addView(t(gap(all[0].second), 12.5f, sub))
        } else if (sy == 1) body.addView(line {
            for ((n, z) in all.take(max(1, sx / 2))) addView(column0 { addView(t(n, 11.5f, sub)); addView(dot(time(z), 18f)) }, wide)
        }, LayoutParams(-1, -1)) else column {
            gravity = Gravity.CENTER_VERTICAL
            for ((n, z) in all.take(sy * 2)) addView(line {
                addView(column0 { addView(t(n, 14f, ink, true)); if (all.size <= sy) addView(t(gap(z), 11.5f, sub).apply { setPadding(0, context.dpi(2), 0, 0) }) }, wide)
                addView(dot(time(z), if (all.size <= sy) 22f else 18f))
            }, fill)
        }
    }
    private fun column0(f: LinearLayout.() -> Unit) = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; f() }

    private fun habit() {
        val today = LocalDate.now().toEpochDay()
        val on = today in spec.days
        var n = 0; var d = if (on) today else today - 1
        while (d in spec.days) { n++; d-- }
        say("${spec.name()}, $n day streak, ${if (on) "done today" else "not done today"}. Tap to change")
        val mark = { size: Int -> ImageView(context).apply { setImageDrawable(Glyph(if (on) "done" else "ring", ink)); layoutParams = LinearLayout.LayoutParams(context.dpi(size), context.dpi(size)) } }
        if (sy == 1) { body.addView(line { addView(mark(28)); addView(t(spec.name(), 14f, ink, true, 2).apply { setPadding(context.dpi(10), 0, 0, 0) }, wide); addView(dot("$n", 22f)) }, LayoutParams(-1, -1)); return }
        column {
            addView(head(spec.name()))
            addView(line { addView(dot("$n", if (n > 99) 34f else 42f)); addView(t(if (n == 1) "day in\na row" else "days in\na row", 12.5f, sub, lines = 2).apply { setPadding(context.dpi(8), 0, 0, 0) }, wide); addView(mark(34)) }, fill)
            if (sx >= 3) addView(line {
                for (i in 6 downTo 0) {
                    val day = today - i
                    addView(column0 {
                        gravity = Gravity.CENTER_HORIZONTAL
                        addView(View(context).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (day in spec.days) ink else withAlpha(ink, 0x2E)) } }, LinearLayout.LayoutParams(context.dpi(9), context.dpi(9)))
                        addView(t(LocalDate.ofEpochDay(day).dayOfWeek.getDisplayName(TextStyle.NARROW, Locale.getDefault()), 10f, sub).apply { setPadding(0, context.dpi(3), 0, 0) }, LinearLayout.LayoutParams(-2, -2))
                    }, wide)
                }
            }, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun note() {
        say("${spec.name()}: ${spec.text}")
        val words = FitText(context).apply { text = Marks.of(context, spec.text); textSize = 14.5f; setTextColor(ink); typeface = Fonts.sans; includeFontPadding = false; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1.15f); softShadow(look) }
        if (sy == 1 || spec.title.isBlank()) { body.addView(words, LayoutParams(-1, -1)); return }
        column { addView(head(spec.name())); addView(words, fill.apply { topMargin = context.dpi(8) }) }
    }

    private fun prompt() {
        say("Ask: ${spec.name()}")
        val icon = ImageView(context).apply { setImageDrawable(Glyph("spark", ink)) }
        if (sy == 1) { body.addView(line { addView(icon, LinearLayout.LayoutParams(context.dpi(24), context.dpi(24)).apply { marginEnd = context.dpi(11) }); addView(t(spec.title.ifBlank { spec.text }, 14.5f, ink, true, 2), wide) }, LayoutParams(-1, -1)); return }
        column {
            addView(icon, LinearLayout.LayoutParams(context.dpi(28), context.dpi(28)))
            addView(View(context), fill)
            addView(t(spec.title.ifBlank { spec.text }, 15f, ink, true, 3))
        }
    }

    private fun weather() {
        val w = Weather.from(store.weatherJson)
        if (w == null) { empty("Waiting for the weather"); return }
        val city = w.place.substringBefore(',').ifEmpty { "Weather" }
        val temp = "${w.temp.roundToInt()}°"
        say("$city, $temp, ${w.condition()}")
        val hours = w.ahead(System.currentTimeMillis()).take(if (sx >= 6) 7 else 4)
        if (sy == 1) { body.addView(line { addView(t(w.emoji(), 22f)); addView(dot(temp, 26f).apply { setPadding(context.dpi(8), 0, context.dpi(8), 0) }); addView(t(w.condition(), 13f, sub, lines = 2), wide) }, LayoutParams(-1, -1)); return }
        column {
            val tight = low && hours.isNotEmpty() && sx >= 3
            addView(if (tight) head("$city · ${w.condition()}", temp) else head(city))
            if (tight) addView(View(context), fill)
            else addView(line { addView(big(temp, 48), LinearLayout.LayoutParams(-2, -1)); addView(t(w.emoji() + "  " + w.condition(), 13f, sub, lines = 2).apply { setPadding(context.dpi(10), 0, 0, 0) }, wide) }, fill)
            if (hours.isNotEmpty() && sx >= 3) addView(line {
                for (h in hours) addView(column0 {
                    gravity = Gravity.CENTER_HORIZONTAL
                    val z = java.time.Instant.ofEpochMilli(h.at).atZone(ZoneId.systemDefault())
                    addView(t(z.format(DateTimeFormatter.ofPattern(if (android.text.format.DateFormat.is24HourFormat(context)) "HH" else "ha")).lowercase(), 10.5f, sub))
                    addView(dot("${h.temp.roundToInt()}°", 14f).apply { setPadding(0, context.dpi(3), 0, 0) })
                }, wide)
            }, LinearLayout.LayoutParams(-1, -2))
        }
    }

    /** Small, it is a name and a value. With more room come the goal and how it went, and then what happened last. */
    private fun watch() {
        val w = Watches.find(store, spec.text)
        if (w == null) { empty("This watch is gone. Hold to remove the card"); return }
        val l = Watches.live(w.id)
        if (l == null) { empty(w.name); return }
        val s = l.state; val now = System.currentTimeMillis(); val m = WatchJudge.mood(w, s, l.unread, now); val (value, about) = WatchWords.now(w, s)
        val news = if (m == WatchJudge.Mood.NEW) l.latest else null; val list = w.kind.list || value.length > 14
        val word = if (news != null) (if (l.unread > 1) "${l.unread} new" else "New") else WatchWords.mood(m)
        val age = if (s.okAt > 0 && w.live) WatchWords.ago(s.okAt, now) else ""
        say(listOf(w.name, word, value, about, "tells you when ${WatchWords.goal(w)}", if (age.isEmpty()) "" else "looked $age").filter { it.isNotEmpty() }.joinToString(", "))
        fun mark(size: Int) = ImageView(context).apply { setImageDrawable(Glyph(WatchWords.glyph(m), if (news != null) look.accent else sub)); layoutParams = LinearLayout.LayoutParams(context.dpi(size), context.dpi(size)) }
        if (sy == 1) {
            body.addView(line { addView(mark(16)); addView(t(if (news != null && w.kind.list) news.title else w.name, 13f, sub, true, 2).apply { setPadding(context.dpi(8), 0, context.dpi(8), 0) }, wide); if (!list) addView(t(value, 18f).apply { if (value.any { it.isDigit() }) typeface = Fonts.dot(context) }) }, LayoutParams(-1, -1))
            return
        }
        val tall = height >= context.dpi(150)
        // On a full page the rows are short: then the news itself is worth more than the line under it.
        val tight = height < context.dpi(94)
        column {
            addView(line { addView(mark(15)); addView(t(w.name, 13f, sub, true).apply { setPadding(context.dpi(7), 0, context.dpi(6), 0) }, wide); if (sx > 2 && m != WatchJudge.Mood.FINE) addView(t(word, 12f, if (news != null) look.accent else sub, news != null)) })
            if (list) addView(t(news?.title ?: value, if (tight) 13.5f else 15f, bold = true, lines = if (tall) 4 else if (tight || low) 2 else 3).apply { gravity = Gravity.CENTER_VERTICAL }, fill)
            else addView(line {
                addView(big(value, if (tall) 46 else 38), LinearLayout.LayoutParams(0, -1, 1f))
                if (!tall && l.points.size > 1 && sx > 2) addView(chart(w, s, l, false), LinearLayout.LayoutParams(context.dpi(if (sx > 4) 120 else 64), context.dpi(30)).apply { marginStart = context.dpi(8) })
            }, fill)
            if (tall && !list && l.points.size > 1) addView(chart(w, s, l, true), LinearLayout.LayoutParams(-1, 0, 1.4f).apply { bottomMargin = context.dpi(6) })
            val foot = if (news != null && !w.kind.list) news.body.lines().first() else if (m == WatchJudge.Mood.HELP) s.trouble else if (list) about else WatchWords.aim(w)
            if (foot.isNotEmpty() && !(tight && list)) addView(t(foot, 12.5f, sub, lines = if (tall) 2 else 1))
            if (!low && sx > 2 && age.isNotEmpty()) addView(t((if (about.isNotEmpty() && !list) "$about · " else "") + age, 11.5f, withAlpha(look.text, 0x99)).apply { setPadding(0, context.dpi(2), 0, 0) })
        }
    }
    private fun chart(w: Watch, s: WatchState, l: Watches.Live, full: Boolean) = WatchChart(context, look, l.points.takeLast(120), WatchChart.aim(w, s), false) { WatchWords.show(w, WatchSource.of(w.kind).chart!!, it) }.apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO; if (full) minimumHeight = context.dpi(40) }

    private fun rates() {
        val r = Money.rates(store)
        if (r == null) { empty("Waiting for the rates"); return }
        val all = spec.to.map { it to Money.rate(r, spec.base, it) * spec.amount }.filter { it.second.isFinite() }
        val from = Money.show(spec.base, spec.amount)
        if (all.isEmpty()) { empty("No rate for this currency"); return }
        say("$from is " + all.joinToString(", ") { Money.show(it.first, it.second) })
        if (sy == 1 || all.size == 1) {
            val (c, v) = all[0]
            if (sy == 1) body.addView(line { addView(t(from, 13f, sub)); addView(big(Money.show(c, v), 26).apply { setPadding(context.dpi(10), 0, 0, 0) }, LinearLayout.LayoutParams(0, -1, 1f)) }, LayoutParams(-1, -1))
            else column { addView(head(from)); addView(big(Money.show(c, v), 42), fill); addView(t(Money.name(c), 12.5f, sub)) }
        } else column {
            addView(head(from))
            addView(FitColumn(context).apply { for ((c, v) in all) addView(line { addView(t(c, 13f, sub), wide); addView(dot(Money.show(c, v), 18f)) }, LinearLayout.LayoutParams(-1, context.dpi(30))) }, fill.apply { topMargin = context.dpi(6) })
        }
    }

    private fun progress() {
        val now = LocalDateTime.now(); val day = now.toLocalDate()
        val (a, b) = when (spec.from) {
            "year" -> day.withDayOfYear(1).atStartOfDay().let { it to it.plusYears(1) }
            "month" -> day.withDayOfMonth(1).atStartOfDay().let { it to it.plusMonths(1) }
            "week" -> day.with(DayOfWeek.MONDAY).atStartOfDay().let { it to it.plusWeeks(1) }
            "day" -> day.atStartOfDay().let { it to it.plusDays(1) }
            else -> (Dates.parse(spec.from) ?: return empty("Choose a start")) to (Dates.parse(spec.date) ?: return empty("Choose an end"))
        }
        val f = (ChronoUnit.MINUTES.between(a, now).toFloat() / max(1, ChronoUnit.MINUTES.between(a, b))).coerceIn(0f, 1f)
        val left = max(0, ChronoUnit.DAYS.between(day, b.toLocalDate()))
        val name = spec.title.ifBlank { when (spec.from) { "year" -> "${day.year}"; "month" -> day.month.getDisplayName(TextStyle.FULL, Locale.getDefault()); "week" -> "This week"; "day" -> "Today"; else -> "Progress" } }
        val pct = "${(f * 100).toInt()}%"
        say("$name, $pct")
        if (sy == 1) { body.addView(line { addView(t(name, 13f, sub, true), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = context.dpi(12) }); addView(Meter(context, ink, f), LinearLayout.LayoutParams(0, context.dpi(9), 1f)); addView(dot(pct, 18f).apply { setPadding(context.dpi(12), 0, 0, 0) }) }, LayoutParams(-1, -1)); return }
        column {
            addView(head(name)); addView(big(pct, 48), fill)
            addView(Meter(context, ink, f), LinearLayout.LayoutParams(-1, context.dpi(8)))
            if (sx >= 3 && spec.from != "day") addView(t(if (left == 1L) "1 day left" else "$left days left", 12f, sub).apply { setPadding(0, context.dpi(7), 0, 0) })
        }
    }

    private fun today() {
        val s = Brief.lines(context, store)
        say(s.joinToString(". ") { it.second })
        column {
            if (sy > 1) addView(head(spec.title.ifBlank { "Today" }))
            addView(FitColumn(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                for ((g, l) in s) { val words = t(l, 14f, ink, lines = if (sx >= 5) 1 else 2); addView(line {
                    addView(ImageView(context).apply { setImageDrawable(Glyph(g, sub)) }, LinearLayout.LayoutParams(context.dpi(17), context.dpi(17)).apply { marginEnd = context.dpi(11) })
                    addView(words, wide)
                }, LinearLayout.LayoutParams(-1, if (sx >= 5) context.dpi(26) else max(context.dpi(41), words.lineHeight * 2 + context.dpi(3)))) }
            }, fill.apply { topMargin = context.dpi(if (sy > 1) 5 else 0) })
        }
    }

    private fun empty(s: String) { say(s); body.addView(t(s, 14f, sub, lines = 2).apply { gravity = Gravity.CENTER }, LayoutParams(-1, -1)) }
}

/** The day in a few plain sentences, made on the phone from what the phone already knows. */
object Brief {
    fun lines(ctx: Context, store: Store): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val now = System.currentTimeMillis()
        val fmt = android.text.format.DateFormat.getTimeFormat(ctx)
        Weather.from(store.weatherJson)?.let { w ->
            val h = w.ahead(now).take(12)
            val wet = h.firstOrNull { it.rain >= 50 }
            val top = h.maxOfOrNull { it.temp }?.roundToInt(); val low = h.minOfOrNull { it.temp }?.roundToInt()
            out.add((if (wet != null) "cloud" else "sun") to "${w.temp.roundToInt()}° and ${w.condition().lowercase()}" +
                (if (top != null && low != null && top != low) ", $low° to $top° ahead" else "") + (if (wet != null) ", rain likely around ${fmt.format(wet.at)}" else if (h.isNotEmpty()) ", no rain in sight" else ""))
        }
        try { ctx.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime } catch (_: Exception) { null }?.let { at ->
            val d = ChronoUnit.DAYS.between(LocalDate.now(), java.time.Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate())
            if (d <= 1) out.add("clock" to "Alarm at ${fmt.format(at)}${if (d == 1L) " tomorrow" else ""}")
        }
        val day = LocalDate.now()
        store.all().filter { it.type == "card" }.mapNotNull { CardSpec.from(it.data) }.filter { it.kind == CardKind.COUNTDOWN }
            .mapNotNull { c -> Dates.next(c, day)?.let { c to ChronoUnit.DAYS.between(day, it.toLocalDate()) } }.filter { it.second in 0..30 }.minByOrNull { it.second }?.let { (c, n) ->
                out.add("glass" to if (n == 0L) "${c.name()} is today" else if (n == 1L) "${c.name()} is tomorrow" else "${c.name()} in $n days")
            }
        if (Rank.hasUsageAccess(ctx)) {
            val u = Rank.usage(ctx, Rank.dayStart()).filterKeys { it != ctx.packageName }
            val m = u.values.sum() / 60_000L
            val best = u.entries.filter { it.value > 60_000 }.sortedByDescending { it.value }.firstNotNullOfOrNull { e -> AppRepo.apps.firstOrNull { it.pkg == e.key }?.label }
            if (m > 0) out.add("chart" to (if (m >= 60) "${m / 60}h ${m % 60}m" else "$m min") + " on screen" + (if (best != null) ", most of it in $best" else ""))
        }
        if (out.isEmpty()) out.add("sun" to "Nothing to report yet")
        return out
    }
}
