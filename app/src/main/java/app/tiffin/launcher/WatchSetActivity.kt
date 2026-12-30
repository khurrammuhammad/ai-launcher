package app.tiffin.launcher

import android.annotation.SuppressLint
import android.app.DatePickerDialog
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

/** What a sentence is measured against: the user's place, money and time. */
object WatchHere {
    fun of(store: Store) = WatchSay.Here(Money.codes(store).toSet().ifEmpty { (store.currencies + listOf("USD", "EUR", "GBP", "AUD", "PKR", "INR", "JPY")).toSet() }, store.baseCurrency, place(store), WatchSay.fahrenheit())

    /** The city the user chose, or where the phone last was, if AI Launcher may know. It never asks for a new position. */
    @SuppressLint("MissingPermission")
    fun place(store: Store): Place? {
        store.city?.let { return it }
        if (!locationWorks(store.ctx)) return null
        val lm = store.ctx.getSystemService(LocationManager::class.java)
        val l = lm.getProviders(true).mapNotNull { try { lm.getLastKnownLocation(it) } catch (_: SecurityException) { null } }.maxByOrNull { it.time } ?: return null
        // About a kilometre is near enough for the weather.
        return Place(Math.round(l.latitude * 100) / 100.0, Math.round(l.longitude * 100) / 100.0, Weather.from(store.weatherJson)?.place?.takeIf { it.isNotEmpty() && it != "your area" } ?: "your area")
    }
}

/** Shows what a watch will do, with a real first look, and starts it when the user says so. It also changes one. */
class WatchSetActivity : PageActivity() {
    companion object {
        private const val WATCH = "watch"; private const val ASK = "ask"; private const val EDIT = "edit"; private const val PICKS = "choices"; private const val BY = "by"; private const val INTO = "into"
        fun of(c: Context, w: Watch, ask: String? = null, choices: List<Pair<String, Watch>> = emptyList(), by: String? = null, into: Long = -1): Intent = Intent(c, WatchSetActivity::class.java).putExtra(WATCH, w.toJson().toString()).putExtra(ASK, ask).putExtra(BY, by).putExtra(INTO, into)
            .putExtra(PICKS, JSONArray().also { a -> choices.forEach { a.put(JSONObject().put("n", it.first).put("w", it.second.toJson())) } }.toString())
        fun edit(c: Context, id: String): Intent = Intent(c, WatchSetActivity::class.java).putExtra(EDIT, id)
        /** One of a kind, with what most people would want filled in. */
        fun blank(c: Context, k: WatchKind): Intent {
            val store = Store.get(c); val here = WatchHere.of(store)
            val w = Watch(kind = k)
            when (k) {
                WatchKind.RATE -> { w.base = here.base; w.quote = (store.currencies + listOf("USD", "EUR")).first { it != here.base } }
                WatchKind.SKY -> { w.span = WatchSpan("daily", 0, 1440); w.rule = Rule.Test("rain", Op.LEAST, 50.0); w.fahrenheit = here.fahrenheit; here.place?.let { w.lat = it.lat; w.lon = it.lon; w.place = it.name ?: "your area" } }
                WatchKind.AIR -> { w.rule = Rule.Test("aqi", Op.LEAST, 101.0); here.place?.let { w.lat = it.lat; w.lon = it.lon; w.place = it.name ?: "your area" } }
                WatchKind.SHOP -> w.rule = Rule.Test("price", Op.DOWN, 5.0)
                WatchKind.FEED -> w.tell = Watch.MORNING
                else -> {}
            }
            if (k == WatchKind.RATE) w.rule = Rule.Either(listOf(Rule.Test("value", Op.UP, 2.0), Rule.Test("value", Op.DOWN, 2.0)))
            return of(c, w)
        }
        private const val MAY = 743
        private const val WARM = 0xFFFFB59E.toInt()
    }

    private lateinit var w: Watch
    /** The one that is being changed. */
    private var was: Watch? = null
    private var ask: String? = null
    private var choices: List<Pair<String, Watch>> = emptyList()
    private var seen: Seen? = null
    private var trouble: Trouble? = null
    private var tip: String? = null
    private var looking = false
    private var turn = 0
    private var key = ""
    private var more = false
    private var atHome = true
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var hero: LinearLayout
    private lateinit var last: LinearLayout
    private var go: TextView? = null
    private var named = false

    override fun title() = if (intent.hasExtra(EDIT)) "Change watch" else "New watch"
    override fun stale() = body.childCount == 0

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        WatchWords.h24 = android.text.format.DateFormat.is24HourFormat(this)
        was = intent.getStringExtra(EDIT)?.let { Watches.find(store, it) }
        val one = was?.copy() ?: try { Watch.from(JSONObject(b?.getString(WATCH) ?: intent.getStringExtra(WATCH) ?: "{}")) } catch (_: Exception) { null }
        if (one == null) { finish(); return }
        w = b?.getString(WATCH)?.let { try { Watch.from(JSONObject(it)) } catch (_: Exception) { null } } ?: one
        named = was != null || (w.name.isNotEmpty() && w.name != WatchWords.name(w))
        ask = intent.getStringExtra(ASK); more = was != null; atHome = was == null && !store.locked
        choices = try { JSONArray(intent.getStringExtra(PICKS) ?: "[]").let { a -> (0 until a.length()).mapNotNull { i -> a.getJSONObject(i).let { o -> Watch.from(o.getJSONObject("w"))?.let { o.getString("n") to it } } } } } catch (_: Exception) { emptyList() }
        build(); look(0)
    }
    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); if (::w.isInitialized) o.putString(WATCH, w.toJson().toString()) }
    override fun onDestroy() { turn++; ui.removeCallbacksAndMessages(null); super.onDestroy() }

    private fun say(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    // ---- the first look

    private fun source() = listOf(w.kind, w.base, w.quote.takeIf { w.kind == WatchKind.RATE }, w.amount, w.place, w.lat, w.lon, w.url, w.repo, w.pick, w.span.day, w.span.from, w.span.to).joinToString("|")

    /** Looks once, for real, as soon as there is enough to go by. Nothing is kept until the user starts the watch. */
    private fun look(wait: Long) {
        val k = source(); if (k == key && (seen != null || looking)) { tell(); return }
        key = k; val mine = ++turn; ui.removeCallbacksAndMessages(null); seen = null; trouble = null; tip = null
        val ready = when (w.kind) { WatchKind.RATE -> w.base.length == 3 && w.quote.length == 3 && w.base != w.quote; WatchKind.SKY, WatchKind.AIR -> w.place.isNotEmpty(); WatchKind.CODE -> w.repo.matches(Watch.REPO); else -> w.url.isNotEmpty() && Guard.why(w.url) == null }
        looking = ready; tell()
        if (!ready) return
        ui.postDelayed({
            val c = w.copy(); val app = applicationContext
            // The page says what money it is in. What was typed is compared after that.
            if (c.kind == WatchKind.SHOP) c.quote = ""
            Thread {
                var got: Seen? = null; var bad: Trouble? = null; var place: Place? = null; var feed: String? = null
                try {
                    if (c.place.isNotEmpty() && c.lat == 0.0 && c.lon == 0.0) { place = findCity(c.place.substringBefore(',')).firstOrNull() ?: throw Trouble(Why.LOST, "There is no place called “${c.place}”. Choose one below"); c.lat = place.lat; c.lon = place.lon; c.place = place.name!! }
                    var src = WatchSource.of(c.kind); val s = WatchState(); val now = System.currentTimeMillis()
                    val p = WatchRun.fetch(app, src, src.address(c, s, now), listOf(s))
                    // Not every feed has an address that says so.
                    if (c.kind == WatchKind.PAGE && c.words.isEmpty() && c.pick.isEmpty() && WatchRead.isFeed(p.body)) { c.kind = WatchKind.FEED; src = WatchSource.of(c.kind); feed = p.url }
                    got = try { src.read(c, s, p, now) } catch (e: Trouble) {
                        // The address of a site often leads to its feed.
                        val f = if (c.kind == WatchKind.FEED) WatchRead.feedOf(p.body, p.url) else null
                        if (f == null || Guard.why(f) != null) throw e
                        feed = f; c.url = f; src.read(c, s, WatchRun.fetch(app, src, f, listOf(s)), now)
                    }
                    if (c.kind == WatchKind.CODE && got!!.finds.isEmpty()) got = src.read(c, s, Web.get(CodeSource.tags(c), accept = src.accept), now)
                } catch (e: Trouble) { bad = e } catch (e: Exception) { bad = Trouble(if (e is java.io.IOException) Why.OFFLINE else Why.BAD) }
                ui.post { if (mine == turn && !isDestroyed) came(got, bad, place, feed) }
            }.start()
        }, wait)
    }

    private fun came(got: Seen?, bad: Trouble?, place: Place?, feed: String?) {
        looking = false; seen = got; trouble = bad
        place?.let { w.lat = it.lat; w.lon = it.lon; w.place = it.name!! }
        feed?.let { w.url = it; w.kind = WatchKind.FEED }
        if (got != null && w.kind == WatchKind.SHOP) {
            val one = got.picks.firstOrNull { it.key == w.pick } ?: got.picks.singleOrNull()
            if (one != null) money(one)
            if (!named) (one?.name ?: got.texts["name"])?.takeIf { it.isNotEmpty() }?.let { w.name = it.take(80) }
        }
        if (got != null && w.kind == WatchKind.PAGE && !named) got.texts["name"]?.takeIf { it.isNotEmpty() }?.let { w.name = it.take(80) }
        if (got != null && w.kind == WatchKind.FEED && !named) got.texts["feed"]?.takeIf { it.isNotEmpty() && !w.url.startsWith(FeedSource.SEARCH) }?.let { w.name = it.take(80) }
        if (!named && w.kind !in listOf(WatchKind.SHOP, WatchKind.PAGE, WatchKind.FEED)) w.name = WatchWords.name(w)
        key = source(); build()
    }
    private fun money(p: WatchPick) {
        if (p.currency.isEmpty()) return
        if (w.quote.isNotEmpty() && w.quote != p.currency && w.rule?.tests()?.any { it.field == "price" && it.op !in listOf(Op.UP, Op.DOWN, Op.CHANGE) } == true) tip = "This shop's prices are in ${p.currency}, so your number counts as ${p.currency}"
        w.quote = p.currency
    }

    // ---- the page

    override fun fill(col: LinearLayout) {
        hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dpi(20), dpi(18), dpi(20), dpi(18))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF2B4A7F.toInt(), 0xFF3B3566.toInt(), 0xFF1C2740.toInt())).apply { cornerRadius = dp(26f) }
        }
        col.addView(hero, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(4); bottomMargin = dpi(10) })
        question(col)
        what(col)
        if (w.kind != WatchKind.FEED && w.kind != WatchKind.CODE && !(w.kind == WatchKind.PAGE && (w.words.isNotEmpty() || !w.pick.startsWith(PageSource.NUMBER)))) rules(col)
        how(col)
        last = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }; col.addView(last)
        go = text(this, "", 16f, ON_ACCENT, true).apply { gravity = Gravity.CENTER; background = ripple(0x33000000, rect(ACCENT, dp(28f))); setOnClickListener { start() } }
        col.addView(go, LinearLayout.LayoutParams(-1, dpi(56)).apply { topMargin = dpi(8) })
        col.addView(pill("Cancel") { finish() }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dpi(8) })
        tell()
    }

    /** How it would be if it started now. */
    private fun trial(): WatchState? { val s = seen ?: return null; val x = WatchState(); WatchJudge.step(w.copy(), x, s, System.currentTimeMillis()); return x }

    /** Several versions of a product, and it isn't known which one. */
    private fun open() = w.kind == WatchKind.SHOP && seen?.picks.let { it != null && it.size > 1 && it.none { p -> p.key == w.pick } }

    private fun tell() {
        if (!::hero.isInitialized || go == null) return
        hero.removeAllViews()
        val white = -1; val soft = 0xCCFFFFFF.toInt()
        hero.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(ImageView(context).apply { setImageDrawable(BadgeDrawable(context, w.kind.glyph, w.kind.color)) }, LinearLayout.LayoutParams(dpi(38), dpi(38)).apply { marginEnd = dpi(12) })
            addView(text(context, w.name.ifEmpty { w.kind.title }, 18f, white, true).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END; isAccessibilityHeading = true }, LinearLayout.LayoutParams(0, -2, 1f))
        })
        val s = trial(); val t = trouble
        val lines = seen?.lines?.size ?: 0
        val (big, sub) = when { looking -> "Taking a first look…" to ""; t != null -> t.say(w) to ""; open() -> "${seen!!.picks.size} versions" to "Choose the one you want below"; w.kind == WatchKind.PAGE && lines > 0 && w.rule == null && w.words.isEmpty() -> "This page can be watched" to "$lines lines of text"; s != null -> WatchWords.now(w, s); else -> (w.missing() ?: "Almost there") to "" }
        val wordy = looking || t != null || s == null || open() || w.kind.list || big.length > 14
        hero.addView(text(this, big, if (wordy) 18f else 44f, if (t != null) WARM else white, wordy).apply { if (!wordy && big.any { it.isDigit() }) typeface = Fonts.dot(context); setPadding(0, dpi(14), 0, 0); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE })
        if (sub.isNotEmpty()) hero.addView(text(this, sub, 14f, soft).apply { setPadding(0, dpi(3), 0, 0) })
        if (s != null || looking) hero.addView(text(this, "From " + WatchSource.of(w.kind).who(w) + (if (seen != null && w.kind == WatchKind.RATE) ", set ${WatchWords.ago(seen!!.at, System.currentTimeMillis())}" else "") + (if (w.kind == WatchKind.SHOP && seen?.texts?.get("sure")?.toIntOrNull().let { it != null && it < 2 }) ". Check that this is the right price" else ""), 12.5f, soft).apply { setPadding(0, dpi(8), 0, 0) })

        last.removeAllViews()
        val why = w.missing()
        if (why == null) card(last, null) {
            val r = row("Tells you when ${WatchWords.goal(w)}", listOf(
                if (w.pace == Watch.BY_HAND) "Looks only when you ask" else "Looks ${WatchWords.pace(w).replaceFirstChar { it.lowercase() }}",
                listOf("tells you right away", "tells you in a morning summary", "tells you in an evening summary", "stays silent, and shows up on cards")[w.tell],
                if (w.once) "stops after the first time" else if (w.until > 0) "ends ${WatchWords.ends(w)}" else if (WatchWords.ends(w) == "Never") "goes on until you stop it" else "ends when that day is over").joinToString(", ") + ".\n" +
                (intent.getStringExtra(BY)?.let { "$it understood your sentence. Watching itself uses no AI and costs nothing." } ?: "Watching uses no AI and costs nothing."), android.graphics.drawable.InsetDrawable(Glyph("watch", ACCENT), dpi(4)))
            r.setPadding(r.paddingLeft, dpi(14), r.paddingRight, dpi(14))
        }
        // A forecast only counts once a day, so what is already so has been said right here.
        if (s?.met == 1) note(last, if (w.once || w.kind == WatchKind.SKY && w.span.day.isNotEmpty() && !w.span.again) "This is already so now. You'll hear about it if it stops and becomes true again." else "This is already so now. You'll hear about it the next time it becomes true.")
        tip?.let { note(last, it) }
        val t0 = trouble
        val hard = t0 != null && (t0.why.needsUser || w.kind == WatchKind.SHOP || w.kind == WatchKind.PAGE || w.kind == WatchKind.FEED)
        if (t0 != null && w.kind == WatchKind.SHOP && t0.why == Why.NO_PRICE) card(last, null) { link("Watch the page instead", "Tells you when anything on it changes") { w.kind = WatchKind.PAGE; w.rule = null; w.pick = ""; key = ""; build(); look(0) } }
        if (t0 != null && w.url.isNotEmpty() && t0.why in listOf(Why.BLOCKED, Why.LOGIN, Why.SCRIPT)) note(last, "AI Watch never signs in and never gets around a site's own limits. Another shop or page with the same thing may work.")
        val hold = why ?: when { looking -> "Taking a first look…"; open() -> "Choose a version"; hard -> "This can't be watched"; else -> null }
        go!!.apply { text = hold ?: if (was != null) "Save" else if (t0 != null) "Start anyway" else "Start watching"; isEnabled = hold == null; alpha = if (hold == null) 1f else 0.55f }
    }

    private fun question(col: LinearLayout) {
        val q = ask ?: return
        if (w.missing() == null && choices.isEmpty()) return
        col.addView(text(this, q, 17f, look.text, true).apply { setPadding(dpi(8), dpi(6), dpi(8), dpi(8)) })
        if (choices.isNotEmpty()) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((n, c) in choices) row.addView(pill(n) { w = c.copy(); if (!named) w.name = WatchWords.name(w); ask = null; choices = emptyList(); build(); look(0) }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dpi(8) })
            col.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dpi(6) })
        }
    }

    // ---- what

    private fun head(col: LinearLayout, s: String) = col.addView(text(this, s, 13f, look.muted, true).apply { setPadding(dpi(16), dpi(14), dpi(8), dpi(8)); isAccessibilityHeading = true })
    private val plainText = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    private val webText = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
    private val decimal = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED

    private fun what(col: LinearLayout) {
        when (w.kind) {
            WatchKind.RATE -> card(col, "What") {
                val every = Money.codes(store).ifEmpty { (store.currencies + store.baseCurrency + "USD").distinct() }
                fun pick(name: String, now: String, set: (String) -> Unit) = link(name, if (now.isEmpty()) "Choose" else "$now · ${Money.name(now)}", false) { showPicker(this@WatchSetActivity, pal, name, (listOf(now, store.baseCurrency) + store.currencies + every).filter { it.isNotEmpty() }.distinct().map { PickRow(it, Money.name(it), it) }, false, setOf(now)) { k -> k.firstOrNull()?.let { set(it); if (!named) w.name = WatchWords.name(w); build(); look(0) } } }
                pick("From", w.base) { w.base = it }; pick("To", w.quote) { w.quote = it }
                link("Amount", WatchWords.num(w.amount), false) { number("Amount in ${w.base}", w.amount) { if (it > 0) { w.amount = it; if (!named) w.name = WatchWords.name(w); build(); look(0) } } }
            }
            WatchKind.SKY, WatchKind.AIR -> {
                card(col, "Where and when") {
                    link("Place", w.place.ifEmpty { "Choose" }.let { if (it.length > 24) it.substringBefore(',') else it }.replaceFirstChar { it.uppercase() }, false) { cities = !cities; build() }
                    if (w.kind == WatchKind.SKY) {
                        link("Day", WatchWords.span(WatchSpan(w.span.day)).replaceFirstChar { it.uppercase() }, false) { days() }
                        if (w.span.day.isNotEmpty()) {
                            val whole = w.span.from == 0 && w.span.to >= 1440
                            link("Time of day", if (whole) "All day" else "${clock(w.span.from)} to ${clock(w.span.to % 1440)}", false) { if (whole) time(9 * 60) { a -> time(17 * 60) { b -> w.span = WatchSpan(w.span.day, a, b); build(); look(0) } } else { w.span = WatchSpan(w.span.day); build(); look(0) } }
                        }
                    }
                }
                if (cities || w.place.isEmpty()) towns(col)
            }
            WatchKind.CODE -> {
                head(col, "Project"); val out = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                finder(col, out, "Name or github.com link", w.repo.ifEmpty { w.name.takeIf { named && it != "GitHub project" } ?: "" }, w.repo.isEmpty()) { q ->
                    val r = q.substringAfter("github.com/").trim('/').split('/').take(2).joinToString("/")
                    if (r.matches(Watch.REPO)) { w.repo = r; if (!named) w.name = WatchWords.name(w); look(700); null }
                    else { w.repo = ""; key = ""; tell(); { JSONObject(Web.get("https://api.github.com/search/repositories?per_page=6&q=${enc(q)}", accept = "application/vnd.github+json").body).optJSONArray("items").let { a -> (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }.map { o -> Triple(o.getString("full_name"), o.optString("description").take(90).takeIf { it != "null" } ?: "") { w.repo = o.getString("full_name"); named = false; w.name = WatchWords.name(w); hideKeyboard(); build(); look(0) } } } } }
                }
                col.addView(out)
                card(col, null) {
                    toggle("Early versions too", "Betas and other pre-releases", w.pre) { w.pre = it; tell() }
                    link("Only when it mentions", w.words.joinToString().ifEmpty { "Anything" }, false) { words("Words in the notes", w.words) { w.words = it; build() } }
                }
            }
            WatchKind.FEED -> {
                val own = !w.url.startsWith(FeedSource.SEARCH) && w.url.isNotEmpty()
                head(col, "Topic or feed")
                field(col, "A topic, or the address of a site or feed", if (own) w.url else w.name, plainText) { t ->
                    val q = t.trim(); val site = q.startsWith("https://") || q.matches(Regex("[\\w.-]+\\.[a-z]{2,}(?:/\\S*)?"))
                    if (site) { w.url = Guard.clean(q); named = false } else { w.url = if (q.length < 2) "" else FeedSource.search(q, w.words == listOf(w.name)); w.name = q.take(60).replaceFirstChar { it.uppercase() }; named = q.isNotEmpty() }
                    look(800)
                }
                card(col, null) {
                    toggle("Only what several papers write", "Leaves out small stories. At least three have to have it", w.big) { w.big = it; tell() }
                    link("Has to mention", w.words.joinToString().ifEmpty { "Anything" }, false) { words("Words that have to be there", w.words) { w.words = it; build() } }
                    link("Leave out", w.without.joinToString().ifEmpty { "Nothing" }, false) { words("Words that rule a story out", w.without) { w.without = it; build() } }
                }
                seen?.finds?.filter { WatchJudge.fits(w, it) }?.sortedByDescending { it.at }?.take(3)?.takeIf { it.isNotEmpty() }?.let { l -> card(col, "What it finds now") { for (f in l) row(f.title, listOf(f.from, if (f.at > 0) WatchWords.ago(f.at, System.currentTimeMillis()) else "").filter { it.isNotEmpty() }.joinToString(" · ")) } }
            }
            WatchKind.SHOP -> {
                address(col, "Link to the product")
                val l = seen?.picks ?: emptyList()
                if (w.url.isEmpty()) card(col, null) { link("Look for it in a browser", "Then share the product page to AI Launcher, or paste its link here") { web("https://www.google.com/search?q=${enc(w.name.takeIf { named } ?: "")}") } }
                if (l.isNotEmpty()) card(col, "Product") {
                    val p = l.firstOrNull { it.key == w.pick } ?: l.singleOrNull()
                    if (l.size > 1) link("Version", if (p != null) "Change" else "Choose from ${l.size}", false) { showPicker(this@WatchSetActivity, pal, "Which one?", l.map { PickRow(it.key, it.name, price(it)) }, false, setOf(w.pick)) { k -> l.firstOrNull { it.key == k.firstOrNull() }?.let { w.pick = it.key; if (!named) w.name = it.name.take(80); money(it); build(); look(0) } } }
                    if (p != null) row(price(p), p.name)
                }
            }
            WatchKind.PAGE -> {
                address(col, "Address of the page")
                card(col, "What to watch on it") {
                    val num = w.pick.startsWith(PageSource.NUMBER); val at = if (w.words.isNotEmpty() || phrase) 1 else if (num || figure) 2 else 0
                    choice("Tell me about", listOf("Any change", "Words", "A number"), at) { i -> phrase = i == 1; figure = i == 2; w.words = emptyList(); w.pick = ""; w.rule = null; build(); look(0) }
                    val heads = seen?.picks?.filter { it.key.startsWith(PageSource.HEAD) } ?: emptyList(); val nums = seen?.picks?.filter { it.key.startsWith(PageSource.NUMBER) } ?: emptyList()
                    if (at == 0) {
                        if (heads.isNotEmpty() || w.pick.isNotEmpty()) link("Part of the page", w.pick.removePrefix(PageSource.HEAD).ifEmpty { "All of it" }, false) { showPicker(this@WatchSetActivity, pal, "Part of the page", listOf(PickRow("", "All of it")) + heads.map { PickRow(it.key, it.name) }, false, setOf(w.pick)) { k -> w.pick = k.firstOrNull() ?: ""; build(); look(0) } }
                        seen?.lines?.takeIf { it.isNotEmpty() }?.let { row("Reads ${it.size} lines of text", it.take(3).joinToString("\n") { x -> x.take(90) }) }
                    } else if (at == 1) {
                        link("The words", w.words.joinToString().ifEmpty { "Choose" }, false) { words("Words on the page", w.words) { w.words = it; build() } }
                        choice("When they", listOf("Appear", "Disappear"), if (w.gone) 1 else 0) { w.gone = it == 1; tell() }
                    } else if (nums.isEmpty()) row(if (looking) "Reading the page…" else "No numbers found", if (looking) null else "Try any change, or words")
                    else link("The number", nums.firstOrNull { it.key == w.pick }?.name ?: "Choose", false) { showPicker(this@WatchSetActivity, pal, "Which number?", nums.map { PickRow(it.key, it.name) }, false, setOf(w.pick)) { k -> k.firstOrNull()?.let { w.pick = it; if (w.rule == null) w.rule = Rule.Test("number", Op.CHANGE); build(); look(0) } } }
                }
            }
        }
    }
    private var cities = false; private var phrase = false; private var figure = false
    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
    private fun price(p: WatchPick) = listOfNotNull(p.price?.let { if (p.currency.isEmpty()) WatchWords.num(it) else Money.show(p.currency, it) }, p.stock?.let { if (it) "In stock" else "Out of stock" }).joinToString(" · ").ifEmpty { "No price" }
    private fun web(u: String) { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } catch (_: Exception) { say("Can't open that") } }

    private fun address(col: LinearLayout, hint: String) {
        head(col, hint)
        field(col, "https://…", w.url, webText) { t ->
            val q = t.trim(); val u = Regex("https?://\\S+").find(q)?.value ?: q
            w.url = if (u.length < 5 || !u.contains('.')) "" else Guard.clean(u); w.pick = ""; if (was == null && w.url.isNotEmpty() && w.kind != WatchKind.SHOP) named = false
            look(900)
        }
    }

    /** Results under a field, a moment after the typing stops. [search] returns what to run on another thread, or null when there is nothing to look for. */
    private fun finder(col: LinearLayout, out: LinearLayout, hint: String, now: String, open: Boolean, search: (String) -> (() -> List<Triple<String, String, () -> Unit>>)?) {
        val h = Handler(Looper.getMainLooper()); var mine = 0
        fun run(t: String, wait: Long) {
            val n = ++mine; h.removeCallbacksAndMessages(null)
            if (t.trim().length < 2) { out.removeAllViews(); return }
            val f = search(t.trim()) ?: run { out.removeAllViews(); return }
            h.postDelayed({ Thread { val l = try { f() } catch (_: Exception) { null }
                h.post { if (n == mine && !isDestroyed) { out.removeAllViews(); if (l.isNullOrEmpty()) note(out, if (l == null) "Couldn't search. Check your connection and try again." else "Nothing found for “${t.trim()}”.") else card(out, null) { for ((a, b, tap) in l) link(a, b) { tap() } } } } }.start() }, wait)
        }
        field(col, hint, now, InputType.TYPE_CLASS_TEXT) { run(it, 500) }
        if (open && now.isNotEmpty()) run(now, 0)
    }
    private fun towns(col: LinearLayout) {
        val out = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        finder(col, out, "City or town", "", false) { q -> { findCity(q).map { p -> Triple(p.name!!.substringBefore(','), p.name.substringAfter(", ", "")) { w.place = p.name; w.lat = p.lat; w.lon = p.lon; cities = false; if (!named) w.name = WatchWords.name(w); hideKeyboard(); build(); look(0) } } } }
        col.addView(out)
    }

    private fun days() {
        val t = LocalDate.now()
        val l = listOf("" to "In the next 24 hours", "$t" to "Today", "${t.plusDays(1)}" to "Tomorrow", ((6 - t.dayOfWeek.value + 7) % 7).toLong().let { t.plusDays(it) }.let { "$it/${it.plusDays(1)}" } to "This weekend", "$t/${t.plusDays(6)}" to "The next 7 days", "daily" to "Every day", "weekdays" to "On weekdays", "weekends" to "At weekends", "own" to "Another day…")
        showPicker(this, pal, "Day", l.map { PickRow(it.first, it.second) }, false, setOf(w.span.day)) { k -> k.firstOrNull()?.let { d ->
            fun set(x: String) { w.span = if (x.isEmpty()) WatchSpan() else WatchSpan(x, w.span.from, w.span.to); build(); look(0) }
            if (d == "own") day { set("$it") } else set(d) } }
    }
    private fun day(done: (LocalDate) -> Unit) { val d = LocalDate.now().plusDays(1); DatePickerDialog(this, android.R.style.Theme_DeviceDefault_Dialog_Alert, { _, y, m, n -> done(LocalDate.of(y, m + 1, n)) }, d.year, d.monthValue - 1, d.dayOfMonth).apply { datePicker.minDate = System.currentTimeMillis() }.show() }

    private fun box(title: String, hint: String, now: String, type: Int, done: (String) -> Unit) {
        val hold = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(22), dpi(12), dpi(22), 0) }
        val e = field(hold, hint, now, type) {}
        MaterialAlertDialogBuilder(this).setTitle(title).setView(hold).setNegativeButton("Cancel", null).setPositiveButton("Done") { _, _ -> done(e.text.toString().trim()) }.show().window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        e.requestFocus(); e.selectAll()
    }
    private fun number(title: String, now: Double, done: (Double) -> Unit) = box(title, "", if (now == 0.0) "" else Maths.format(now).replace(",", ""), decimal) { t -> t.replace(",", "").toDoubleOrNull()?.takeIf { it.isFinite() }?.let(done).let { ok -> if (ok == null) say("That isn't a number") } }
    private fun words(title: String, now: List<String>, done: (List<String>) -> Unit) = box(title, "Separate them with commas", now.joinToString(", "), plainText) { t -> done(t.split(',').map { it.trim() }.filter { it.isNotEmpty() }.take(6)) }

    // ---- when to tell

    /** One line of the list of conditions. [n] is how many numbers it needs. */
    private class Cond(val name: String, val n: Int, val unit: String, val make: (Double, Double) -> Rule)
    private fun t(f: String, o: Op) = { a: Double, b: Double -> Rule.Test(f, o, minOf(a, if (o == Op.IN || o == Op.OUT) b else a), if (o == Op.IN || o == Op.OUT) maxOf(a, b) else 0.0) }
    private fun set(f: String, o: Op, v: Double) = { _: Double, _: Double -> Rule.Test(f, o, v) }
    private fun move(f: String) = { a: Double, _: Double -> Rule.Either(listOf(Rule.Test(f, Op.UP, a), Rule.Test(f, Op.DOWN, a))) }
    private fun conds(): List<Cond> = when (w.kind) {
        WatchKind.RATE, WatchKind.PAGE -> { val f = if (w.kind == WatchKind.RATE) "value" else "number"; val u = if (w.kind == WatchKind.RATE) w.quote else ""
            listOf(Cond("Goes above", 1, u, t(f, Op.OVER)), Cond("Goes below", 1, u, t(f, Op.UNDER)), Cond("Reaches", 1, u, t(f, Op.REACH)), Cond("Moves by", 1, "%", move(f)), Cond("Goes up by", 1, "%", t(f, Op.UP)), Cond("Drops by", 1, "%", t(f, Op.DOWN)), Cond("Comes into a range", 2, u, t(f, Op.IN)), Cond("Leaves a range", 2, u, t(f, Op.OUT)), Cond("Changes at all", 0, "", set(f, Op.CHANGE, 0.0))) }
        WatchKind.SHOP -> listOf(Cond("Price drops below", 1, w.quote, t("price", Op.UNDER)), Cond("Price drops by", 1, "%", t("price", Op.DOWN)), Cond("Price changes", 0, "", set("price", Op.CHANGE, 0.0)), Cond("Is in stock", 0, "", set("stock", Op.LEAST, 1.0)), Cond("Sells out", 0, "", set("stock", Op.MOST, 0.0)), Cond("Price goes above", 1, w.quote, t("price", Op.OVER)))
        WatchKind.SKY -> {
            val d = if (w.fahrenheit) "°F" else "°C"
            fun c(v: Double) = if (w.fahrenheit) (v - 32) * 5 / 9 else v
            val g = if (w.fahrenheit) "mph" else "km/h"
            listOf(Cond("Rain is likely", 0, "", set("rain", Op.LEAST, 50.0)), Cond("Chance of rain is at least", 1, "%", t("rain", Op.LEAST)), Cond("Hotter than", 1, d) { a, _ -> Rule.Test("high", Op.OVER, c(a)) }, Cond("Colder than", 1, d) { a, _ -> Rule.Test("low", Op.UNDER, c(a)) }, Cond("Gusts of at least", 1, g) { a, _ -> Rule.Test("wind", Op.LEAST, if (w.fahrenheit) a * 1.609344 else a) }, Cond("Storm or very heavy rain", 0, "", set("storm", Op.LEAST, 1.0)), Cond("Snow", 0, "", set("snow", Op.LEAST, 1.0)), Cond("Frost", 0, "", set("low", Op.MOST, 0.0))) }
        else -> listOf(Cond("Unhealthy for sensitive groups, 101", 0, "", set("aqi", Op.LEAST, 101.0)), Cond("Unhealthy, 151", 0, "", set("aqi", Op.LEAST, 151.0)), Cond("Very unhealthy, 201", 0, "", set("aqi", Op.LEAST, 201.0)), Cond("Moderate, 51", 0, "", set("aqi", Op.LEAST, 51.0)), Cond("Index goes above", 1, "", t("aqi", Op.OVER)), Cond("Good again, 50 or less", 0, "", set("aqi", Op.MOST, 50.0)))
    }

    /** What the rule is made of, for the list. "Moves by" is one thing to the user. */
    private fun parts(): List<Rule> = when (val r = w.rule) { null -> emptyList(); is Rule.Test -> listOf(r); is Rule.Both -> r.all; is Rule.Either -> if (r.any.size == 2 && r.any.map { (it as? Rule.Test)?.op }.toSet() == setOf(Op.UP, Op.DOWN)) listOf(r) else r.any }
    private fun put(l: List<Rule>, any: Boolean) { w.rule = if (l.size < 2) l.firstOrNull() else if (any) Rule.Either(l) else Rule.Both(l); build() }

    private fun rules(col: LinearLayout) {
        val l = parts(); val any = l.size > 1 && w.rule is Rule.Either
        card(col, "Tell me when") {
            l.forEachIndexed { i, r ->
                val v = row(WatchWords.rule(w, r).replaceFirstChar { it.uppercase() }, if (i == 0 && l.size == 1) "Tap to change" else null)
                v.background = ripple(look.press, null, rect(-1, 0f)); v.setOnClickListener { choose { n -> put(l.toMutableList().also { it[i] = n }, any) } }
                if (l.size > 1) v.addView(ImageView(this@WatchSetActivity).apply { setImageDrawable(Glyph("remove", look.sub)); setPadding(dpi(12), dpi(12), dpi(12), dpi(12)); contentDescription = "Remove"; background = ripple(look.press, null, rect(-1, dp(24f))); setOnClickListener { put(l.filterIndexed { j, _ -> j != i }, any) } }, LinearLayout.LayoutParams(dpi(48), dpi(48)))
            }
            if (l.size > 1) choice("Needs", listOf("All of these", "Any of these"), if (any) 1 else 0) { put(l, it == 1) }
            if (l.size < 4) link(if (l.isEmpty()) "Choose when" else "Add a condition", "", l.isEmpty()) { choose { n -> put(l + n, any) } }
        }
    }

    private fun choose(done: (Rule) -> Unit) {
        val c = conds()
        showPicker(this, pal, "Tell me when", c.mapIndexed { i, x -> PickRow("$i", x.name, x.unit.ifEmpty { null }) }, false) { k ->
            val x = k.firstOrNull()?.toIntOrNull()?.let { c[it] } ?: return@showPicker
            val now = trial()?.last?.let { it["value"] ?: it["price"] ?: it["number"] }?.takeIf { x.unit != "%" && w.kind != WatchKind.SKY && w.kind != WatchKind.AIR } ?: 0.0
            val nice = if (now == 0.0) 0.0 else java.math.BigDecimal(now).round(java.math.MathContext(4)).toDouble()
            when (x.n) { 0 -> done(x.make(0.0, 0.0)); 1 -> number(x.name + if (x.unit.isEmpty()) "" else " (${x.unit})", nice) { done(x.make(it, 0.0)) }; else -> number("From", nice) { a -> number("To", nice) { b -> done(x.make(a, b)) } } }
        }
    }

    // ---- how

    private fun how(col: LinearLayout) = card(col, "How") {
        if (!more) { link("How often, and until when", "", true) { more = true; build() } }
        else {
            link("Name", w.name.take(24).ifEmpty { "Choose" }, false) { box("Name", "", w.name, plainText) { if (it.isNotEmpty()) { w.name = it.take(80); named = true; build() } } }
            choice("Tell me", listOf("At once", "Morning", "Evening", "Silently"), w.tell) { w.tell = it; tell() }
            link("How often it looks", WatchWords.pace(w)) { showPicker(this@WatchSetActivity, pal, "How often it looks", listOf("Automatic", "Save battery", "Balanced", "More often", "Only when I ask").mapIndexed { i, n -> PickRow("$i", n, WatchWords.pace(w.copy().also { it.pace = i })) }, false, setOf("${w.pace}")) { k -> k.firstOrNull()?.let { w.pace = it.toInt(); build() } } }
            toggle("Stop after the first time", null, w.once) { w.once = it; tell() }
            link("Ends", WatchWords.ends(w), false) { ends() }
            toggle("Important", "Comes first in the list and in stacks", w.important) { w.important = it }
        }
        if (was == null && !store.locked) toggle("Put a card on the home screen", null, atHome) { atHome = it }
    }

    private fun ends() {
        val t = LocalDate.now(); fun end(d: LocalDate) = d.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        showPicker(this, pal, "Ends", listOf("0" to "Never", "${end(t)}" to "At the end of today", "${end(t.plusDays(1))}" to "Tomorrow", "${end(t.plusDays(7))}" to "In 7 days", "${end(t.plusDays(30))}" to "In 30 days", "own" to "On a day of your choice…").map { PickRow(it.first, it.second) }, false, setOf("${w.until}")) { k -> k.firstOrNull()?.let { x -> if (x == "own") day { w.until = end(it); build() } else { w.until = x.toLong(); build() } } }
    }

    // ---- start

    private fun start() {
        if (w.missing() != null) return
        if (was == null && Watches.all(store).size >= Watches.MOST) { say("That's ${Watches.MOST} watches, the most there can be"); return }
        go?.isEnabled = false; hideKeyboard()
        if (w.name.isEmpty()) w.name = WatchWords.name(w)
        val c = w.copy(); val s = seen; val app = applicationContext
        Thread {
            val bad = try { Watches.keep(app, c, s); null } catch (e: Exception) { android.util.Log.w("AI Watch", "couldn't start", e); "That couldn't be saved" }
            ui.post { if (bad != null) { say(bad); go?.isEnabled = true } else {
                if (atHome && was == null && !store.locked) Describe.carryOut(store, Plan(listOf(Step.Card(CardSpec(CardKind.WATCH).apply { text = c.id; title = c.name }))), intent.getLongExtra(INTO, -1))
                setResult(RESULT_OK)
                if (isDestroyed) return@post
                val p = getSharedPreferences("watch", MODE_PRIVATE)
                if (c.tell != Watch.SILENT && !Hold.mayTell(this) && !p.getBoolean("asked", false)) { p.edit().putBoolean("asked", true).apply(); requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), MAY) } else done()
            } }
        }.start()
    }
    private fun done() { say(if (was != null) "Saved" else if (w.tell != Watch.SILENT && !Hold.mayTell(this)) "Watching. News shows up in AI Watch and on cards" else "Watching ${w.name}"); finish() }
    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) { super.onRequestPermissionsResult(code, p, r); if (code == MAY) done() }
}
