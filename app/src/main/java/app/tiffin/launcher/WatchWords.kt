package app.tiffin.launcher

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Says what watches are for, how they are doing and what happened. Everything here is put together on the phone from facts. */
object WatchWords {
    /** The phone shows 24 hours. */
    @Volatile var h24 = false

    fun num(v: Double): String = Money.amount(v)
    fun temp(w: Watch, c: Double) = if (w.fahrenheit) "${(c * 9 / 5 + 32).roundToInt()}°F" else "${c.roundToInt()}°C"
    fun wind(w: Watch, v: Double) = if (w.fahrenheit) "${(v / 1.609344).roundToInt()} mph" else "${v.roundToInt()} km/h"
    fun percent(v: Double) = "${Maths.format(Math.round(v * 10) / 10.0)}%"

    fun show(w: Watch, field: String, v: Double): String = when (field) {
        "value" -> "${num(v)} ${w.quote}"; "price" -> if (w.quote.isEmpty()) num(v) else Money.show(w.quote, v); "rain" -> "${v.roundToInt()}%"
        "high", "low" -> temp(w, v); "wind" -> wind(w, v); "aqi" -> "${v.roundToInt()}"; "stock" -> if (v > 0.5) "In stock" else "Out of stock"
        else -> num(v)
    }

    private fun join(l: List<String>, and: String) = if (l.size < 2) l.firstOrNull() ?: "" else l.dropLast(1).joinToString(", ") + " $and " + l.last()

    fun rule(w: Watch, r: Rule): String = when (r) {
        is Rule.Both -> join(r.all.map { rule(w, it) }, "and")
        is Rule.Either -> {
            val t = r.any.map { it as? Rule.Test }
            if (t.size == 2 && t.map { it?.op }.toSet() == setOf(Op.UP, Op.DOWN) && t[0]!!.a == t[1]!!.a) "${subject(w, t[0]!!.field)} moves by ${percent(t[0]!!.a)}" else join(r.any.map { rule(w, it) }, "or")
        }
        is Rule.Test -> test(w, r)
    }

    private fun subject(w: Watch, f: String) = when (f) {
        "value" -> "${num(w.amount)} ${w.base}"; "price" -> "the price"; "number" -> "the number"; "aqi" -> "the air quality index"; "rain" -> "the chance of rain"; "high" -> "the temperature"; "low" -> "the temperature"; "wind" -> "wind"; else -> "it"
    }

    private fun test(w: Watch, t: Rule.Test): String {
        if (t.field == "stock") return if (t.op == Op.CHANGE) "its stock changes" else if (t.a > 0.5 == (t.op == Op.OVER || t.op == Op.LEAST || t.op == Op.REACH)) "it is in stock" else "it sells out"
        if (t.field == "storm") return "there is a storm or very heavy rain"
        if (t.field == "snow") return "there is snow"
        val a = show(w, t.field, t.a); val s = subject(w, t.field)
        return when (t.op) {
            Op.OVER -> "$s is above $a"; Op.LEAST -> "$s is $a or more"; Op.UNDER -> "$s is below $a"; Op.MOST -> "$s is $a or less"; Op.REACH -> "$s reaches $a"
            Op.IN -> "$s is between ${show(w, t.field, t.a)} and ${show(w, t.field, t.b)}"; Op.OUT -> "$s is not between ${show(w, t.field, t.a)} and ${show(w, t.field, t.b)}"
            Op.UP -> "$s goes up by ${percent(t.a)}"; Op.DOWN -> "$s drops by ${percent(t.a)}"; Op.CHANGE -> "$s changes"
        }
    }

    fun clock(at: Long, z: ZoneId): String = Instant.ofEpochMilli(at).atZone(z).format(DateTimeFormatter.ofPattern(if (h24) "HH:mm" else "h:mm a", Locale.getDefault()))
    private fun minutes(m: Int): String = java.time.LocalTime.of((m / 60) % 24, m % 60).format(DateTimeFormatter.ofPattern(if (h24) "HH:mm" else if (m % 60 == 0) "h a" else "h:mm a", Locale.getDefault()))

    fun span(s: WatchSpan, today: LocalDate = LocalDate.now()): String {
        fun day(x: String): String = try { val d = LocalDate.parse(x); if (d == today) "today" else if (d == today.plusDays(1)) "tomorrow" else d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault()) + " " + d.dayOfMonth + " " + d.month.getDisplayName(TextStyle.SHORT, Locale.getDefault()) } catch (_: Exception) { x }
        val d = when { s.day.isEmpty() -> "in the next 24 hours"; s.day == "daily" -> "every day"; s.day == "weekdays" -> "on weekdays"; s.day == "weekends" -> "at weekends"
            s.day.contains('/') -> day(s.day.substringBefore('/')) + " to " + day(s.day.substringAfter('/')); else -> day(s.day) }
        return d + when { s.day.isEmpty() || (s.from == 0 && s.to >= 1440) -> ""; s.from == 0 -> " before ${minutes(s.to)}"; s.to >= 1440 -> " after ${minutes(s.from)}"; else -> " between ${minutes(s.from)} and ${minutes(s.to)}" }
    }

    /** What it waits for, without a full stop: "1 AUD is above 190 PKR". */
    fun goal(w: Watch): String {
        val r = w.rule
        val more = if (w.words.isEmpty()) (if (w.kind == WatchKind.FEED && w.url.startsWith(FeedSource.SEARCH) && w.name.isNotEmpty()) " about ${w.name}" else "") else " about " + join(w.words.map { "“$it”" }, "or")
        val less = if (w.without.isEmpty()) "" else ", without " + join(w.without.map { "“$it”" }, "or")
        return when (w.kind) {
            WatchKind.CODE -> (if (w.pre) "a new version, early ones too" else "a new version") + (if (w.words.isEmpty()) "" else " that mentions " + join(w.words.map { "“$it”" }, "or")) + " is out"
            WatchKind.FEED -> (if (w.big) "several papers write$more" else "there is a new story$more") + less
            WatchKind.PAGE -> if (r != null) rule(w, r) else if (w.words.isNotEmpty()) join(w.words.map { "“$it”" }, "or") + (if (w.gone) " is no longer on the page" else " is on the page") else if (w.pick.startsWith(PageSource.HEAD)) "“${w.pick.drop(2)}” changes" else "the page changes"
            WatchKind.SKY -> (r?.let { rule(w, it) } ?: "") + " " + span(w.span)
            else -> r?.let { rule(w, it) } ?: ""
        }.trim()
    }

    /** The goal for a card. It has to be clear that it isn't so yet. */
    fun aim(w: Watch): String {
        val t = w.rule as? Rule.Test; val v = t?.let { if (it.field == "price" && w.quote.isNotEmpty()) Money.show(w.quote, it.a) else num(it.a) }
        return if (t != null && t.field in listOf("value", "price", "number", "aqi") && t.op == Op.OVER) "Goal: above $v" else if (t != null && t.field in listOf("value", "price", "number", "aqi") && t.op == Op.UNDER) "Goal: below $v" else "When ${goal(w)}"
    }

    fun name(w: Watch): String {
        val p = w.place.substringBefore(',')
        val f = w.rule?.tests()?.map { it.field }?.toSet() ?: emptySet()
        return when (w.kind) {
            WatchKind.RATE -> if (w.amount == 1.0) "${w.base} to ${w.quote}" else "${num(w.amount)} ${w.base} in ${w.quote}"
            WatchKind.SKY -> (when { f == setOf("rain") -> "Rain"; f == setOf("wind") -> "Wind"; f == setOf("storm") -> "Storms"; f == setOf("snow") -> "Snow"; f == setOf("high") -> "Heat"; f == setOf("low") -> "Cold"; else -> "Weather" }) + if (p.isEmpty()) "" else " in $p"
            WatchKind.AIR -> "Air" + if (p.isEmpty()) "" else " in $p"
            WatchKind.CODE -> w.repo.substringAfter('/')
            WatchKind.FEED -> Guard.host(w.url)
            else -> Guard.host(w.url)
        }
    }

    /** The value that stands for the watch, and a line under it. */
    fun now(w: Watch, s: WatchState): Pair<String, String> {
        val v = s.last
        if (s.at == 0L) return "–" to (if (s.trouble.isNotEmpty()) s.trouble else "Looking for the first time")
        return when (w.kind) {
            WatchKind.RATE -> (v["value"]?.let { num(it) } ?: "–") to "${w.quote} for ${num(w.amount)} ${w.base}"
            WatchKind.AIR -> (v["aqi"]?.let { "${it.roundToInt()}" } ?: "–") to (v["aqi"]?.let { AirSource.level(it) } ?: "")
            WatchKind.SHOP -> { val st = v["stock"]?.let { show(w, "stock", it) }; val p = v["price"]; (p?.let { show(w, "price", it) } ?: st ?: "–") to (if (p != null) st ?: "" else "") }
            WatchKind.SKY -> {
                if (s.texts["wait"] != null) return "–" to "The forecast doesn't reach that far yet"
                val f = w.rule?.tests()?.firstOrNull()?.field ?: "rain"
                val x = when (f) { "storm" -> if ((v[f] ?: 0.0) > 0.5) "Storm" else "No storm"; "snow" -> if ((v[f] ?: 0.0) > 0.5) "Snow" else "No snow"; else -> v[f]?.let { show(w, f, it) } ?: "–" }
                x to listOfNotNull(when (f) { "rain" -> "Chance of rain"; "high" -> "Highest"; "low" -> "Lowest"; "wind" -> "Strongest gust"; else -> null }, s.texts["when"]).joinToString(" ")
            }
            WatchKind.CODE, WatchKind.FEED -> (s.texts["title"] ?: if (w.kind == WatchKind.CODE) "No version yet" else "Nothing yet") to (s.texts["when"]?.toLongOrNull()?.takeIf { it > 0 }?.let { ago(it, System.currentTimeMillis()) } ?: "")
            WatchKind.PAGE -> if (v["number"] != null) num(v["number"]!!) to (s.texts["line"] ?: "") else if (w.words.isNotEmpty()) (if (s.met == 1 != w.gone) "On the page" else "Not on the page") to "“${w.words.first()}”" else (if (s.firedAt > 0) "Changed ${ago(s.firedAt, System.currentTimeMillis())}" else "No change") to Guard.host(w.url)
        }
    }

    /** How far the main value moved with the last change, or null. */
    fun moved(w: Watch, s: WatchState): Double? { val f = WatchSource.of(w.kind).chart ?: return null; val a = s.before[f] ?: return null; val b = s.last[f] ?: return null; return (b - a).takeIf { abs(it) > 1e-9 } }

    fun ago(at: Long, now: Long): String {
        val m = (now - at) / 60_000
        return when { m < 1 -> "just now"; m < 60 -> "$m min ago"; m < 24 * 60 -> "${m / 60} h ago"; m < 48 * 60 -> "yesterday"; m < 14 * 1440 -> "${m / 1440} days ago"; else -> Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())) }
    }

    /** "in about 3 hours". It is never a promise, because Android decides. */
    fun ahead(at: Long, now: Long): String {
        if (at == Long.MAX_VALUE) return "only when you ask"
        val m = (at - now) / 60_000
        return when { m < 5 -> "soon"; m < 50 -> "in about $m min"; m < 90 -> "in about an hour"; m < 20 * 60 -> "in about ${(m + 30) / 60} hours"; m < 36 * 60 -> "in about a day"; else -> "in about ${(m + 720) / 1440} days" }
    }

    /** What to tell when the condition came true. */
    fun happened(w: Watch, seen: Seen, old: Map<String, Double>, first: Map<String, Double>): String {
        val z = try { ZoneId.of(seen.texts["zone"] ?: "") } catch (_: Exception) { ZoneId.systemDefault() }
        val out = ArrayList<String>()
        for (t in (w.rule?.tests() ?: emptyList()).distinctBy { it.field }) {
            val v = seen.values[t.field] ?: continue
            val at = seen.texts[t.field + "At"]?.toLongOrNull()?.let { " around ${clock(it, z)}" } ?: ""
            val pct = if (t.op == Op.UP || t.op == Op.DOWN) first[t.field]?.takeIf { it > 0 }?.let { f -> val p = (v - f) / f * 100; ", ${if (p < 0) "down" else "up"} ${percent(abs(p))} from ${show(w, t.field, f)}" } ?: "" else ""
            val was = if (pct.isEmpty()) old[t.field]?.takeIf { abs(it - v) > 1e-9 && t.field in listOf("value", "price", "number") }?.let { ", was ${num(it)}" } ?: "" else ""
            out.add(when (t.field) {
                "value" -> "${num(w.amount)} ${w.base} is ${show(w, "value", v)}$pct$was"
                "price" -> "Now ${show(w, "price", v)}$pct$was"
                "stock" -> if (v > 0.5) "In stock" else "Sold out"
                "rain" -> "${v.roundToInt()}% chance of rain$at"
                "high" -> "Up to ${temp(w, v)}$at"; "low" -> "Down to ${temp(w, v)}$at"; "wind" -> "Gusts of ${wind(w, v)}$at"
                "storm" -> if (v > 0.5) (seen.texts["stormIs"] ?: "Storm") + at else continue
                "snow" -> if (v > 0.5) "Snow$at" else continue
                "aqi" -> "Air quality index ${v.roundToInt()}: ${AirSource.level(v).lowercase()}"
                else -> "${show(w, t.field, v)}$was"
            })
        }
        return out.joinToString(" · ") + if (w.kind == WatchKind.SKY) ", " + (if (w.span.day.isEmpty()) "in the next 24 hours" else seen.texts["when"] ?: "") else ""
    }

    fun pace(w: Watch): String = when (w.pace) {
        Watch.BY_HAND -> "Only when you ask"; Watch.SAVER -> "Less often, to save battery"
        else -> { val m = if (w.pace == Watch.OFTEN) maxOf(w.kind.least, w.kind.every / 2) else w.kind.every
            if (w.kind == WatchKind.RATE) "When there is a new rate, about once a day" else if (m < 90) "About every hour" else "About every ${m / 60} hours" }
    }

    fun ends(w: Watch): String = when { w.until > 0 -> Instant.ofEpochMilli(w.until - 1).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())); w.kind == WatchKind.SKY && w.span.day.isNotEmpty() && !w.span.again -> "When that day is over"; else -> "Never" }

    fun mood(m: WatchJudge.Mood): String = when (m) {
        WatchJudge.Mood.NEW -> "New"; WatchJudge.Mood.STARTING -> "Starting"; WatchJudge.Mood.FINE -> "Watching"; WatchJudge.Mood.MET -> "Reached"; WatchJudge.Mood.OLD -> "Not up to date"; WatchJudge.Mood.OFFLINE -> "Offline"
        WatchJudge.Mood.HELP -> "Needs a look"; WatchJudge.Mood.PAUSED -> "Paused"; WatchJudge.Mood.DONE -> "Done"; WatchJudge.Mood.PAST -> "Ended"; WatchJudge.Mood.OTHER -> "Not started here"
    }
    fun glyph(m: WatchJudge.Mood): String = when (m) { WatchJudge.Mood.NEW -> "bell"; WatchJudge.Mood.MET, WatchJudge.Mood.DONE -> "check"; WatchJudge.Mood.PAUSED, WatchJudge.Mood.OTHER -> "pause"; WatchJudge.Mood.HELP -> "alert"; WatchJudge.Mood.OFFLINE, WatchJudge.Mood.OLD, WatchJudge.Mood.PAST, WatchJudge.Mood.STARTING -> "clock"; else -> "watch" }
}
