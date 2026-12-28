package app.tiffin.launcher

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Cities by name, for clocks and for questions about the time. */
object Places {
    private val extra = mapOf("islamabad" to "Asia/Karachi", "lahore" to "Asia/Karachi", "rawalpindi" to "Asia/Karachi", "faisalabad" to "Asia/Karachi", "pakistan" to "Asia/Karachi", "peshawar" to "Asia/Karachi", "multan" to "Asia/Karachi",
        "mumbai" to "Asia/Kolkata", "delhi" to "Asia/Kolkata", "new delhi" to "Asia/Kolkata", "bangalore" to "Asia/Kolkata", "chennai" to "Asia/Kolkata", "hyderabad" to "Asia/Kolkata", "india" to "Asia/Kolkata",
        "beijing" to "Asia/Shanghai", "shenzhen" to "Asia/Shanghai", "china" to "Asia/Shanghai", "japan" to "Asia/Tokyo", "osaka" to "Asia/Tokyo", "korea" to "Asia/Seoul", "south korea" to "Asia/Seoul",
        "abu dhabi" to "Asia/Dubai", "uae" to "Asia/Dubai", "doha" to "Asia/Qatar", "jeddah" to "Asia/Riyadh", "mecca" to "Asia/Riyadh", "makkah" to "Asia/Riyadh", "medina" to "Asia/Riyadh", "madinah" to "Asia/Riyadh", "saudi arabia" to "Asia/Riyadh", "ankara" to "Europe/Istanbul", "turkey" to "Europe/Istanbul",
        "uk" to "Europe/London", "england" to "Europe/London", "manchester" to "Europe/London", "birmingham" to "Europe/London", "edinburgh" to "Europe/London", "glasgow" to "Europe/London", "ireland" to "Europe/Dublin",
        "germany" to "Europe/Berlin", "munich" to "Europe/Berlin", "frankfurt" to "Europe/Berlin", "hamburg" to "Europe/Berlin", "france" to "Europe/Paris", "spain" to "Europe/Madrid", "barcelona" to "Europe/Madrid", "italy" to "Europe/Rome", "milan" to "Europe/Rome", "geneva" to "Europe/Zurich", "switzerland" to "Europe/Zurich",
        "san francisco" to "America/Los_Angeles", "seattle" to "America/Los_Angeles", "san diego" to "America/Los_Angeles", "las vegas" to "America/Los_Angeles", "california" to "America/Los_Angeles", "la" to "America/Los_Angeles",
        "boston" to "America/New_York", "washington" to "America/New_York", "miami" to "America/New_York", "atlanta" to "America/New_York", "philadelphia" to "America/New_York", "nyc" to "America/New_York", "florida" to "America/New_York",
        "houston" to "America/Chicago", "dallas" to "America/Chicago", "austin" to "America/Chicago", "texas" to "America/Chicago", "ottawa" to "America/Toronto", "montreal" to "America/Toronto", "calgary" to "America/Edmonton",
        "canberra" to "Australia/Sydney", "gold coast" to "Australia/Brisbane", "geelong" to "Australia/Melbourne", "wellington" to "Pacific/Auckland", "christchurch" to "Pacific/Auckland", "new zealand" to "Pacific/Auckland",
        "cape town" to "Africa/Johannesburg", "abuja" to "Africa/Lagos", "nigeria" to "Africa/Lagos", "kenya" to "Africa/Nairobi", "egypt" to "Africa/Cairo", "rio" to "America/Sao_Paulo", "rio de janeiro" to "America/Sao_Paulo", "kyiv" to "Europe/Kiev", "utc" to "UTC", "gmt" to "UTC", "hanoi" to "Asia/Ho_Chi_Minh")
    private val all: Map<String, String> by lazy {
        HashMap<String, String>().also { m ->
            for (z in ZoneId.getAvailableZoneIds()) if (z.contains('/') && !z.startsWith("Etc/") && !z.startsWith("SystemV/")) m[z.substringAfterLast('/').replace('_', ' ').lowercase()] = z
            m.putAll(extra)
        }
    }
    fun name(s: String) = if (s.length <= 3 && s != "rio") s.uppercase() else s.split(' ').joinToString(" ") { w -> if (w == "de") w else w.replaceFirstChar { it.uppercase() } }

    /** The place with exactly this name. */
    fun find(q: String): Pair<String, String>? = q.lowercase().trim(' ', '.', ',', '?', '!').removePrefix("the ").let { k -> all[k]?.let { name(k) to it } }
}

/** Reads what people type: dates, times, timers, conversions. Everything here works without the internet. */
object Say {
    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private const val MONTH = "(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"
    private const val DAY = "(monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tues?|wed|thu(?:rs)?|fri|sat|sun)"
    private val feasts = listOf("new year's eve" to (12 to 31), "new years eve" to (12 to 31), "new year's day" to (1 to 1), "new years day" to (1 to 1), "new year" to (1 to 1), "christmas eve" to (12 to 24), "christmas day" to (12 to 25), "christmas" to (12 to 25), "xmas" to (12 to 25), "halloween" to (10 to 31), "valentine's day" to (2 to 14), "valentines day" to (2 to 14))

    /** A date found in some words, and the words without it. [time] is set when a time of day was named. */
    class When(val at: LocalDateTime, val time: Boolean, val rest: String, val yearly: Boolean) {
        fun text(): String = if (time) at.truncatedTo(ChronoUnit.MINUTES).toString() else at.toLocalDate().toString()
    }

    fun date(text: String, now: LocalDateTime = LocalDateTime.now()): When? {
        var s = text
        var day: LocalDate? = null
        var yearly = false
        val today = now.toLocalDate()
        fun take(r: String, f: (List<String>) -> LocalDate?) {
            if (day != null) return
            val m = Regex(r, RegexOption.IGNORE_CASE).find(s) ?: return
            day = try { f(m.groupValues.map { it.lowercase() }) } catch (_: Exception) { null }
            if (day != null) s = s.removeRange(m.range)
        }
        fun month(w: String) = months.indexOf(w.take(3)) + 1
        fun coming(m: Int, d: Int, y: String): LocalDate = if (y.isNotEmpty()) LocalDate.of(y.toInt(), m, d) else LocalDate.of(today.year, m, d).let { if (it < today) it.plusYears(1) else it }
        val on = "(?:\\b(?:on|by|until|till|for|from|since)\\s+)?"
        take("$on\\b(\\d{4})-(\\d{1,2})-(\\d{1,2})\\b") { LocalDate.of(it[1].toInt(), it[2].toInt(), it[3].toInt()) }
        take("$on(?:the )?\\b(\\d{1,2})(?:st|nd|rd|th)?(?: of)? $MONTH\\b,?(?: (\\d{4})\\b)?") { coming(month(it[2]), it[1].toInt(), it[3]) }
        take("$on\\b$MONTH (\\d{1,2})(?:st|nd|rd|th)?\\b,?(?: (\\d{4})\\b)?") { coming(month(it[1]), it[2].toInt(), it[3]) }
        take("$on\\b(\\d{1,2})/(\\d{1,2})(?:/(\\d{2,4}))?\\b") {
            val us = Locale.getDefault().country == "US"
            coming(it[if (us) 1 else 2].toInt(), it[if (us) 2 else 1].toInt(), it[3].let { y -> if (y.length == 2) "20$y" else y })
        }
        take("$on\\bday after tomorrow\\b") { today.plusDays(2) }
        take("$on\\btomorrow\\b") { today.plusDays(1) }
        take("$on\\b(?:today|tonight)\\b") { today }
        take("\\bin (\\d+|an?|one|two|three|four|five|six) (day|week|month|year)s?\\b") {
            val n = it[1].toLongOrNull() ?: (listOf("one", "two", "three", "four", "five", "six").indexOf(it[1]) + 1L).coerceAtLeast(1)
            when (it[2]) { "day" -> today.plusDays(n); "week" -> today.plusWeeks(n); "month" -> today.plusMonths(n); else -> today.plusYears(n) }
        }
        take("$on\\b(?:(next|this) )?$DAY\\b") {
            val d = DayOfWeek.entries.first { x -> x.name.lowercase().startsWith(it[2].take(3)) }
            var x = today.plusDays(((d.value - today.dayOfWeek.value + 7) % 7).toLong())
            if (x == today) x = x.plusWeeks(1)
            x
        }
        if (day == null) feasts.firstOrNull { Regex("\\b${it.first}\\b", RegexOption.IGNORE_CASE).containsMatchIn(s) }?.let { (_, d) -> day = coming(d.first, d.second, ""); yearly = true }
        val t = time(s)
        if (t != null) s = t.second
        val d = day ?: (if (t != null) (if (t.first > now.toLocalTime()) today else today.plusDays(1)) else return null)
        return When(d.atTime(t?.first ?: LocalTime.MIDNIGHT), t != null, s.replace(Regex("\\s+"), " ").trim(), yearly)
    }

    /** "7pm", "7:30", "at 19:30", "noon", and the words without it. */
    fun time(text: String): Pair<LocalTime, String>? {
        for (r in listOf("\\b(?:at |for |by )?(\\d{1,2})(?:[:.](\\d{2}))? ?(am|pm|a\\.m\\.|p\\.m\\.)(?![a-z])", "\\b(?:at |for |by )?(\\d{1,2}):(\\d{2})()\\b", "\\bat (\\d{1,2})()()\\b(?!\\s*(?:st|nd|rd|th|%|/))")) {
            val m = Regex(r, RegexOption.IGNORE_CASE).find(text) ?: continue
            var h = m.groupValues[1].toInt(); val min = m.groupValues[2].toIntOrNull() ?: 0
            val half = m.groupValues[3].lowercase()
            if (half.isNotEmpty() && h !in 1..12) continue
            if (half.startsWith("p") && h < 12) h += 12
            if (half.startsWith("a") && h == 12) h = 0
            if (h > 23 || min > 59) continue
            return LocalTime.of(h, min) to text.removeRange(m.range)
        }
        val m = Regex("\\b(?:at )?(noon|midday|midnight)\\b", RegexOption.IGNORE_CASE).find(text) ?: return null
        return (if (m.groupValues[1].equals("midnight", true)) LocalTime.MIDNIGHT else LocalTime.NOON) to text.removeRange(m.range)
    }

    // ---- things another app does

    /** Something to hand to the clock or calendar app. Nothing happens before the user taps it. */
    sealed class Command(val title: String, val sub: String, val glyph: String) {
        class Timer(val seconds: Int, val label: String, title: String) : Command(title, "Start in your clock app", "clock")
        class Alarm(val at: LocalTime, val label: String, title: String) : Command(title, "Set in your clock app", "clock")
        class Event(val at: LocalDateTime?, val allDay: Boolean, val label: String, title: String, sub: String) : Command(title, sub, "calendar")
        class Do(val what: String, title: String, sub: String, glyph: String) : Command(title, sub, glyph)
    }

    private fun span(s: String): Int? {
        var n = 0.0; var any = false
        for (m in Regex("(\\d+(?:\\.\\d+)?|\\ban?\\b|\\bhalf an\\b) ?-?(h(?:ours?|rs?)?|m(?:in(?:ute)?s?)?|s(?:ec(?:ond)?s?)?)\\b", RegexOption.IGNORE_CASE).findAll(s)) {
            val v = m.groupValues[1].toDoubleOrNull() ?: if (m.groupValues[1].startsWith("half")) 0.5 else 1.0
            n += v * when (m.groupValues[2].first().lowercaseChar()) { 'h' -> 3600; 'm' -> 60; else -> 1 }; any = true
        }
        return if (any && n in 1.0..86_400.0) n.toInt() else null
    }

    fun long(sec: Int) = listOfNotNull((sec / 3600).takeIf { it > 0 }?.let { "$it h" }, (sec / 60 % 60).takeIf { it > 0 }?.let { "$it min" }, (sec % 60).takeIf { it > 0 }?.let { "$it s" }).joinToString(" ")

    fun command(q: String, h24: Boolean, now: LocalDateTime = LocalDateTime.now()): Command? {
        val s = q.trim()
        val low = s.lowercase()
        fun clock(t: LocalTime) = t.format(DateTimeFormatter.ofPattern(if (h24) "HH:mm" else "h:mm a", Locale.getDefault()))
        if (Regex("\\b(timer|countdown timer)\\b|^remind me in\\b").containsMatchIn(low)) span(low)?.let { n ->
            return Command.Timer(n, Regex("^remind me in .*? to (.+)$").find(low)?.groupValues?.get(1) ?: "", "${long(n)} timer")
        }
        if (Regex("\\b(alarm|wake me)\\b").containsMatchIn(low)) (time(s) ?: Regex("(?:alarm|wake me(?: up)?)(?: for| at)? (\\d{1,2})$").find(low)?.groupValues?.get(1)?.toInt()?.takeIf { it in 0..23 }?.let { LocalTime.of(it, 0) to "" })?.let { (t, _) -> return Command.Alarm(t, "", "Alarm at ${clock(t)}") }
        val ev = Regex("^(?:new |add |create |an? )*(event|meeting|appointment|remind me to|remind me|reminder|schedule|calendar)\\b[: ]*(.*)$", RegexOption.IGNORE_CASE).find(s)
        if (ev != null && ev.groupValues[2].isNotBlank()) {
            val w = date(ev.groupValues[2], now)
            val what = tidy(w?.rest ?: ev.groupValues[2]).ifEmpty { ev.groupValues[1].replaceFirstChar { it.uppercase() } }
            val at = w?.let { Dates.long(it.at, it.at.year != now.year) + if (it.time) ", ${clock(it.at.toLocalTime())}" else "" }
            return Command.Event(w?.at, w != null && !w.time, what, what, (at ?: "Choose when") + " · Add to your calendar")
        }
        if (Regex("^(torch|flashlight|flash light)( on| off)?$").matches(low)) return Command.Do("do:torch", "Torch", "Turn it on or off", "light")
        return null
    }

    /** Takes the little words off both ends, and starts with a capital. */
    fun tidy(s: String): String = s.trim(' ', ',', '.', ':', '-', '!', '?', '"').replace(Regex("^(to|for|about|that|the|my|with|until|till)\\b ", RegexOption.IGNORE_CASE), "").replace(Regex(" (on|at|by|until|till|for|is|in)$", RegexOption.IGNORE_CASE), "").replace(Regex("\\s+"), " ").trim(' ', ',', ':').replaceFirstChar { it.uppercase() }

    // ---- answers

    private class Unit(val kind: Int, val factor: Double, val name: String, val add: Double = 0.0)
    private val units: Map<String, Unit> = HashMap<String, Unit>().also { m ->
        fun u(kind: Int, f: Double, name: String, vararg w: String, add: Double = 0.0) = w.forEach { m[it] = Unit(kind, f, name, add) }
        u(0, 0.001, "mm", "mm", "millimetre", "millimetres", "millimeter", "millimeters"); u(0, 0.01, "cm", "cm", "centimetre", "centimetres", "centimeter", "centimeters")
        u(0, 1.0, "m", "m", "metre", "metres", "meter", "meters"); u(0, 1000.0, "km", "km", "kms", "kilometre", "kilometres", "kilometer", "kilometers")
        u(0, 0.0254, "in", "inch", "inches", "in"); u(0, 0.3048, "ft", "ft", "foot", "feet"); u(0, 0.9144, "yd", "yd", "yard", "yards"); u(0, 1609.344, "mi", "mi", "mile", "miles")
        u(1, 0.001, "g", "g", "gram", "grams"); u(1, 1.0, "kg", "kg", "kgs", "kilo", "kilos", "kilogram", "kilograms"); u(1, 0.028349523125, "oz", "oz", "ounce", "ounces"); u(1, 0.45359237, "lb", "lb", "lbs"); u(1, 6.35029318, "st", "stone"); u(1, 1000.0, "t", "tonne", "tonnes")
        u(2, 0.001, "ml", "ml", "millilitre", "millilitres", "milliliter", "milliliters"); u(2, 1.0, "l", "l", "litre", "litres", "liter", "liters"); u(2, 0.2365882365, "cups", "cup", "cups"); u(2, 3.785411784, "gal", "gal", "gallon", "gallons"); u(2, 0.473176473, "pt", "pint", "pints"); u(2, 0.01478676478125, "tbsp", "tbsp", "tablespoon", "tablespoons"); u(2, 0.00492892159375, "tsp", "tsp", "teaspoon", "teaspoons")
        u(3, 1.0, "°C", "c", "°c", "celsius", "centigrade"); u(3, 5.0 / 9, "°F", "f", "°f", "fahrenheit", add = -32.0); u(3, 1.0, "K", "kelvin", add = -273.15)
        u(4, 1.0, "km/h", "km/h", "kmh", "kph"); u(4, 1.609344, "mph", "mph"); u(4, 3.6, "m/s", "m/s"); u(4, 1.852, "kn", "knots", "knot")
        u(5, 1.0, "MB", "mb", "megabyte", "megabytes"); u(5, 1000.0, "GB", "gb", "gigabyte", "gigabytes"); u(5, 1_000_000.0, "TB", "tb", "terabyte", "terabytes"); u(5, 0.001, "KB", "kb")
        u(6, 1.0, "m²", "sqm", "m2", "square metres", "square meters"); u(6, 0.09290304, "ft²", "sqft", "ft2", "square feet"); u(6, 4046.8564224, "acres", "acre", "acres"); u(6, 10_000.0, "ha", "hectare", "hectares")
    }

    private fun show(v: Double): String = Maths.format(if (kotlin.math.abs(v) >= 100) Math.round(v * 100) / 100.0 else java.math.BigDecimal(v).round(java.math.MathContext(5)).toDouble())

    /** "5 miles in km", "72 f to c", "180 cm in ft". */
    fun convert(q: String): Hit.Answer? {
        val m = Regex("^(-?[\\d.,]+) ?([a-z°/²2 ]+?) (?:to|in|into|as) ([a-z°/²2 ]+)$").find(q.trim().lowercase()) ?: return null
        val n = m.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
        val a = units[m.groupValues[2].trim()] ?: return null; val b = units[m.groupValues[3].trim()] ?: return null
        if (a.kind != b.kind || a === b) return null
        val v = (n + a.add) * a.factor / b.factor - b.add
        val ft = b.name == "ft" && a.name != "in"
        val s = show(v) + (if (b.name.startsWith("°")) "" else " ") + b.name
        val feet = if (ft) (Math.round(v * 12)).let { " · ${it / 12} ft ${it % 12} in" } else ""
        return Hit.Answer(s, "${show(n)}${if (a.name.startsWith("°")) "" else " "}${a.name} in ${b.name}$feet", show(v))
    }

    /** "time in Tokyo", "3pm Sydney in London". */
    fun timeIn(q: String, h24: Boolean, here: ZonedDateTime = ZonedDateTime.now()): Hit.Answer? {
        val s = q.trim().trimEnd('?')
        fun f(z: ZonedDateTime) = z.format(DateTimeFormatter.ofPattern(if (h24) "HH:mm" else "h:mm a", Locale.getDefault()))
        fun day(z: ZonedDateTime) = z.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault()) + " " + z.format(DateTimeFormatter.ofPattern("d MMM", Locale.getDefault()))
        Regex("^(?:what(?:'s| is)?(?: the)? )?time(?: is it| now)? (?:in|at) (.+)$|^(.+?) time$", RegexOption.IGNORE_CASE).find(s)?.let { m ->
            Places.find(m.groupValues[1].ifEmpty { m.groupValues[2] })?.let { (n, z) -> val t = here.withZoneSameInstant(ZoneId.of(z)); return Hit.Answer(f(t), "$n, ${day(t)}", f(t)) }
        }
        val t = time(s) ?: return null
        val m = Regex("^(?:in )?(.*?) ?(?:to|in) (.+)$", RegexOption.IGNORE_CASE).find(t.second.trim()) ?: return null
        val to = Places.find(m.groupValues[2]) ?: return null
        val from = if (m.groupValues[1].isBlank()) null else Places.find(m.groupValues[1]) ?: return null
        val a = here.withZoneSameInstant(from?.let { ZoneId.of(it.second) } ?: here.zone).with(t.first)
        val b = a.withZoneSameInstant(ZoneId.of(to.second))
        return Hit.Answer(f(b), "${f(a)} ${if (from == null) "here" else "in ${from.first}"} is ${day(b)} in ${to.first}", f(b))
    }

    /** "days until 25 december", "90 days from today", "what day is 3 march". */
    fun dayMaths(q: String, now: LocalDateTime = LocalDateTime.now()): Hit.Answer? {
        val s = q.trim().trimEnd('?'); val today = now.toLocalDate()
        fun d(x: LocalDate) = x.format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.getDefault()))
        Regex("^(?:how many )?(days|weeks) (?:until|till|to|since|from) (.+)$", RegexOption.IGNORE_CASE).find(s)?.let { m ->
            val w = date(m.groupValues[2], now)?.takeIf { it.rest.length < 24 } ?: return null
            val since = Regex("\\bsince\\b", RegexOption.IGNORE_CASE).containsMatchIn(s)
            val n = kotlin.math.abs(ChronoUnit.DAYS.between(today, if (since && w.at.toLocalDate() > today) w.at.toLocalDate().minusYears(1) else w.at.toLocalDate()))
            val t = if (m.groupValues[1].startsWith("w", true)) "${n / 7} weeks" + (if (n % 7 > 0) " ${n % 7} days" else "") else if (n == 1L) "1 day" else "$n days"
            return Hit.Answer(t, d(if (since && w.at.toLocalDate() > today) w.at.toLocalDate().minusYears(1) else w.at.toLocalDate()), "$n")
        }
        Regex("^(\\d+) (day|week|month|year)s? (from|after|before|ago)(?: (?:now|today|(.+)))?$", RegexOption.IGNORE_CASE).find(s)?.let { m ->
            val base = m.groupValues[4].ifBlank { null }?.let { date(it, now)?.at?.toLocalDate() ?: return null } ?: today
            val n = m.groupValues[1].toLong() * if (m.groupValues[3].lowercase() in listOf("before", "ago")) -1 else 1
            if (kotlin.math.abs(n) > 100_000) return null
            val r = when (m.groupValues[2].lowercase()) { "day" -> base.plusDays(n); "week" -> base.plusWeeks(n); "month" -> base.plusMonths(n); else -> base.plusYears(n) }
            return Hit.Answer(r.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault())), d(r), r.toString())
        }
        Regex("^(?:what|which) day (?:is|was) (.+)$", RegexOption.IGNORE_CASE).find(s)?.let { m -> val w = date(m.groupValues[1], now) ?: return null
            return Hit.Answer(w.at.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault()), d(w.at.toLocalDate()), d(w.at.toLocalDate())) }
        return null
    }
}
