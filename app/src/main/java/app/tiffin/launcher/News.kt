package app.tiffin.launcher

import android.net.Uri
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.util.Locale

class Headline(val title: String, val source: String, val url: String, val at: Long)

/** Headlines from the public feeds of Google News, by topic. They need no account and no key. */
object News {
    const val ALL = "ALL"
    const val FRESH = 30 * 60_000L
    val TOPICS = linkedMapOf("TOP" to "Top stories", "NATION" to "Your country", "WORLD" to "World", "BUSINESS" to "Business", "TECHNOLOGY" to "Technology",
        "SCIENCE" to "Science", "HEALTH" to "Health", "SPORTS" to "Sport", "ENTERTAINMENT" to "Entertainment")

    fun name(topic: String) = if (topic == ALL) "For you" else TOPICS[topic] ?: topic

    private fun address(topic: String): String {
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

    /** Throws when there is no answer. Call it off the main thread. */
    fun fetch(topic: String): List<Headline> {
        val x = android.util.Xml.newPullParser().apply { setInput(Net.get(address(topic)).reader()) }
        val date = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
        val out = ArrayList<Headline>()
        var title = ""; var link = ""; var source = ""; var at = 0L; var inside = false
        while (x.next() != XmlPullParser.END_DOCUMENT && out.size < 25) when (x.eventType) {
            XmlPullParser.START_TAG -> if (x.name == "item") { inside = true; title = ""; link = ""; source = ""; at = 0L } else if (inside) when (x.name) {
                "title" -> title = x.nextText()
                "link" -> link = x.nextText()
                "source" -> source = x.nextText()
                "pubDate" -> at = try { date.parse(x.nextText())?.time ?: 0L } catch (_: java.text.ParseException) { 0L }
            }
            XmlPullParser.END_TAG -> if (x.name == "item") { inside = false; if (title.isNotBlank() && link.startsWith("https://")) out.add(Headline(title.removeSuffix(" - $source").trim(), source, link, at)) }
        }
        return out
    }

    /** One story of each topic in turn, without the ones that are in several. */
    fun mix(store: Store): List<Headline> {
        val lists = store.newsTopics.map { store.headlines(it) }
        return (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }.distinctBy { it.title }.take(40)
    }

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

/** What a swipe to the right opens: the Google app when this is on, or else Tiffin's own page of news. */
var Store.googleDiscover: Boolean
    get() = sp.getBoolean("googleDiscover", false)
    set(v) = sp.edit().putBoolean("googleDiscover", v).apply()

var Store.newsTopics: List<String>
    get() = sp.getString("newsTopics", null)?.split("\n")?.filter { it.isNotEmpty() }?.ifEmpty { null } ?: listOf("TOP", "TECHNOLOGY", "WORLD")
    set(v) = sp.edit().putString("newsTopics", v.joinToString("\n")).apply()

private fun Store.news() = try { JSONObject(sp.getString("news", null) ?: "{}") } catch (_: Exception) { JSONObject() }

fun Store.headlines(topic: String): List<Headline> = news().optJSONObject(topic)?.optJSONArray("l")?.let { a ->
    List(a.length()) { a.getJSONObject(it) }.map { Headline(it.getString("t"), it.getString("s"), it.getString("u"), it.getLong("a")) }
} ?: emptyList()

fun Store.headlinesAt(topic: String): Long = news().optJSONObject(topic)?.optLong("ts") ?: 0L

/** Keeps the new headlines, and drops topics that aren't followed any more. */
fun Store.keepHeadlines(got: Map<String, List<Headline>>) {
    val o = news()
    for (k in o.keys().asSequence().toList()) if (k !in newsTopics) o.remove(k)
    for ((k, l) in got) o.put(k, JSONObject().put("ts", System.currentTimeMillis()).put("l", JSONArray().also { a -> l.forEach { a.put(JSONObject().put("t", it.title).put("s", it.source).put("u", it.url).put("a", it.at)) } }))
    sp.edit().putString("news", o.toString()).apply()
}

/** The page to the left of the home screen: headlines, in and out with a swipe. */
class NewsPanel(private val act: HomeActivity) : SidePanel(act, true) {
    private val store = act.store
    private val look = Look(false)
    private val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(act).apply { overScrollMode = OVER_SCROLL_NEVER; isVerticalScrollBarEnabled = false; clipToPadding = false; addView(col) }
    private val chips = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
    private val note = text(act, "", 12.5f, withAlpha(look.text, 0xA0)).apply { setPadding(act.dpi(8), act.dpi(12), act.dpi(8), act.dpi(10)); accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val stories = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
    private var topic = News.ALL
    private var split = false
    private var loading = false
    private var shown: List<String>? = null

    init {
        setBackgroundColor(0xD60B0E15.toInt())
        addView(scroll, LayoutParams(-1, -1))
        val top = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(8), act.dpi(14), 0, act.dpi(12)) }
        top.addView(text(act, "News", 28f, look.text, true).apply { isAccessibilityHeading = true }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(word("Refresh") { load(true) })
        top.addView(word("Open Discover") { act.openDiscover() })
        col.addView(top, LinearLayout.LayoutParams(-1, -2))
        col.addView(HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; addView(chips) }, LinearLayout.LayoutParams(-1, -2))
        col.addView(note, LinearLayout.LayoutParams(-1, -2))
        col.addView(stories, LinearLayout.LayoutParams(-1, -2))
    }

    private fun word(s: String, tap: () -> Unit) = text(act, s, 14f, ACCENT, true).apply {
        setPadding(act.dpi(12), act.dpi(12), act.dpi(12), act.dpi(12)); background = ripple(look.press, null, rect(-1, act.dp(20f))); setOnClickListener { tap() }
    }

    fun setSplit(on: Boolean) { if (split != on) { split = on; shown = null; if (isOpen) show() } }

    fun setInsets(top: Int, bottom: Int) {
        (scroll.layoutParams as LayoutParams).topMargin = top
        scroll.setPadding(act.dpi(14), 0, act.dpi(14), bottom + act.dpi(24))
        scroll.requestLayout()
    }

    /** Brings the page up to date. Called as it starts to slide in, so what is there already shows at once. */
    fun refresh() { if (topic != News.ALL && topic !in store.newsTopics) topic = News.ALL; show(); load(false) }

    private fun load(all: Boolean) {
        if (loading) return
        val now = System.currentTimeMillis()
        val want = store.newsTopics.filter { all || now - store.headlinesAt(it) > News.FRESH }
        if (want.isEmpty()) return
        loading = true
        showNote()
        Thread {
            val got = HashMap<String, List<Headline>>()
            want.map { t -> Thread { try { News.fetch(t).let { if (it.isNotEmpty()) synchronized(got) { got[t] = it } } } catch (_: Exception) {} }.apply { start() } }.forEach { it.join() }
            act.runOnUiThread {
                loading = false
                if (got.isNotEmpty()) store.keepHeadlines(got)
                if (!act.isDestroyed) { if (isOpen && topic in listOf(News.ALL) + got.keys) show() else showNote(); if (topicsMissing()) load(false) }
            }
        }.start()
    }
    /** Topics that were added while others were loading. */
    private fun topicsMissing() = isOpen && store.newsTopics.any { store.headlinesAt(it) == 0L } && store.newsTopics != tried.also { tried = store.newsTopics }
    private var tried: List<String> = emptyList()

    private fun showNote() {
        val at = if (topic == News.ALL) store.newsTopics.maxOfOrNull { store.headlinesAt(it) } ?: 0L else store.headlinesAt(topic)
        note.text = when { loading && at == 0L -> "Loading…"; loading -> "Updating…"; at == 0L -> "News isn't available right now. Check your connection and tap Refresh"; else -> "Google News  ·  updated ${News.age(at)}" }
    }

    private fun show() {
        showNote()
        val list = if (topic == News.ALL) News.mix(store) else store.headlines(topic)
        val now = listOf(topic) + store.newsTopics + list.map { it.url }
        // Leaves the page alone when nothing is new, so that it stays where it was scrolled to.
        if (now == shown) return
        shown = now
        chips.removeAllViews()
        for (t in listOf(News.ALL) + store.newsTopics) chip(News.name(t), t == topic) { if (t != topic) { topic = t; show(); scroll.scrollTo(0, 0) } }
        chip("Topics…", false) { News.pickTopics(act, store) { refresh() } }
        stories.removeAllViews()
        val cols = List(if (split) 2 else 1) { i -> LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }.also { stories.addView(it, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = act.dpi(10) }) } }
        for ((i, h) in list.withIndex()) cols[i % cols.size].addView(story(h, i < cols.size))
    }

    private fun chip(s: String, on: Boolean, tap: () -> Unit) = chips.addView(text(act, s, 14f, if (on) ON_ACCENT else look.text, true).apply {
        setPadding(act.dpi(16), act.dpi(10), act.dpi(16), act.dpi(10))
        background = ripple(look.press, if (on) rect(ACCENT, act.dp(20f)) else GlassDrawable(look, act.dp(20f), false, act.dp(1f)), rect(-1, act.dp(20f)))
        isSelected = on
        setOnClickListener { tap() }
    }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = act.dpi(8) })

    private fun story(h: Headline, lead: Boolean): View = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(act.dpi(18), act.dpi(15), act.dpi(18), act.dpi(16))
        background = ripple(look.press, GlassDrawable(look, act.dp(22f), lead, act.dp(1f)), rect(-1, act.dp(22f)))
        addView(text(act, listOf(h.source.substringBefore(" – ").substringBefore(" | "), News.age(h.at)).filter { it.isNotEmpty() }.joinToString("  ·  "), 12.5f, withAlpha(look.text, 0xA8)).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, 0, 0, act.dpi(6)) })
        addView(text(act, h.title, if (lead) 21f else 16.5f, look.text, lead).apply { maxLines = 5; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1.12f) })
        setOnClickListener { act.openUrl(h.url) }
        setOnLongClickListener {
            try { act.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, "${h.title}\n${h.url}"), null)) } catch (_: Exception) {}
            true
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = act.dpi(10) }
    }
}
