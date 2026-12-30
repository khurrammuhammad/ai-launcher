package app.tiffin.launcher

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Where a kind of watch looks. A source only says which address to fetch and how to read the answer. Fetching, sharing one answer between
 * watches, comparing, telling and drawing are the same for all. How to add one is in docs/ai-watch.md.
 */
interface WatchSource {
    /** Who is asked, for the user. */
    fun who(w: Watch): String
    /** The one address that is fetched. Watches with the same one share the answer. */
    fun address(w: Watch, s: WatchState, now: Long): String
    /** Reads the answer. Throws [Trouble] when it isn't what it should be. */
    fun read(w: Watch, s: WatchState, page: Web.Page, now: Long): Seen
    /** A page to open for the user. */
    fun page(w: Watch, s: WatchState): String = w.url
    val accept: String get() = "*/*"
    val most: Int get() = 2_000_000
    /** The answer is good until the time it names, for everyone who asks. */
    val lasts: Boolean get() = false
    /** Has values over time that make a chart. */
    val chart: String? get() = null

    companion object {
        fun of(k: WatchKind): WatchSource = when (k) { WatchKind.RATE -> RateSource; WatchKind.SKY -> SkySource; WatchKind.AIR -> AirSource; WatchKind.CODE -> CodeSource; WatchKind.FEED -> FeedSource; WatchKind.SHOP -> ShopSource; WatchKind.PAGE -> PageSource }
    }
}

private fun json(s: String): JSONObject = try { JSONObject(s) } catch (_: Exception) { throw Trouble(Why.BAD) }

/** Reference rates that change once a day. */
object RateSource : WatchSource {
    const val URL = "https://open.er-api.com/v6/latest/USD"
    override fun who(w: Watch) = "exchangerate-api.com, once a day"
    override fun address(w: Watch, s: WatchState, now: Long) = URL
    override fun page(w: Watch, s: WatchState) = "https://www.exchangerate-api.com"
    override val lasts get() = true
    override val chart get() = "value"
    override fun read(w: Watch, s: WatchState, page: Web.Page, now: Long): Seen {
        val o = json(page.body)
        if (o.optString("result") != "success") throw Trouble(Why.BAD)
        val r = o.optJSONObject("rates") ?: throw Trouble(Why.BAD)
        val v = Money.rate(r, w.base, w.quote) * w.amount
        if (!v.isFinite() || v <= 0) throw Trouble(Why.LOST, "There is no rate for ${w.base} and ${w.quote}")
        return Seen(o.optLong("time_last_update_unix") * 1000, mapOf("value" to v), next = o.optLong("time_next_update_unix") * 1000)
    }
}

object SkySource : WatchSource {
    const val FAR = 16
    override fun who(w: Watch) = "Open-Meteo forecast"
    override fun page(w: Watch, s: WatchState) = "https://open-meteo.com"
    override fun address(w: Watch, s: WatchState, now: Long): String {
        val z = w.zone(s); val n = Instant.ofEpochMilli(now).atZone(z)
        val need = w.span.next(n)?.let { ChronoUnit.DAYS.between(n.toLocalDate(), it.second.toLocalDate()).toInt() + 2 } ?: 3
        val days = if (need <= 3) 3 else if (need <= 7) 7 else FAR
        return "https://api.open-meteo.com/v1/forecast?latitude=${round(w.lat)}&longitude=${round(w.lon)}&hourly=temperature_2m,precipitation_probability,weather_code,wind_gusts_10m&forecast_days=$days&timeformat=unixtime&timezone=auto"
    }
    fun round(v: Double): String = String.format(Locale.US, "%.2f", v)

    override fun read(w: Watch, s: WatchState, page: Web.Page, now: Long): Seen {
        val o = json(page.body); val h = o.optJSONObject("hourly") ?: throw Trouble(Why.BAD)
        val zone = o.optString("timezone").ifEmpty { "UTC" }
        val z = try { ZoneId.of(zone) } catch (_: Exception) { ZoneId.of("UTC") }
        val (a, b) = w.span.next(Instant.ofEpochMilli(now).atZone(z)) ?: return Seen(now, texts = mapOf("zone" to zone))
        val t = h.optJSONArray("time") ?: throw Trouble(Why.BAD)
        fun col(k: String) = h.optJSONArray(k)
        val rain = col("precipitation_probability"); val temp = col("temperature_2m"); val code = col("weather_code"); val gust = col("wind_gusts_10m")
        val day = if (w.span.day.isEmpty()) "" else a.toLocalDate().toString()
        // An hour that has begun still counts, and the one that starts as the stretch ends doesn't.
        val from = a.toEpochSecond().let { it - it % 3600 }; val to = b.toEpochSecond()
        val at = (0 until t.length()).filter { t.optLong(it) in from until to && t.optLong(it) * 1000 > now - 3_600_000L }
        val head = mapOf("zone" to zone, "day" to day, "when" to label(w.span, a, b))
        if (at.isEmpty()) return Seen(now, texts = head + ("wait" to "1"))
        fun best(c: JSONArray?, low: Boolean = false): Pair<Double, Int>? = at.mapNotNull { i -> c?.optDouble(i, Double.NaN)?.takeIf { it.isFinite() }?.let { it to i } }.let { l -> if (low) l.minByOrNull { it.first } else l.maxByOrNull { it.first } }
        fun hour(i: Int) = "${t.optLong(i) * 1000}"
        val v = LinkedHashMap<String, Double>(); val x = HashMap<String, String>(head)
        best(rain)?.let { v["rain"] = it.first; x["rainAt"] = hour(it.second) }
        best(temp)?.let { v["high"] = it.first; x["highAt"] = hour(it.second) }
        best(temp, true)?.let { v["low"] = it.first; x["lowAt"] = hour(it.second) }
        best(gust)?.let { v["wind"] = it.first; x["windAt"] = hour(it.second) }
        val codes = at.mapNotNull { i -> code?.optInt(i, -1)?.takeIf { it >= 0 }?.let { it to i } }
        val storm = codes.firstOrNull { it.first in STORM }; val snow = codes.firstOrNull { it.first in SNOW }
        if (codes.isNotEmpty()) { v["storm"] = if (storm != null) 1.0 else 0.0; v["snow"] = if (snow != null) 1.0 else 0.0 }
        storm?.let { x["stormAt"] = hour(it.second); x["stormIs"] = Weather(0.0, 0.0, it.first, true, "", 0L).condition() }; snow?.let { x["snowAt"] = hour(it.second) }
        if (v.isEmpty()) throw Trouble(Why.BAD)
        return Seen(now, v, x)
    }
    private val STORM = setOf(65, 66, 67, 75, 82, 86, 95, 96, 99)
    private val SNOW = setOf(71, 73, 75, 77, 85, 86)

    fun label(s: WatchSpan, a: ZonedDateTime, b: ZonedDateTime): String {
        if (s.day.isEmpty()) return "in the next 24 hours"
        val l = Locale.getDefault()
        val d = a.dayOfWeek.getDisplayName(TextStyle.SHORT, l) + " " + a.dayOfMonth + " " + a.month.getDisplayName(TextStyle.SHORT, l)
        val end = b.minusSeconds(1).toLocalDate()
        return d + if (end > a.toLocalDate().plusDays(if (s.to <= s.from) 1 else 0)) " to " + end.dayOfWeek.getDisplayName(TextStyle.SHORT, l) + " " + end.dayOfMonth + " " + end.month.getDisplayName(TextStyle.SHORT, l) else ""
    }
}

object AirSource : WatchSource {
    override fun who(w: Watch) = "Open-Meteo, US air quality index"
    override fun page(w: Watch, s: WatchState) = "https://open-meteo.com/en/docs/air-quality-api"
    override val chart get() = "aqi"
    override fun address(w: Watch, s: WatchState, now: Long) = "https://air-quality-api.open-meteo.com/v1/air-quality?latitude=${SkySource.round(w.lat)}&longitude=${SkySource.round(w.lon)}&current=us_aqi&timeformat=unixtime&timezone=auto"
    override fun read(w: Watch, s: WatchState, page: Web.Page, now: Long): Seen {
        val o = json(page.body); val c = o.optJSONObject("current") ?: throw Trouble(Why.BAD)
        val v = c.optDouble("us_aqi", Double.NaN)
        if (!v.isFinite() || v < 0) throw Trouble(Why.BAD, "There is no air quality reading for ${w.place.substringBefore(',')} right now")
        return Seen(c.optLong("time") * 1000, mapOf("aqi" to v), mapOf("zone" to o.optString("timezone")))
    }
    fun level(v: Double) = when { v <= 50 -> "Good"; v <= 100 -> "Moderate"; v <= 150 -> "Unhealthy for sensitive groups"; v <= 200 -> "Unhealthy"; v <= 300 -> "Very unhealthy"; else -> "Hazardous" }
}

object CodeSource : WatchSource {
    override fun who(w: Watch) = "GitHub"
    override val accept get() = "application/vnd.github+json"
    override fun address(w: Watch, s: WatchState, now: Long) = "https://api.github.com/repos/${w.repo}/releases?per_page=15"
    fun tags(w: Watch) = "https://api.github.com/repos/${w.repo}/tags?per_page=20"
    override fun page(w: Watch, s: WatchState) = s.texts["url"]?.ifEmpty { null } ?: "https://github.com/${w.repo}/releases"
    override fun read(w: Watch, s: WatchState, page: Web.Page, now: Long): Seen {
        val a = try { JSONArray(page.body) } catch (_: Exception) { throw Trouble(Why.BAD) }
        return Seen(now, finds = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { !it.optBoolean("draft") }.mapNotNull { r ->
            // A project without releases has tags, which have only a name.
            val tag = r.optString("tag_name").ifEmpty { r.optString("name") }.ifEmpty { return@mapNotNull null }
            val name = r.optString("name").trim().ifEmpty { tag }
            Find(r.optString("id").ifEmpty { "tag:$tag" }, if (name.contains(tag.trimStart('v'), true)) name else "$name ($tag)", r.optString("html_url").takeIf { it.startsWith("https://github.com/") } ?: "https://github.com/${w.repo}/releases/tag/$tag",
                WatchRead.date(r.optString("published_at")), WatchRead.decode(r.optString("body").replace(Regex("[*#`>]+|!\\[[^]]*]\\([^)]*\\)"), "").replace(Regex("\\[([^]]*)]\\([^)]*\\)"), "$1").replace(Regex("\\n{2,}"), "\n").trim()).take(1200), if (r.optBoolean("prerelease")) "pre" else "")
        }, tag = page.tag)
    }
}

object FeedSource : WatchSource {
    override fun who(w: Watch) = if (w.url.startsWith(SEARCH)) "Google News" else Guard.host(w.url)
    override val accept get() = "application/rss+xml, application/atom+xml, application/xml;q=0.9, */*;q=0.5"
    override fun address(w: Watch, s: WatchState, now: Long) = w.url
    override fun page(w: Watch, s: WatchState) = if (w.url.startsWith(SEARCH)) w.url.replace("/rss/search", "/search") else w.url
    override fun read(w: Watch, s: WatchState, page: Web.Page, now: Long): Seen {
        val (name, l) = WatchRead.feed(page.body)
        return Seen(now, texts = mapOf("feed" to name), finds = l, tag = page.tag)
    }
    const val SEARCH = "https://news.google.com/rss/search"
    /** Everything papers write about something. Only the words of the topic are sent. */
    fun search(topic: String, exact: Boolean): String {
        val l = Locale.getDefault(); val land = l.country.ifEmpty { "US" }
        val q = (if (exact) "\"${topic.replace("\"", "")}\"" else topic) + " when:7d"
        return "$SEARCH?q=${java.net.URLEncoder.encode(q, "UTF-8").replace("+", "%20")}&hl=${l.language}-$land&gl=$land&ceid=$land:${l.language}"
    }
}

object ShopSource : WatchSource {
    override fun who(w: Watch) = Guard.host(w.url)
    override val accept get() = "text/html,application/xhtml+xml"
    override val most get() = 5_000_000
    override val chart get() = "price"
    override fun address(w: Watch, s: WatchState, now: Long) = w.url
    override fun read(w: Watch, s: WatchState, page: Web.Page, now: Long): Seen {
        val l = WatchRead.products(page.body)
        if (l.isEmpty()) throw Trouble(WatchRead.wall(WatchRead.text(page.body)) ?: Why.NO_PRICE)
        val p = (if (w.pick.isEmpty()) l.singleOrNull() else l.firstOrNull { it.key == w.pick } ?: l.singleOrNull()?.takeIf { s.at == 0L })
        if (p == null) { if (s.at > 0L) throw Trouble(Why.LOST) else return Seen(now, picks = l, texts = mapOf("name" to (l.first().name))) }
        if (w.quote.isNotEmpty() && p.price != null && p.currency.isNotEmpty() && p.currency != w.quote) throw Trouble(Why.LOST, "The price is in ${p.currency} now, not in ${w.quote}, so it can't be compared")
        val v = LinkedHashMap<String, Double>()
        p.price?.let { v["price"] = it }; p.stock?.let { v["stock"] = if (it) 1.0 else 0.0 }
        // Without a price there is still something to know about one that is sold out.
        if (p.price == null && p.stock != false && w.rule?.tests()?.any { it.field == "price" } != false) throw Trouble(Why.NO_PRICE)
        return Seen(now, v, mapOf("name" to p.name, "currency" to p.currency, "sure" to "${p.sure}"), tag = page.tag, picks = l)
    }
}

object PageSource : WatchSource {
    const val HEAD = "h:"; const val NUMBER = "n:"
    override fun who(w: Watch) = Guard.host(w.url)
    override val accept get() = "text/html,application/xhtml+xml,text/plain;q=0.8"
    override val most get() = 5_000_000
    override val chart get() = "number"
    override fun address(w: Watch, s: WatchState, now: Long) = w.url
    override fun read(w: Watch, s: WatchState, page: Web.Page, now: Long): Seen {
        val t = WatchRead.text(page.body)
        WatchRead.wall(t)?.let { throw Trouble(it) }
        val picks = t.heads.map { t.lines[it] }.filter { h -> h.length in 3..90 && WatchRead.under(t, h)?.isNotEmpty() == true }.take(14).map { WatchPick(HEAD + it, it) } +
            t.lines.filter { it.length in 3..90 && WatchRead.number(it) != null }.take(24).map { WatchPick(NUMBER + WatchJudge.shape(it), it, WatchRead.number(it)) }.distinctBy { it.key }
        val title = mapOf("name" to t.title)
        if (w.pick.startsWith(NUMBER)) {
            val line = t.lines.firstOrNull { WatchJudge.shape(it) == w.pick.removePrefix(NUMBER) } ?: throw Trouble(Why.LOST)
            return Seen(now, mapOf("number" to (WatchRead.number(line) ?: throw Trouble(Why.LOST))), title + ("line" to line), tag = page.tag, picks = picks)
        }
        val lines = if (w.pick.startsWith(HEAD)) WatchRead.under(t, w.pick.removePrefix(HEAD)) ?: throw Trouble(Why.LOST) else t.lines
        return Seen(now, texts = title, lines = lines, tag = page.tag, picks = picks)
    }
}
