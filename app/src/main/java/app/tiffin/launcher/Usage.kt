package app.tiffin.launcher

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors

/**
 * What one request used, as the service counted it. [input] leaves out what was [cached] or [written] to a cache, which have prices of their own.
 * [cost] is in dollars, for the services that say. [model] is the one that answered, when that can be another than was asked.
 */
class Spent(val input: Long = 0, val cached: Long = 0, val written: Long = 0, val out: Long = 0, val searches: Int = 0, val cost: Double? = null, val model: String = "")

/** What a model costs, in dollars for one token or one search. Some cost more for long prompts: [steps] has those, by length. */
class Rate(val input: Double, val out: Double, val cached: Double? = null, val written: Double? = null, val search: Double = 0.0, val steps: List<Pair<Long, Rate>> = emptyList()) {
    fun cost(s: Spent): Double {
        val r = steps.filter { s.input + s.cached + s.written >= it.first }.maxByOrNull { it.first }?.second ?: this
        return s.input * r.input + s.cached * (r.cached ?: r.input) + s.written * (r.written ?: r.input) + s.out * r.out + s.searches * search
    }
    fun toJson(): JSONObject = JSONObject().put("i", input).put("o", out).putOpt("c", cached).putOpt("w", written).put("s", search).put("x", JSONArray().also { a -> steps.forEach { a.put(it.second.toJson().put("n", it.first)) } })

    companion object {
        fun from(o: JSONObject): Rate = Rate(o.getDouble("i"), o.getDouble("o"), if (o.has("c")) o.getDouble("c") else null, if (o.has("w")) o.getDouble("w") else null, o.optDouble("s", 0.0),
            o.optJSONArray("x")?.let { a -> List(a.length()) { a.getJSONObject(it).let { x -> x.getLong("n") to from(x) } } } ?: emptyList())
        /** One model's prices as OpenRouter writes them, or null when it has none. */
        fun read(p: JSONObject): Rate? {
            fun d(o: JSONObject, k: String) = o.optString(k).toDoubleOrNull()?.takeIf { it >= 0 }
            val i = d(p, "prompt") ?: return null; val o = d(p, "completion") ?: return null
            val steps = p.optJSONArray("overrides")?.let { a -> (0 until a.length()).mapNotNull { n ->
                val x = a.getJSONObject(n); val min = x.optLong("min_prompt_tokens")
                if (min <= 0) null else min to Rate(d(x, "prompt") ?: i, d(x, "completion") ?: o, d(x, "input_cache_read") ?: d(p, "input_cache_read"), d(x, "input_cache_write") ?: d(p, "input_cache_write"))
            } } ?: emptyList()
            return Rate(i, o, d(p, "input_cache_read"), d(p, "input_cache_write"), d(p, "web_search") ?: 0.0, steps)
        }
    }
}

/** Today's list prices of the models. They come from OpenRouter's public list, which passes on what the makers charge and is told nothing. Off the main thread. */
object Prices {
    private const val LIST = "https://openrouter.ai/api/v1/models"
    private var rates: Map<String, Rate> = emptyMap()
    private var at = 0L
    private var tried = 0L

    /** Reads the kept list, and asks for a new one when that is more than a day old. */
    @Synchronized fun load(ctx: Context) {
        val now = System.currentTimeMillis(); val f = File(ctx.filesDir, "prices.json")
        if (at == 0L) try { val o = JSONObject(f.readText()); val m = o.getJSONObject("m"); rates = m.keys().asSequence().associateWith { Rate.from(m.getJSONObject(it)) }; at = o.getLong("t") } catch (_: Exception) {}
        if (now - at < 86_400_000L || now - tried < 600_000L) return
        tried = now
        try {
            val c = URL(LIST).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000; c.readTimeout = 20_000; c.setRequestProperty("User-Agent", "AI-Launcher/1.0")
            val got = try { read(JSONObject(c.inputStream.bufferedReader().use { it.readText() })) } finally { c.disconnect() }
            if (got.isEmpty()) return
            rates = got; at = now
            val m = JSONObject(); got.forEach { (k, r) -> m.put(k, r.toJson()) }
            val t = File(ctx.filesDir, "prices.tmp"); t.writeText(JSONObject().put("t", now).put("m", m).toString()); t.renameTo(f)
        } catch (_: Exception) {}
    }

    fun read(o: JSONObject): Map<String, Rate> {
        val out = HashMap<String, Rate>(); val a = o.getJSONArray("data")
        for (i in 0 until a.length()) { val m = a.getJSONObject(i); val id = m.getString("id"); if (':' !in id) m.optJSONObject("pricing")?.let { Rate.read(it) }?.let { out[plain(id)] = it } }
        return out
    }

    /** Makers write "claude-opus-5-6-20261201" where the list has "anthropic/claude-opus-5.6". */
    fun plain(id: String) = id.lowercase().removePrefix("~").replace(Regex("[-@](\\d{8}|\\d{4}-\\d\\d-\\d\\d)$"), "").replace('.', '-')

    @Synchronized fun of(s: Service, model: String): Rate? = find(rates, s, model)

    fun find(rates: Map<String, Rate>, s: Service, model: String): Rate? {
        val maker = when (s) { Service.CLAUDE -> "anthropic"; Service.OPENAI -> "openai"; Service.GEMINI -> "google"; Service.GROK -> "x-ai"; Service.META -> "meta"; Service.PERPLEXITY -> "perplexity"; Service.OPENROUTER -> ""; else -> return null }
        val id = plain(if ('/' in model || maker.isEmpty()) model else "$maker/$model")
        return rates[id] ?: rates[id.removeSuffix("-preview")] ?: rates["$id-preview"] ?: rates["$id-latest"]
    }
}

/** One answer in the books: which model, how much it read and wrote, and what that cost. Never what was asked. */
class Use(val at: Long, val service: String, val model: String, val name: String, val kind: Kind, val took: Long, val spent: Spent, val plan: Boolean, val sure: Sure) {
    enum class Kind(val title: String) { CHAT("Questions"), COMBINE("Combined answers"), CREATE("Created with AI"), DICTATE("Dictation") }
    /** Where the cost comes from: the service said so, it was worked out from the tokens, or even those had to be guessed. */
    enum class Sure { SAID, COUNTED, GUESSED }
    /** What the user pays for it: nothing on a plan they already have. */
    val paid get() = if (plan) 0.0 else spent.cost ?: 0.0
    val tokens get() = spent.input + spent.cached + spent.written + spent.out
    val priced get() = spent.cost != null

    fun with(cost: Double) = Use(at, service, model, name, kind, took, Spent(spent.input, spent.cached, spent.written, spent.out, spent.searches, cost), plan, sure)
    fun toJson(): JSONObject = JSONObject().put("t", at).put("s", service).put("m", model).put("n", name).put("k", kind.name).put("ms", took).put("i", spent.input).put("c", spent.cached).put("w", spent.written).put("o", spent.out)
        .put("f", spent.searches).putOpt("d", spent.cost).put("p", plan).put("u", sure.name)

    companion object {
        fun from(o: JSONObject) = Use(o.getLong("t"), o.getString("s"), o.getString("m"), o.getString("n"), Kind.valueOf(o.getString("k")), o.optLong("ms"),
            Spent(o.optLong("i"), o.optLong("c"), o.optLong("w"), o.optLong("o"), o.optInt("f"), if (o.has("d")) o.getDouble("d") else null), o.optBoolean("p"), Sure.valueOf(o.getString("u")))

        /** Puts the requests behind one answer together. Each is priced on its own, as long prompts can cost more. [rate] knows the prices. */
        fun of(at: Long, by: Pick, s: Service, kind: Kind, took: Long, all: List<Spent>, guessed: Boolean, plan: Boolean, rate: (String) -> Rate?): Use {
            var said = true
            val costs = all.map { x -> x.cost ?: run { said = false; if (s == Service.OWN) 0.0 else if (x.input + x.cached + x.written + x.out == 0L) null else (rate(x.model.ifEmpty { by.id }) ?: rate(by.id))?.cost(x) } }
            val cost = if (all.isEmpty() || costs.any { it == null }) null else costs.sumOf { it!! }
            return Use(at, s.id, by.id, by.name, kind, took, Spent(all.sumOf { it.input }, all.sumOf { it.cached }, all.sumOf { it.written }, all.sumOf { it.out }, all.sumOf { it.searches }, cost), plan, if (guessed) Sure.GUESSED else if (said) Sure.SAID else Sure.COUNTED)
        }
    }
}

/** The books: a line for each answer, kept on this phone only. Deleting a chat leaves its lines, as the money is spent all the same. */
object Usage {
    private val io = Executors.newSingleThreadExecutor()
    private val ui by lazy { Handler(Looper.getMainLooper()) }
    /** Everything so far, oldest first. Main thread only. */
    var all: List<Use> = emptyList()
        private set
    private var read = false
    val watchers = LinkedHashSet<() -> Unit>()
    private fun tell() = watchers.toList().forEach { it() }
    private fun file(ctx: Context) = File(ctx.filesDir, "usage.jsonl")

    /** Services that don't say how much was read and written. */
    fun silent(s: Service) = s == Service.CURSOR || s == Service.TYPINGMIND || s == Service.COPILOT

    fun load(ctx: Context) {
        if (read) return
        read = true
        val app = ctx.applicationContext
        io.execute {
            var l = try { file(app).readLines().mapNotNull { try { Use.from(JSONObject(it)) } catch (_: Exception) { null } } } catch (_: Exception) { emptyList() }
            // An answer from when there was no price list yet gets its price now.
            fun open(u: Use) = !u.priced && u.tokens > 0
            if (l.any { open(it) }) {
                Prices.load(app)
                var found = false
                l = l.map { u -> if (!open(u)) u else Service.of(u.service)?.let { Prices.of(it, u.model) }?.let { found = true; u.with(it.cost(u.spent)) } ?: u }
                if (found) try { val t = File(app.filesDir, "usage.tmp"); t.writeText(l.joinToString("") { it.toJson().toString() + "\n" }); t.renameTo(file(app)) } catch (_: Exception) {}
            }
            // What came in while this was read is in the file already, or is written after it.
            ui.post { val had = l.mapTo(HashSet()) { it.at to it.model }; all = l + all.filter { (it.at to it.model) !in had }; tell() }
        }
    }

    /** Writes an answer down. [done] hears on the main thread what it came to. */
    fun add(ctx: Context, by: Pick, kind: Use.Kind, took: Long, spent: List<Spent>, guessed: Boolean, plan: Boolean, done: (Use) -> Unit = {}) {
        val s = by.service ?: return; val app = ctx.applicationContext; val now = System.currentTimeMillis()
        io.execute {
            if (spent.any { it.cost == null } && s != Service.OWN && !silent(s)) Prices.load(app)
            val u = Use.of(now, by, s, kind, took, spent, guessed, plan) { Prices.of(s, it) }
            try { file(app).appendText(u.toJson().toString() + "\n") } catch (_: Exception) {}
            ui.post { all = all + u; done(u); tell() }
        }
    }

    fun clear(ctx: Context) { val app = ctx.applicationContext; all = emptyList(); io.execute { file(app).delete() }; tell() }

    /** A stopped answer comes without its bill. Four letters are about one token. */
    fun guess(a: Asking, text: Int) = Spent(input = (a.system.length + a.turns.sumOf { it.text.length }) / 4L, out = text / 4L)

    fun money(d: Double): String = if (d <= 0.0) "$0" else if (d < 0.001) "<$0.001" else "$" + String.format(Locale.US, if (d < 0.1) "%.3f" else "%,.2f", d)
    fun count(n: Long): String = if (n < 1000) "$n" else if (n < 999_950) String.format(Locale.US, if (n < 10_000) "%.1fK" else "%.0fK", n / 1e3) else String.format(Locale.US, "%.1fM", n / 1e6)
}

/** The stretches of time the usage page can show. */
enum class Span(val title: String) { DAY("Day"), WEEK("7 days"), MONTH("Month"), YEAR("Year"), ALL("All") }

/** One such stretch, cut into the [starts] of its bars. It ends at [end], which is left out. */
class Window(val span: Span, val title: String, val starts: List<LocalDateTime>, val end: LocalDateTime) {
    private val zone = ZoneId.systemDefault()
    private val edges = starts.map { it.atZone(zone).toInstant().toEpochMilli() }
    val from = edges.first()
    val until = end.atZone(zone).toInstant().toEpochMilli()
    fun has(t: Long) = t in from until until
    /** Which bar a moment falls in. */
    fun slot(t: Long): Int = edges.binarySearch(t).let { if (it >= 0) it else -it - 2 }
    private fun f(p: String, d: LocalDateTime) = d.format(DateTimeFormatter.ofPattern(p))
    /** A bar's name in full, and the short one under the chart. */
    fun name(i: Int): String { val d = starts[i]; return when (span) { Span.DAY -> f("HH:00", d) + " to " + f("HH:00", d.plusHours(1)); Span.WEEK, Span.MONTH -> f("EEE d MMM", d); else -> f("MMMM yyyy", d) } }
    fun tick(i: Int): String? { val d = starts[i]; return when (span) {
        Span.DAY -> if (d.hour % 6 == 0) f("HH:00", d) else null
        Span.WEEK -> f("EEE", d)
        Span.MONTH -> if (d.dayOfMonth == 1 || d.dayOfMonth % 7 == 1) "${d.dayOfMonth}" else null
        Span.YEAR -> f("MMMMM", d)
        Span.ALL -> if (starts.size <= 8 || i % ((starts.size + 5) / 6) == 0) f("MMM", d) else null
    } }

    companion object {
        /** The stretch [back] steps ago, seen from [today]. [first] is the first day there is anything from. */
        fun of(span: Span, back: Int, today: LocalDate, first: LocalDate = today): Window {
            val b = back.toLong()
            fun f(p: String, d: LocalDate) = d.format(DateTimeFormatter.ofPattern(p))
            return when (span) {
                Span.DAY -> { val d = today.minusDays(b); Window(span, if (back == 0) "Today" else if (back == 1) "Yesterday" else f(if (d.year == today.year) "EEE d MMM" else "d MMM yyyy", d), List(24) { d.atTime(it, 0) }, d.plusDays(1).atStartOfDay()) }
                Span.WEEK -> { val e = today.minusDays(7 * b); val d = e.minusDays(6); Window(span, if (back == 0) "Last 7 days" else f("d MMM", d) + " to " + f("d MMM", e), List(7) { d.plusDays(it.toLong()).atStartOfDay() }, e.plusDays(1).atStartOfDay()) }
                Span.MONTH -> { val d = today.withDayOfMonth(1).minusMonths(b); Window(span, f("MMMM yyyy", d), List(d.lengthOfMonth()) { d.plusDays(it.toLong()).atStartOfDay() }, d.plusMonths(1).atStartOfDay()) }
                Span.YEAR -> { val d = today.withDayOfYear(1).minusYears(b); Window(span, "${d.year}", List(12) { d.plusMonths(it.toLong()).atStartOfDay() }, d.plusYears(1).atStartOfDay()) }
                Span.ALL -> {
                    val end = today.withDayOfMonth(1).plusMonths(1); var d = first.withDayOfMonth(1); val s = ArrayList<LocalDateTime>()
                    while (d < end) { s.add(d.atStartOfDay()); d = d.plusMonths(1) }
                    Window(span, "Since " + f("d MMM yyyy", first), s, end.atStartOfDay())
                }
            }
        }
    }
}
