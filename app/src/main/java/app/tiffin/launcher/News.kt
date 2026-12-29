package app.tiffin.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Outline
import android.net.Uri
import android.text.InputType
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.max

class Headline(val title: String, val source: String, val url: String, val at: Long, val image: String = "")

/**
 * Stories by topic, from the public feeds of newspapers and broadcasters, which come with pictures. A topic of the user's
 * own, and every topic in another language than English, comes from Google News, whose feed has none.
 */
object News {
    const val ALL = "ALL"
    const val FRESH = 30 * 60_000L
    private const val OLD = 4 * 86_400_000L
    val TOPICS = linkedMapOf("TOP" to "Top stories", "NATION" to "Your country", "WORLD" to "World", "BUSINESS" to "Business", "TECHNOLOGY" to "Technology",
        "SCIENCE" to "Science", "HEALTH" to "Health", "SPORTS" to "Sport", "ENTERTAINMENT" to "Entertainment")

    fun name(topic: String) = if (topic == ALL) "For you" else TOPICS[topic] ?: topic

    // ---- where the stories come from

    private fun bbc(s: String) = "BBC" to "https://feeds.bbci.co.uk/$s/rss.xml"
    private fun guardian(s: String) = "The Guardian" to "https://www.theguardian.com/$s/rss"
    private fun abc(n: Int) = "ABC News" to "https://www.abc.net.au/news/feed/$n/rss.xml"
    private fun times(s: String) = "The Times of India" to "https://timesofindia.indiatimes.com/$s.cms"
    private fun hindu(s: String) = "The Hindu" to "https://www.thehindu.com/$s/feeder/default.rss"
    private val sbs = "SBS News" to "https://www.sbs.com.au/news/feed"

    private fun feeds(topic: String, land: String): List<Pair<String, String>> = when (topic) {
        "TOP" -> when (land) { "AU" -> listOf(abc(51120), sbs, guardian("australia-news")); "IN" -> listOf(times("rssfeedstopstories"), hindu("news/national"), bbc("news")); "US" -> listOf(bbc("news/world/us_and_canada"), guardian("us-news"), bbc("news")); else -> listOf(bbc("news"), guardian("world")) }
        "NATION" -> when (land) { "AU" -> listOf(guardian("australia-news"), abc(51120), sbs); "IN" -> listOf(hindu("news/national"), times("rssfeeds/-2128936835")); "GB" -> listOf(bbc("news/uk"), guardian("uk-news")); "US" -> listOf(guardian("us-news"), bbc("news/world/us_and_canada")); else -> emptyList() }
        "WORLD" -> listOf(bbc("news/world"), guardian("world"))
        "BUSINESS" -> (when (land) { "AU" -> listOf(abc(51892)); "IN" -> listOf(times("rssfeeds/1898055")); else -> emptyList() }) + listOf(bbc("news/business"), guardian("business"))
        "TECHNOLOGY" -> listOf("The Verge" to "https://www.theverge.com/rss/index.xml", "9to5Google" to "https://9to5google.com/feed/", "Ars Technica" to "https://feeds.arstechnica.com/arstechnica/index", guardian("technology"), bbc("news/technology"))
        "SCIENCE" -> listOf(bbc("news/science_and_environment"), guardian("science"), "NASA" to "https://www.nasa.gov/feed/")
        "HEALTH" -> listOf(bbc("news/health"), guardian("society/health"))
        "SPORTS" -> when (land) { "AU" -> listOf(abc(45924), guardian("au/sport")); "IN" -> listOf(times("rssfeeds/4719148"), hindu("sport"), bbc("sport")); else -> listOf(bbc("sport"), guardian("sport")) }
        "ENTERTAINMENT" -> listOf(bbc("news/entertainment_and_arts"), guardian("culture"), "Variety" to "https://variety.com/feed/")
        else -> emptyList()
    }

    private fun google(topic: String): String {
        val l = Locale.getDefault()
        val land = l.country.ifEmpty { "US" }
        val where = "hl=${l.language}-$land&gl=$land&ceid=$land:${l.language}"
        return "https://news.google.com/rss" + when (topic) {
            "TOP" -> "?$where"
            in TOPICS -> "/headlines/section/topic/$topic?$where"
            // Without a limit, a search brings up stories that are months old.
            else -> "/search?q=${Uri.encode("$topic when:7d")}&$where"
        }
    }

    /** Empty when nothing answers. Call it off the main thread. */
    fun fetch(topic: String): List<Headline> {
        val l = Locale.getDefault()
        val from = if (l.language == "en") feeds(topic, l.country) else emptyList()
        val lists = all(from) { (name, url) -> parse(Net.get(url), name).filter { it.at == 0L || System.currentTimeMillis() - it.at < OLD } }
        val out = turns(lists).distinctBy { it.title }.take(30)
        return out.ifEmpty { try { parse(Net.get(google(topic)), null).take(30) } catch (_: Exception) { emptyList() } }
    }

    /** Does [work] for all at the same time, and leaves out what fails. */
    fun <A, B> all(from: List<A>, work: (A) -> List<B>): List<List<B>> {
        val out = arrayOfNulls<List<B>>(from.size)
        from.mapIndexed { i, a -> Thread { try { out[i] = work(a) } catch (_: Exception) {} }.apply { start() } }.forEach { it.join() }
        return out.map { it ?: emptyList() }
    }

    /** The first of each list, then the second of each, and so on. */
    private fun <A> turns(lists: List<List<A>>) = (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }

    private val picture = Regex("<img[^>]*?src=[\"']([^\"']+)")

    /** Reads RSS and Atom. [name] is the paper, or null when each story says which one it is from. */
    private fun parse(xml: String, name: String?): List<Headline> {
        val x = android.util.Xml.newPullParser().apply { setInput(xml.trimStart('\uFEFF', ' ', '\n', '\r').reader()) }
        val out = ArrayList<Headline>()
        var title = ""; var link = ""; var source = ""; var at = 0L; var image = ""; var best = 0; var inside = false
        fun offer(url: String?, width: Int) {
            if (url.isNullOrBlank() || !url.startsWith("http")) return
            // The widest one that isn't far wider than the screen
            val w = if (width > 1600) 1 else max(1, width)
            if (w > best) { best = w; image = url }
        }
        while (x.next() != XmlPullParser.END_DOCUMENT && out.size < 25) when (x.eventType) {
            XmlPullParser.START_TAG -> if (x.name == "item" || x.name == "entry") { inside = true; title = ""; link = ""; source = name ?: ""; at = 0L; image = ""; best = 0 } else if (inside) {
                fun a(k: String) = x.getAttributeValue(null, k)
                val media = x.prefix == "media"
                when {
                    media && (x.name == "content" || x.name == "thumbnail") -> { val w = a("width")?.toIntOrNull() ?: 0; val h = a("height")?.toIntOrNull() ?: 0; if (a("medium") != "video" && h <= w) offer(a("url"), w) }
                    media -> {}
                    x.name == "enclosure" -> if (a("type")?.startsWith("image") == true) offer(a("url"), 0)
                    x.name == "title" -> title = x.nextText()
                    x.name == "link" -> { val h = a("href"); if (h != null) { if (a("rel").let { it == null || it == "alternate" }) link = h } else link = x.nextText().trim() }
                    x.name == "source" && name == null -> source = x.nextText()
                    x.name == "pubDate" || x.name == "published" -> at = time(x.nextText().trim())
                    x.name == "description" || x.name == "encoded" || x.name == "content" || x.name == "summary" -> if (image.isEmpty() && name != null) { val t = try { x.nextText() } catch (_: org.xmlpull.v1.XmlPullParserException) { "" }; offer(picture.find(t)?.groupValues?.get(1)?.replace("&amp;", "&")?.replace("&#038;", "&"), 0) }
                }
            }
            XmlPullParser.END_TAG -> if (x.name == "item" || x.name == "entry") {
                inside = false
                val t = android.text.Html.fromHtml(title, 0).toString().removeSuffix(" - $source").trim()
                if (t.isNotEmpty() && link.startsWith("https://")) out.add(Headline(t, source.substringBefore(" – ").substringBefore(" | "), link, at,
                    // The BBC's feed has small pictures, and the same address has them larger.
                    image.replace("http://", "https://").replace("/ace/standard/240/", "/ace/standard/800/")))
            }
        }
        return out
    }

    private fun time(s: String): Long = try {
        (if (s.length > 10 && s[4] == '-') java.time.OffsetDateTime.parse(s).toInstant() else java.time.ZonedDateTime.parse(s, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()).toEpochMilli()
    } catch (_: Exception) { 0L }

    // ---- what was read last, kept in a file of its own

    private var kept: JSONObject? = null
    private fun file(ctx: Context) = File(ctx.filesDir, "news.json")
    private fun kept(ctx: Context) = kept ?: (try { JSONObject(file(ctx).readText()) } catch (_: Exception) { JSONObject() }).also { kept = it }

    fun list(ctx: Context, topic: String): List<Headline> = kept(ctx).optJSONObject(topic)?.optJSONArray("l")?.let { a ->
        List(a.length()) { a.getJSONObject(it) }.map { Headline(it.getString("t"), it.getString("s"), it.getString("u"), it.getLong("a"), it.optString("i")) }
    } ?: emptyList()

    fun readAt(ctx: Context, topic: String): Long = kept(ctx).optJSONObject(topic)?.optLong("ts") ?: 0L

    /** Keeps the new stories, and drops topics that aren't followed any more. */
    fun keep(ctx: Context, topics: List<String>, got: Map<String, List<Headline>>) {
        val o = kept(ctx)
        for (k in o.keys().asSequence().toList()) if (k !in topics) o.remove(k)
        for ((k, l) in got) o.put(k, JSONObject().put("ts", System.currentTimeMillis()).put("l", JSONArray().also { a -> l.forEach { a.put(JSONObject().put("t", it.title).put("s", it.source).put("u", it.url).put("a", it.at).put("i", it.image)) } }))
        val s = o.toString()
        Pictures.pool.execute { try { file(ctx).writeText(s) } catch (_: Exception) {} }
    }

    /** One story of each topic in turn, without the ones that are in several. */
    fun mix(ctx: Context, topics: List<String>): List<Headline> = turns(topics.map { list(ctx, it) }).distinctBy { it.title }.take(60)

    fun age(at: Long): String {
        val m = (System.currentTimeMillis() - at) / 60_000
        return when { at <= 0 -> ""; m < 1 -> "now"; m < 60 -> "$m min ago"; m < 48 * 60 -> "${m / 60} h ago"; else -> "${m / 1440} days ago" }
    }

    fun pickTopics(act: android.app.Activity, store: Store, done: () -> Unit) {
        val keys = TOPICS.keys.toList()
        val on = store.newsTopics
        val picked = BooleanArray(keys.size) { keys[it] in on }
        val own = EditText(act).apply {
            hint = "Your own, with commas in between"; setText(on.filter { it !in TOPICS }.joinToString(", ")); setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(act.dpi(20), act.dpi(8), act.dpi(20), 0) }
        for ((i, k) in keys.withIndex()) box.addView(com.google.android.material.checkbox.MaterialCheckBox(act).apply { text = TOPICS[k]; textSize = 16f; isChecked = picked[i]; setOnCheckedChangeListener { _, c -> picked[i] = c } }, LinearLayout.LayoutParams(-1, -2))
        box.addView(own, LinearLayout.LayoutParams(-1, -2))
        MaterialAlertDialogBuilder(act).setTitle("News topics").setView(ScrollView(act).apply { addView(box) }).setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                store.newsTopics = keys.filterIndexed { i, _ -> picked[i] } + own.text.split(',').map { it.trim().take(60) }.filter { it.isNotEmpty() && it !in TOPICS && it != ALL }.distinct().take(8)
                done()
            }.show()
    }
}

/** What a swipe to the right opens: the Google app when this is on, or else AI Launcher's own page of news. */
var Store.googleDiscover: Boolean
    get() = sp.getBoolean("googleDiscover", false)
    set(v) = sp.edit().putBoolean("googleDiscover", v).apply()

var Store.newsTopics: List<String>
    get() = sp.getString("newsTopics", null)?.split("\n")?.filter { it.isNotEmpty() }?.ifEmpty { null } ?: listOf("TOP", "TECHNOLOGY", "WORLD")
    set(v) = sp.edit().putString("newsTopics", v.joinToString("\n")).apply()

/** Loads the pictures of the stories, and keeps them for two days. */
object Pictures {
    val pool = Executors.newFixedThreadPool(4)
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private val memory = object : LruCache<String, Bitmap>(48 * 1024) { override fun sizeOf(k: String, b: Bitmap) = b.allocationByteCount / 1024 + 1 }
    private const val MOST = 8 shl 20

    private fun dir(ctx: Context) = File(ctx.cacheDir, "news").apply { mkdirs() }

    fun clean(ctx: Context) = pool.execute { dir(ctx).listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 2 * 86_400_000L) it.delete() } }

    fun into(v: ImageView, url: String, width: Int) {
        if (v.tag == url && v.drawable != null) return
        v.tag = url
        v.animate().cancel()
        val key = "$width $url"
        memory.get(key)?.let { v.setImageBitmap(it); v.alpha = 1f; return }
        v.setImageDrawable(null)
        val ctx = v.context.applicationContext
        pool.execute {
            // It has scrolled away in the meantime.
            if (v.tag != url) return@execute
            val b = try { read(ctx, url, width) } catch (_: Exception) { null } ?: return@execute
            memory.put(key, b)
            ui.post { if (v.tag == url) { v.setImageBitmap(b); v.alpha = 0f; v.animate().alpha(1f).setDuration(180).start() } }
        }
    }

    private fun read(ctx: Context, url: String, width: Int): Bitmap {
        val f = File(dir(ctx), java.security.MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }.take(40))
        val bytes = if (f.exists()) f.readBytes() else load(url).also { b -> File(f.path + "." + Thread.currentThread().id).let { it.writeBytes(b); it.renameTo(f) } }
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { d, info, _ -> d.setTargetSampleSize(max(1, info.size.width / max(1, width))) }
    }

    private fun load(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 10_000
        c.setRequestProperty("User-Agent", "AI-Launcher/1.0")
        try {
            if (c.responseCode != 200 || c.contentLength > MOST) throw java.io.IOException("HTTP ${c.responseCode}")
            val out = java.io.ByteArrayOutputStream()
            c.inputStream.use { i -> val b = ByteArray(16384); while (true) { val n = i.read(b); if (n < 0) break; out.write(b, 0, n); if (out.size() > MOST) throw java.io.IOException("too large") } }
            return out.toByteArray()
        } finally { c.disconnect() }
    }
}

/** The page to the left of the home screen: stories with their pictures, in and out with a swipe. */
class NewsPanel(private val act: HomeActivity) : SidePanel(act, true) {
    private val store = act.store
    private var night = true
    private var ink = 0; private var faint = 0; private var paper = 0; private var card = 0; private var line = 0; private var accent = 0
    private lateinit var pull: SwipeRefreshLayout
    private lateinit var list: RecyclerView
    private lateinit var chips: LinearLayout
    private lateinit var note: TextView
    private lateinit var top: LinearLayout
    private var topic = News.ALL
    private var split = false
    private var loading = false
    private var shown: List<String>? = null
    private var rows: List<Headline> = emptyList()
    private var insetTop = 0
    private var insetBottom = 0

    init { build() }

    /** Light or dark along with the phone, like the pages of the Google app. */
    private fun build() {
        night = act.nightNow
        ink = if (night) 0xFFE8EAED.toInt() else 0xFF1F1F1F.toInt()
        faint = if (night) 0xFFA8ACB3.toInt() else 0xFF5F6368.toInt()
        paper = if (night) 0xFF131416.toInt() else 0xFFF3F5F9.toInt()
        card = if (night) 0xFF1F2124.toInt() else 0xFFFFFFFF.toInt()
        line = if (night) 0xFF2C2F33.toInt() else 0xFFE1E5EB.toInt()
        accent = if (night) ACCENT else 0xFF0B57D0.toInt()
        removeAllViews()
        shown = null
        setBackgroundColor(paper)
        top = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(8), act.dpi(12), 0, act.dpi(10)) }
        bar.addView(text(act, "News", 28f, ink, true).apply { isAccessibilityHeading = true }, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(text(act, "Open Discover", 14f, accent, true).apply { setPadding(act.dpi(12), act.dpi(12), act.dpi(12), act.dpi(12)); background = ripple(line, null, rect(-1, act.dp(20f))); setOnClickListener { act.openDiscover() } })
        chips = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        note = text(act, "", 12.5f, faint).apply { setPadding(act.dpi(8), act.dpi(12), act.dpi(8), act.dpi(12)); accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE; setOnClickListener { load(true) } }
        top.addView(bar, LinearLayout.LayoutParams(-1, -2))
        top.addView(HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; addView(chips) }, LinearLayout.LayoutParams(-1, -2))
        top.addView(note, LinearLayout.LayoutParams(-1, -2))
        list = RecyclerView(act).apply { clipToPadding = false; adapter = Cards(); itemAnimator = null }
        pull = SwipeRefreshLayout(act).apply {
            setColorSchemeColors(accent); setProgressBackgroundColorSchemeColor(card)
            setOnRefreshListener { load(true); if (!loading) isRefreshing = false }
            addView(list, LayoutParams(-1, -1))
        }
        addView(pull, LayoutParams(-1, -1))
        columns(); place()
    }

    private fun columns() { list.layoutManager = StaggeredGridLayoutManager(if (split) 2 else 1, RecyclerView.VERTICAL).apply { gapStrategy = StaggeredGridLayoutManager.GAP_HANDLING_NONE } }

    /** Keeps the place in the list. */
    fun setSplit(on: Boolean) { if (split != on) { split = on; (list.layoutManager as StaggeredGridLayoutManager).spanCount = if (on) 2 else 1 } }

    fun setInsets(top: Int, bottom: Int) { insetTop = top; insetBottom = bottom; place() }

    private fun place() {
        (pull.layoutParams as LayoutParams).topMargin = insetTop
        list.setPadding(act.dpi(9), 0, act.dpi(9), insetBottom + act.dpi(24))
        pull.requestLayout()
    }

    /** Brings the page up to date. Called as it starts to slide in, so what is there already shows at once. */
    fun refresh() {
        if (night != act.nightNow) build()
        if (topic != News.ALL && topic !in store.newsTopics) topic = News.ALL
        // Stories from a while ago make way for new ones, so it starts at the top again.
        if (!isOpen && store.newsTopics.any { System.currentTimeMillis() - News.readAt(act, it) > News.FRESH }) list.scrollToPosition(0)
        show()
        if (!loading) Pictures.clean(act.applicationContext)
        load(false)
    }

    private fun load(all: Boolean) {
        if (loading) return
        val now = System.currentTimeMillis()
        val want = store.newsTopics.filter { all || now - News.readAt(act, it) > News.FRESH }
        if (want.isEmpty()) return
        loading = true
        if (all || rows.isEmpty()) pull.isRefreshing = true
        showNote()
        Thread {
            val got = want.zip(News.all(want) { News.fetch(it) }).filter { it.second.isNotEmpty() }.toMap()
            act.runOnUiThread {
                loading = false
                if (act.isDestroyed) return@runOnUiThread
                News.keep(act.applicationContext, store.newsTopics, got)
                pull.isRefreshing = false
                if (all && got.isEmpty()) act.toast("News isn't available right now")
                // Someone who has started to read keeps the page as it is, unless they asked for a new one.
                if (all || !list.canScrollVertically(-1)) { show(); if (all) list.scrollToPosition(0) } else showNote()
                // Topics that were added while others were loading
                if (isOpen && store.newsTopics != tried && store.newsTopics.any { News.readAt(act, it) == 0L }) { tried = store.newsTopics; load(false) }
            }
        }.start()
    }
    private var tried: List<String> = emptyList()

    private fun showNote() {
        val at = if (topic == News.ALL) store.newsTopics.maxOfOrNull { News.readAt(act, it) } ?: 0L else News.readAt(act, topic)
        note.text = when { loading && at == 0L -> "Loading…"; loading -> "Updating…"; at == 0L -> "News isn't available right now. Pull down to try again"; else -> "Updated ${News.age(at)}" }
    }

    private fun show() {
        showNote()
        val l = if (topic == News.ALL) News.mix(act, store.newsTopics) else News.list(act, topic)
        val now = listOf(topic) + store.newsTopics + l.map { it.url }
        // Leaves the page alone when nothing is new, so that it stays where it was scrolled to.
        if (now == shown) return
        shown = now
        chips.removeAllViews()
        for (t in listOf(News.ALL) + store.newsTopics) chip(News.name(t), t == topic) { if (t != topic) { topic = t; show(); list.scrollToPosition(0) } }
        chip("Topics…", false) { News.pickTopics(act, store) { refresh() } }
        rows = l
        list.adapter?.notifyDataSetChanged()
    }

    private fun chip(s: String, on: Boolean, tap: () -> Unit) = chips.addView(text(act, s, 14f, if (on) (if (night) ON_ACCENT else -1) else ink, true).apply {
        setPadding(act.dpi(16), act.dpi(10), act.dpi(16), act.dpi(10))
        background = ripple(line, rect(if (on) accent else card, act.dp(20f)), rect(-1, act.dp(20f)))
        isSelected = on
        setOnClickListener { tap() }
    }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = act.dpi(8) })

    // ---- the cards

    private fun rounded(r: Float) = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, r) }

    /** A picture that keeps its shape while it is loading. */
    private inner class Shot(private val high: Float) : ImageView(act) {
        init { scaleType = ScaleType.CENTER_CROP; setBackgroundColor(line); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        override fun onMeasure(w: Int, h: Int) { val s = MeasureSpec.getSize(w); setMeasuredDimension(s, (s * high).toInt()) }
    }

    private inner class Card(val kind: Int) : RecyclerView.ViewHolder(LinearLayout(act)) {
        val box = itemView as LinearLayout
        val shot: Shot? = when (kind) { BIG -> Shot(0.56f); SMALL -> Shot(1f); else -> null }
        val title = text(act, "", if (kind == BIG) 19f else 16f, ink, true).apply { maxLines = if (kind == SMALL) 4 else 5; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1.1f) }
        val from = text(act, "", 12.5f, faint).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val share = FrameLayout(act).apply {
            addView(ImageView(act).apply { setImageDrawable(Glyph("share", faint)) }, FrameLayout.LayoutParams(act.dpi(18), act.dpi(18), Gravity.CENTER))
            contentDescription = "Share"; background = ripple(line, null, rect(-1, act.dp(20f)))
        }

        init {
            box.layoutParams = StaggeredGridLayoutManager.LayoutParams(-1, -2).apply { setMargins(act.dpi(5), 0, act.dpi(5), act.dpi(10)) }
            box.background = ripple(line, rect(card, act.dp(22f)), rect(-1, act.dp(22f)))
            box.outlineProvider = rounded(act.dp(22f)); box.clipToOutline = true
            val foot = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            foot.addView(from, LinearLayout.LayoutParams(0, -2, 1f))
            foot.addView(share, LinearLayout.LayoutParams(act.dpi(44), act.dpi(44)))
            val words = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(act.dpi(16), act.dpi(13), act.dpi(6), act.dpi(3)) }
            words.addView(title, LinearLayout.LayoutParams(-1, -2).apply { marginEnd = act.dpi(10) })
            words.addView(foot, LinearLayout.LayoutParams(-1, -2))
            if (kind == SMALL) {
                box.orientation = LinearLayout.HORIZONTAL
                box.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
                shot!!.outlineProvider = rounded(act.dp(14f)); shot.clipToOutline = true
                box.addView(shot, LinearLayout.LayoutParams(act.dpi(104), -2).apply { setMargins(0, act.dpi(14), act.dpi(14), act.dpi(14)) })
            } else {
                box.orientation = LinearLayout.VERTICAL
                if (shot != null) box.addView(shot, LinearLayout.LayoutParams(-1, -2))
                box.addView(words, LinearLayout.LayoutParams(-1, -2))
            }
        }

        fun bind(h: Headline) {
            title.text = h.title
            from.text = listOf(h.source, News.age(h.at)).filter { it.isNotEmpty() }.joinToString("  ·  ")
            if (shot != null) Pictures.into(shot, h.image, if (kind == SMALL) act.dpi(104) else resources.displayMetrics.widthPixels / (if (split) 2 else 1))
            box.setOnClickListener { act.openUrl(h.url) }
            share.setOnClickListener { try { act.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, "${h.title}\n${h.url}"), null)) } catch (_: Exception) {} }
        }
    }

    private inner class Cards : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size + 1
        // Two large pictures, then two small ones
        override fun getItemViewType(i: Int) = if (i == 0) TOP else if (rows[i - 1].image.isEmpty()) PLAIN else if ((i - 1) % 4 < 2) BIG else SMALL
        override fun onCreateViewHolder(p: ViewGroup, kind: Int): RecyclerView.ViewHolder {
            if (kind != TOP) return Card(kind)
            (top.parent as? ViewGroup)?.removeView(top)
            top.layoutParams = StaggeredGridLayoutManager.LayoutParams(-1, -2).apply { isFullSpan = true; setMargins(act.dpi(5), 0, act.dpi(5), 0) }
            return object : RecyclerView.ViewHolder(top) {}.apply { setIsRecyclable(false) }
        }
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) { if (h is Card) h.bind(rows[i - 1]) }
    }

    private companion object { const val TOP = 0; const val BIG = 1; const val SMALL = 2; const val PLAIN = 3 }
}
