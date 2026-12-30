package app.tiffin.launcher

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

/** What AI Launcher can keep an eye on. [every] is how long it normally waits between two looks, in minutes; [least] is the shortest it ever waits. */
enum class WatchKind(val id: String, val title: String, val about: String, val glyph: String, val color: Int, val every: Int, val least: Int, val example: String) {
    SHOP("shop", "Price or stock", "When it gets cheaper or comes back", "cart", 0xFFEE8B21.toInt(), 6 * 60, 120, ""),
    RATE("rate", "Exchange rate", "When a currency reaches your number", "swap", 0xFF219360.toInt(), 12 * 60, 60, "Tell me when 1 AUD is worth more than 190 PKR"),
    SKY("sky", "Weather", "Rain, heat, frost or wind ahead", "sun", 0xFF269FD8.toInt(), 3 * 60, 60, "Tell me if rain is likely tomorrow between 3pm and 5pm"),
    FEED("feed", "Topic", "New stories about what you follow", "news", 0xFFE94660.toInt(), 3 * 60, 60, "Keep me posted on foldable phones"),
    CODE("code", "GitHub project", "When a new version is out", "branch", 0xFF605BEA.toInt(), 4 * 60, 60, "Tell me when there is a new release of github.com/LawnchairLauncher/lawnchair"),
    PAGE("page", "Web page", "When what it says changes", "web", 0xFF2675ED.toInt(), 8 * 60, 120, ""),
    AIR("air", "Air quality", "When the air turns bad", "cloud", 0xFF159C96.toInt(), 2 * 60, 60, "Tell me when the air quality becomes unhealthy");
    /** New things turn up in these. The others have a value that goes up and down. */
    val list get() = this == FEED || this == CODE
    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } }
}

/** How a value is compared. */
enum class Op(val id: String) {
    OVER("over"), LEAST("least"), UNDER("under"), MOST("most"), REACH("reach"), IN("in"), OUT("out"), UP("up"), DOWN("down"), CHANGE("change");
    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } }
}

/** A condition. It is data, looked at by [WatchJudge]; nothing in it can run. */
sealed class Rule {
    /** [field] compared with [a], or with [a] and [b] for a range. [Op.UP] and [Op.DOWN] are in percent of where it started. */
    class Test(val field: String, val op: Op, val a: Double = 0.0, val b: Double = 0.0) : Rule()
    class Both(val all: List<Rule>) : Rule()
    class Either(val any: List<Rule>) : Rule()

    fun tests(): List<Test> = when (this) { is Test -> listOf(this); is Both -> all.flatMap { it.tests() }; is Either -> any.flatMap { it.tests() } }

    fun toJson(): JSONObject = when (this) {
        is Test -> JSONObject().put("f", field).put("o", op.id).put("a", a).put("b", b)
        is Both -> JSONObject().put("all", JSONArray().also { l -> all.forEach { l.put(it.toJson()) } })
        is Either -> JSONObject().put("any", JSONArray().also { l -> any.forEach { l.put(it.toJson()) } })
    }

    companion object {
        const val MOST = 6
        /** Null when it isn't a condition AI Launcher knows, or is nested too deep. */
        fun from(o: JSONObject?, deep: Int = 0): Rule? {
            if (o == null || deep > 2) return null
            fun list(a: JSONArray): List<Rule>? = (0 until a.length()).map { from(a.optJSONObject(it), deep + 1) ?: return null }.takeIf { it.isNotEmpty() && it.size <= MOST }
            o.optJSONArray("all")?.let { return Both(list(it) ?: return null) }
            o.optJSONArray("any")?.let { return Either(list(it) ?: return null) }
            val a = o.optDouble("a", 0.0); val b = o.optDouble("b", 0.0)
            return Test(o.optString("f").ifEmpty { return null }, Op.of(o.optString("o")) ?: return null, a, b).takeIf { a.isFinite() && b.isFinite() }
        }
    }
}

/**
 * When the weather matters. [day] is a date, two dates with a slash between them, "daily", "weekdays", "weekends", or empty for the next
 * 24 hours. [from] and [to] are minutes after midnight, in the time zone of the place.
 */
class WatchSpan(val day: String = "", val from: Int = 0, val to: Int = 24 * 60) {
    val again get() = day == "daily" || day == "weekdays" || day == "weekends"

    /** The stretch that is meant now, or null when it is over for good. */
    fun next(now: ZonedDateTime): Pair<ZonedDateTime, ZonedDateTime>? {
        if (day.isEmpty()) return now to now.plusHours(24)
        val zone = now.zone
        fun at(d: LocalDate, min: Int): ZonedDateTime = if (min >= 24 * 60) d.plusDays(1).atStartOfDay(zone) else d.atTime(min / 60, min % 60).atZone(zone)
        // After midnight means the next day.
        fun end(d: LocalDate) = at(if (to <= from) d.plusDays(1) else d, to)
        if (again) {
            for (n in 0L..7L) {
                val d = now.toLocalDate().plusDays(n)
                val off = d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY
                if ((day == "weekdays" && off) || (day == "weekends" && !off)) continue
                if (end(d) > now) return at(d, from) to end(d)
            }
            return null
        }
        return try {
            val a = LocalDate.parse(day.substringBefore('/')); val b = LocalDate.parse(day.substringAfter('/'))
            (at(a, from) to end(b)).takeIf { it.second > now && b >= a }
        } catch (_: Exception) { null }
    }

    fun ok() = from in 0..1440 && to in 0..1440 && (day.isEmpty() || again || try { LocalDate.parse(day.substringBefore('/')); LocalDate.parse(day.substringAfter('/')); true } catch (_: Exception) { false })
}

/** One thing to keep an eye on, as the user set it up. What was seen is kept apart, in [WatchState]. */
class Watch(val id: String = UUID.randomUUID().toString().take(12), var kind: WatchKind) {
    var name = ""
    /** The user's own words. */
    var said = ""
    // Exchange rate; [quote] is also the currency of a price.
    var base = ""; var quote = ""; var amount = 1.0
    // Weather and air
    var lat = 0.0; var lon = 0.0; var place = ""; var span = WatchSpan(); var fahrenheit = false
    /** The page, feed or shop. */
    var url = ""
    /** owner/name on GitHub. */
    var repo = ""
    var pre = false
    /** Which version of a product, or the line of a page. Empty for the only one, or for all of the page. */
    var pick = ""
    /** Words to look for, one of which has to be there, and words that rule something out. On a page: a phrase that appears. */
    var words: List<String> = emptyList()
    var without: List<String> = emptyList()
    /** On a page: tell when [words] disappear, not when they appear. */
    var gone = false
    var rule: Rule? = null
    /** Over after the first time. */
    var once = false
    var pace = AUTO
    var tell = NOW
    /** When it ends by itself, or 0. */
    var until = 0L
    var important = false
    /** Only stories that several papers have. */
    var big = false
    var paused = false
    /** Why it is over: "" while it isn't, else "met", "past" or "kept" when the user put it away. */
    var over = ""
    /** Came with a layout from another phone. It waits here until the user starts it. */
    var other = false
    var made = 0L

    val live get() = !paused && !other && over.isEmpty()

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("k", kind.id); put("n", name); put("s", said); put("made", made)
        fun s(k: String, v: String) { if (v.isNotEmpty()) put(k, v) }
        fun b(k: String, v: Boolean) { if (v) put(k, true) }
        s("b", base); s("q", quote); if (amount != 1.0) put("am", amount)
        if (kind == WatchKind.SKY || kind == WatchKind.AIR) { put("la", lat); put("lo", lon); s("pl", place); put("d", span.day); put("df", span.from); put("dt", span.to); b("fh", fahrenheit) }
        s("u", url); s("r", repo); b("pre", pre); s("pk", pick); b("g", gone)
        if (words.isNotEmpty()) put("w", JSONArray(words)); if (without.isNotEmpty()) put("x", JSONArray(without))
        rule?.let { put("c", it.toJson()) }
        b("once", once); put("p", pace); put("t", tell); if (until > 0) put("e", until); b("i", important); b("bg", big); b("z", paused); s("o", over); b("ot", other)
    }

    fun copy(): Watch = from(toJson())!!
    fun zone(state: WatchState?): ZoneId = try { ZoneId.of(state?.texts?.get("zone") ?: "") } catch (_: Exception) { ZoneId.systemDefault() }

    /** What it still needs before it can start, or null. The same for a sentence, the editor and what an AI proposes. */
    fun missing(): String? = when {
        kind == WatchKind.RATE && (base.length != 3 || quote.length != 3 || base == quote) -> "Choose two currencies"
        kind == WatchKind.RATE && (!amount.isFinite() || amount <= 0) -> "Enter an amount"
        (kind == WatchKind.SKY || kind == WatchKind.AIR) && place.isEmpty() -> "Choose a place"
        kind == WatchKind.SKY && !span.ok() -> "Choose a day"
        kind == WatchKind.CODE && !repo.matches(REPO) -> "Choose a project"
        kind == WatchKind.FEED && url.isEmpty() -> "Enter a topic"
        (kind == WatchKind.SHOP || kind == WatchKind.PAGE) && url.isEmpty() -> "Add the link"
        url.isNotEmpty() && Guard.why(url) != null -> Guard.why(url)
        rule.let { r -> r == null && kind in listOf(WatchKind.RATE, WatchKind.SKY, WatchKind.AIR, WatchKind.SHOP) } -> "Choose when to tell you"
        rule?.tests()?.any { it.field !in fields(kind) } == true -> "Choose when to tell you"
        rule?.tests()?.any { (it.op == Op.UP || it.op == Op.DOWN) && it.a <= 0 } == true -> "Enter a percentage"
        rule?.tests()?.any { it.field == "price" && it.op in listOf(Op.UNDER, Op.MOST, Op.OVER, Op.LEAST) && it.a <= 0 } == true -> "Enter a price"
        else -> null
    }

    companion object {
        const val AUTO = 0; const val SAVER = 1; const val BALANCED = 2; const val OFTEN = 3; const val BY_HAND = 4
        const val NOW = 0; const val MORNING = 1; const val EVENING = 2; const val SILENT = 3
        val REPO = Regex("[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9._-]{1,100}")

        fun fields(k: WatchKind): List<String> = when (k) {
            WatchKind.RATE -> listOf("value"); WatchKind.SKY -> listOf("rain", "high", "low", "wind", "storm", "snow"); WatchKind.AIR -> listOf("aqi")
            WatchKind.SHOP -> listOf("price", "stock"); WatchKind.PAGE -> listOf("number"); else -> emptyList()
        }

        /** Reads one, and leaves out anything that isn't what it should be. */
        fun from(o: JSONObject?): Watch? = try {
            if (o == null) null else WatchKind.of(o.optString("k"))?.let { k ->
                Watch(o.getString("id").take(40), k).apply {
                    fun list(key: String) = o.optJSONArray(key)?.let { a -> List(a.length()) { a.getString(it).take(80) } }?.filter { it.isNotBlank() }?.take(12) ?: emptyList()
                    name = o.optString("n").take(120); said = o.optString("s").take(600); made = o.optLong("made")
                    base = o.optString("b").take(3); quote = o.optString("q").take(3); amount = o.optDouble("am", 1.0)
                    lat = o.optDouble("la", 0.0).coerceIn(-90.0, 90.0); lon = o.optDouble("lo", 0.0).coerceIn(-180.0, 180.0); place = o.optString("pl").take(80)
                    span = WatchSpan(o.optString("d"), o.optInt("df", 0), o.optInt("dt", 1440)); fahrenheit = o.optBoolean("fh")
                    url = o.optString("u").take(2000); repo = o.optString("r").take(140); pre = o.optBoolean("pre"); pick = o.optString("pk").take(300); gone = o.optBoolean("g")
                    words = list("w"); without = list("x"); rule = Rule.from(o.optJSONObject("c"))
                    once = o.optBoolean("once"); pace = o.optInt("p").coerceIn(0, 4); tell = o.optInt("t").coerceIn(0, 3); until = o.optLong("e")
                    important = o.optBoolean("i"); big = o.optBoolean("bg"); paused = o.optBoolean("z"); over = o.optString("o"); other = o.optBoolean("ot")
                }
            }
        } catch (_: Exception) { null }
    }
}

/** Something that turned up in a feed or a list of releases. */
class Find(val id: String, val title: String, val url: String, val at: Long, val text: String = "", val from: String = "")

/** What one look brought. [at] is when the source says this was so. */
class Seen(val at: Long, val values: Map<String, Double> = emptyMap(), val texts: Map<String, String> = emptyMap(), val finds: List<Find> = emptyList(), val lines: List<String> = emptyList(),
    /** When the source has something new, if it says. */
    val next: Long = 0L,
    /** The source says nothing changed since the last look. */
    val same: Boolean = false,
    /** What the server calls this version. */
    val tag: String = "",
    /** The parts a page has, or the versions a product comes in, to choose from. */
    val picks: List<WatchPick> = emptyList())

/** A version of a product, or a part of a page. [sure] is how clearly the page says so: 2 clear, 1 likely. */
class WatchPick(val key: String, val name: String, val price: Double? = null, val currency: String = "", val stock: Boolean? = null, val sure: Int = 2)

/** Something worth telling. [key] stands for the event itself, so the same one can never be told twice. A story has a time of its own, [at]; when to tell goes by when it was [found]. */
class WatchNews(val key: String, val watch: String, val at: Long, val title: String, val body: String, val url: String = "", var told: Boolean = false, var read: Boolean = false, val less: Boolean = false, val found: Long = at)

/** What a watch remembers between two looks. Stays on the phone. */
class WatchState {
    /** Where percentages count from. */
    var first: Map<String, Double> = emptyMap()
    var last: Map<String, Double> = emptyMap()
    /** The value before the last change, to say how far it moved. */
    var before: Map<String, Double> = emptyMap()
    var texts: Map<String, String> = emptyMap()
    var at = 0L
    var okAt = 0L
    var tryAt = 0L
    var next = 0L
    var fails = 0
    /** Why the last look didn't work, as the name of a [Why], and in words. */
    var why = ""; var trouble = ""
    /** 1 while the condition is true, 0 while it isn't, -1 when that isn't known. */
    var met = -1
    var armed = true
    var firedAt = 0L
    /** The day the weather was last told for. */
    var firedFor = ""
    var ids: List<String> = emptyList()
    var lines: List<String> = emptyList()
    /** Lines of a page that change by themselves all the time. */
    var noise: List<String> = emptyList()
    /** Lines that were different the last time. Once more, and they are noise. */
    var hot: List<String> = emptyList()
    /** What the server calls the version seen last, so it can answer that nothing is new. */
    var tag = ""
    var quietUntil = 0L
    /** A price that looks wrong, until a second look says the same. */
    var doubt = 0.0

    fun toJson(): String = JSONObject().apply {
        fun m(v: Map<String, Double>) = JSONObject().also { o -> v.forEach { (k, x) -> if (x.isFinite()) o.put(k, x) } }
        put("f", m(first)); put("l", m(last)); put("b", m(before)); put("x", JSONObject(texts as Map<*, *>)); put("at", at); put("ok", okAt); put("try", tryAt); put("n", next); put("fl", fails); put("w", why); put("tr", trouble)
        put("m", met); put("ar", armed); put("fa", firedAt); put("ff", firedFor); put("ids", JSONArray(ids)); put("li", JSONArray(lines)); put("no", JSONArray(noise)); put("ho", JSONArray(hot)); put("tg", tag); put("q", quietUntil); put("d", doubt)
    }.toString()

    companion object {
        fun from(s: String?): WatchState = WatchState().apply {
            try {
                val o = JSONObject(s ?: return@apply)
                fun m(k: String) = o.optJSONObject(k)?.let { x -> x.keys().asSequence().associateWith { x.getDouble(it) } } ?: emptyMap()
                fun l(k: String) = o.optJSONArray(k)?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList()
                first = m("f"); last = m("l"); before = m("b"); texts = o.optJSONObject("x")?.let { x -> x.keys().asSequence().associateWith { x.getString(it) } } ?: emptyMap()
                at = o.optLong("at"); okAt = o.optLong("ok"); tryAt = o.optLong("try"); next = o.optLong("n"); fails = o.optInt("fl"); why = o.optString("w"); trouble = o.optString("tr")
                met = o.optInt("m", -1); armed = o.optBoolean("ar", true); firedAt = o.optLong("fa"); firedFor = o.optString("ff"); ids = l("ids"); lines = l("li"); noise = l("no"); hot = l("ho"); tag = o.optString("tg"); quietUntil = o.optLong("q"); doubt = o.optDouble("d", 0.0)
            } catch (_: Exception) {}
        }
    }
}
