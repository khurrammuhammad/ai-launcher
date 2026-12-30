package app.tiffin.launcher

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Reads web pages and feeds as plain text. Nothing from them is ever run, loaded or followed. */
object WatchRead {
    private val signs = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "ndash" to "–", "mdash" to "—", "rsquo" to "’", "lsquo" to "‘", "ldquo" to "“", "rdquo" to "”", "hellip" to "…",
        "copy" to "©", "reg" to "®", "trade" to "™", "euro" to "€", "pound" to "£", "yen" to "¥", "deg" to "°", "times" to "×", "eacute" to "é", "middot" to "·", "bull" to "•")

    fun decode(s: String): String {
        if (s.indexOf('&') < 0) return s
        val out = StringBuilder(s.length); var i = 0
        while (i < s.length) {
            val c = s[i]
            val end = if (c == '&') s.indexOf(';', i + 1).takeIf { it in i + 2..i + 10 } else null
            if (end == null) { out.append(c); i++; continue }
            val n = s.substring(i + 1, end)
            val v = if (n[0] == '#') (if (n.length > 2 && n[1] in "xX") n.drop(2).toIntOrNull(16) else n.drop(1).toIntOrNull())?.takeIf { it in 1..0x10FFFF && it !in 0xD800..0xDFFF }?.let { String(Character.toChars(it)) } else signs[n]
            if (v == null) { out.append(c); i++ } else { out.append(v); i = end + 1 }
        }
        return out.toString()
    }

    private fun tidy(s: String) = decode(s).replace(Regex("[\\s\\u00A0\\u200B-\\u200F\\uFEFF]+"), " ").trim()

    // ---- pages

    /** A page in lines. [heads] are the places of its headings. */
    class Text(val title: String, val lines: List<String>, val heads: List<Int>, val scripts: Int, val password: Boolean)

    private val skip = setOf("script", "style", "noscript", "svg", "template", "nav", "footer", "aside", "iframe", "select", "button", "form", "dialog", "head", "canvas", "video", "audio")
    private val raw = setOf("script", "style", "noscript", "template", "iframe", "svg")
    private val block = setOf("p", "div", "li", "ul", "ol", "tr", "td", "th", "table", "br", "hr", "h1", "h2", "h3", "h4", "h5", "h6", "section", "article", "main", "header", "dt", "dd", "dl", "blockquote", "pre", "figcaption", "summary", "details", "label", "option")
    /** What moves by itself, or is about the site and not about its subject. */
    private val moving = Regex("\\b\\d+\\s*(?:s|sec|seconds?|min|mins|minutes?|h|hrs?|hours?|days?)\\s+ago\\b|\\bjust now\\b|\\b(?:last )?updated\\b.*\\d|\\b\\d[\\d.,]*[km]?\\s*(?:views?|likes?|shares?|comments?|followers?|reading|online|people (?:are )?(?:viewing|watching))\\b|cookies?\\b|\\baccept all\\b|\\badvert(?:isement|ising)?\\b|\\bsponsored\\b|\\ball rights reserved\\b|^©|^\\d{1,2}:\\d{2}(?::\\d{2})?(?: ?[ap]m)?$", RegexOption.IGNORE_CASE)

    /** One pass over the page, so its size doesn't matter much. Takes the main part when the page marks one. */
    fun text(html: String): Text {
        val all = ArrayList<Triple<String, Boolean, Boolean>>() // line, inside the main part, heading
        var title = ""; var scripts = 0; var password = false; var main = 0; var head = false
        val buf = StringBuilder()
        fun flush() { if (buf.isNotEmpty()) { val t = tidy(buf.toString()); buf.setLength(0); if (t.length > 1) all.add(Triple(t.take(600), main > 0, head)) } }
        var i = 0; val n = html.length
        while (i < n) {
            val c = html[i]
            if (c != '<') { val e = html.indexOf('<', i).let { if (it < 0) n else it }; buf.append(html, i, e); i = e; continue }
            if (html.startsWith("<!--", i)) { i = html.indexOf("-->", i + 4).let { if (it < 0) n else it + 3 }; continue }
            var j = i + 1; val close = j < n && html[j] == '/'; if (close) j++
            val from = j; while (j < n && html[j].isLetterOrDigit()) j++
            if (j == from) { if (j < n && (html[j] == '!' || html[j] == '?')) i = html.indexOf('>', j).let { if (it < 0) n else it + 1 } else { buf.append('<'); i++ }; continue }
            val tag = html.substring(from, j).lowercase()
            // A > between quotes belongs to the value.
            var q = ' '; while (j < n) { val x = html[j]; if (q != ' ') { if (x == q) q = ' ' } else if (x == '"' || x == '\'') q = x else if (x == '>') break; j++ }
            val attrs = if (tag == "input" || tag == "meta") html.substring(from, minOf(j, n)) else ""
            val own = j > 0 && j <= n && html[j - 1] == '/'
            j = minOf(n, j + 1)
            if (tag == "input" && attrs.contains("password", true)) password = true
            if (tag == "script" && !close) scripts++
            if (tag == "head" && !close) {
                val e = html.indexOf("</head", j, true).let { if (it < 0) j else it }
                Regex("<title[^>]*>([^<]{0,400})", RegexOption.IGNORE_CASE).find(html.substring(j, minOf(e, j + 400_000)))?.let { title = tidy(it.groupValues[1]) }
                var s = j; while (true) { s = html.indexOf("<script", s, true); if (s < 0 || s >= e) break; scripts++; s += 7 }
                i = e; continue
            }
            if (!close && !own && tag in skip) {
                flush()
                if (tag in raw) { val e = html.indexOf("</$tag", j, true); i = if (e < 0) n else html.indexOf('>', e).let { if (it < 0) n else it + 1 } }
                else {
                    var deep = 1; var p = j
                    while (deep > 0 && p < n) {
                        val a = html.indexOf('<', p); if (a < 0) { p = n; break }
                        if (html.startsWith("</$tag", a, true)) { deep--; p = html.indexOf('>', a).let { if (it < 0) n else it + 1 } }
                        else if (html.startsWith("<$tag", a, true) && html.getOrNull(a + tag.length + 1)?.isLetterOrDigit() != true) { deep++; p = a + 1 } else p = a + 1
                    }
                    // Something left open would swallow the rest of the page.
                    i = if (deep > 0) j else p
                }
                continue
            }
            if (tag in block) { flush(); if (tag == "main" || tag == "article") main = maxOf(0, main + if (close) -1 else 1); if (tag.length == 2 && tag[0] == 'h' && tag[1] in '1'..'4') head = !close } else if (tag == "img" || tag == "input") buf.append(' ')
            i = j
        }
        flush()
        val inner = all.filter { it.second }
        val use = (if (inner.sumOf { it.first.length } > 400) inner else all).filter { !(it.first.length < 90 && moving.containsMatchIn(it.first)) }
        // The same line twice, such as a menu for small screens, says nothing new.
        val seen = HashSet<String>(); val out = ArrayList<String>(); val heads = ArrayList<Int>()
        for (l in use) if (seen.add(l.first) && out.size < 1500) { if (l.third) heads.add(out.size); out.add(l.first) }
        return Text(title.ifEmpty { out.firstOrNull() ?: "" }, out, heads, scripts, password)
    }

    private val wall = Regex("just a moment|captcha|are you (?:a )?(?:human|robot)|verify you are human|attention required|access denied|unusual traffic|enable javascript and cookies|pardon our interruption|robot or human", RegexOption.IGNORE_CASE)

    /** Why there is nothing to read here, or null. */
    fun wall(t: Text): Why? {
        val size = t.lines.sumOf { it.length }
        return when {
            size < 2500 && (wall.containsMatchIn(t.title) || t.lines.any { it.length < 200 && wall.containsMatchIn(it) }) -> Why.BLOCKED
            t.password && size < 1200 -> Why.LOGIN
            size < 160 && t.scripts > 0 -> Why.SCRIPT
            t.lines.isEmpty() -> Why.BAD
            else -> null
        }
    }

    /** The lines under one heading, up to the next. Null when it isn't there any more. */
    fun under(t: Text, head: String): List<String>? {
        val at = t.heads.firstOrNull { t.lines[it].equals(head, true) } ?: return null
        val end = t.heads.firstOrNull { it > at } ?: t.lines.size
        return t.lines.subList(at + 1, end)
    }

    private val number = Regex("\\d[\\d.,\\u202F\\u00A0 ]*\\d|\\d")
    fun number(line: String): Double? = number.find(line)?.value?.let { price(it) }

    // ---- products

    /** "1,299.00", "1.299,00", "1 299" or "AU$ 529". Null for nothing, zero, or two numbers. */
    fun price(s: String): Double? {
        if (s.trimStart().startsWith("-")) return null
        val m = number.findAll(s).map { it.value.trim() }.toList().singleOrNull()?.replace(Regex("[\\s\\u202F\\u00A0]"), "") ?: return null
        val dot = m.lastIndexOf('.'); val comma = m.lastIndexOf(',')
        val plain = when {
            dot >= 0 && comma >= 0 -> if (dot > comma) m.replace(",", "") else m.replace(".", "").replace(',', '.')
            comma >= 0 -> if (Regex("^\\d+,\\d{1,2}$").matches(m)) m.replace(',', '.') else m.replace(",", "")
            m.count { it == '.' } > 1 -> m.replace(".", "")
            else -> m
        }
        return plain.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 && it < 1e9 }
    }

    private fun stock(s: String): Boolean? = s.substringAfterLast('/').lowercase().replace(Regex("[^a-z]"), "").let {
        when (it) { "instock", "limitedavailability", "onlineonly", "instoreonly", "available", "availablefororder" -> true
            "outofstock", "soldout", "discontinued", "preorder", "presale", "backorder", "oos", "unavailable", "reserved", "madetoorder" -> false; else -> null }
    }

    private fun kinds(o: JSONObject): List<String> = when (val t = o.opt("@type")) { is JSONArray -> List(t.length()) { t.optString(it) }; is String -> listOf(t); else -> emptyList() }.map { it.substringAfterLast('/') }
    private fun each(v: Any?): List<JSONObject> = when (v) { is JSONObject -> listOf(v); is JSONArray -> (0 until v.length()).mapNotNull { v.optJSONObject(it) }; else -> emptyList() }

    /** What is for sale on the page, from what shops write there for search engines, and only when it leaves no doubt. */
    fun products(html: String): List<WatchPick> {
        val out = ArrayList<WatchPick>()
        fun offers(name: String, id: String, v: Any?, single: Boolean) {
            val l = each(v)
            for (o in l) {
                if ("AggregateOffer" in kinds(o)) {
                    val inner = each(o.opt("offers"))
                    if (inner.isNotEmpty()) { offers(name, id, o.opt("offers"), false); continue }
                    val low = price(o.opt("lowPrice")?.toString() ?: ""); val high = price(o.opt("highPrice")?.toString() ?: "")
                    // From different sellers or for different versions, this could be anyone's price.
                    out.add(WatchPick(id, name, low, o.optString("priceCurrency").uppercase(), stock(o.optString("availability")), if (low != null && (high == null || low == high)) 2 else 1)); continue
                }
                val specs = each(o.opt("priceSpecification")).filter { s -> s.optString("priceType").let { !it.contains("List", true) && !it.contains("SRP", true) && !it.contains("Strikethrough", true) && !it.contains("MSRP", true) } && !s.has("billingDuration") && !s.has("referenceQuantity") && s.optString("@type") != "DeliveryChargeSpecification" }
                val spec = specs.firstOrNull { it.has("price") }
                val p = price(o.opt("price")?.toString() ?: spec?.opt("price")?.toString() ?: "")
                val cur = o.optString("priceCurrency").ifEmpty { spec?.optString("priceCurrency") ?: "" }.uppercase()
                val key = if (single && l.size == 1) id else o.optString("sku").ifEmpty { o.optString("url") }.ifEmpty { o.optString("name") }.ifEmpty { "$id#${l.indexOf(o)}" }
                out.add(WatchPick(key, if (l.size > 1 && o.optString("name").isNotBlank()) tidy(o.optString("name")) else name, p, cur, stock(o.optString("availability"))))
            }
        }
        fun walk(v: Any?, deep: Int, up: String = "") {
            if (deep > 8 || out.size > 80) return
            when (v) {
                is JSONArray -> for (i in 0 until minOf(v.length(), 200)) walk(v.opt(i), deep + 1, up)
                is JSONObject -> {
                    val k = kinds(v); val name = tidy(v.optString("name")).ifEmpty { up }
                    if ("ItemList" in k || "BreadcrumbList" in k) return
                    if ("ProductGroup" in k) { walk(v.opt("hasVariant"), deep + 1, name); return }
                    if (k.any { it == "Product" || it == "IndividualProduct" || it == "ProductModel" || it == "SomeProducts" || it == "Vehicle" }) {
                        val had = out.size
                        val full = if (up.isNotEmpty() && !name.contains(up, true) && name != up) "$up, $name" else name
                        offers(full, v.optString("sku").ifEmpty { v.optString("@id") }.ifEmpty { v.optString("url") }.ifEmpty { full }, v.opt("offers"), true)
                        if (v.has("hasVariant") && out.size == had) walk(v.opt("hasVariant"), deep + 1, name)
                        return
                    }
                    for (x in listOf("@graph", "mainEntity", "mainEntityOfPage", "about")) if (v.has(x)) walk(v.opt(x), deep + 1, up)
                }
            }
        }
        var i = 0
        while (true) {
            val a = html.indexOf("<script", i, true); if (a < 0) break
            val b = html.indexOf('>', a); if (b < 0) break
            val e = html.indexOf("</script", b, true); if (e < 0) break
            if (html.substring(a, b).contains("ld+json", true)) try { walk(JSONTokener(html.substring(b + 1, e).trim().removePrefix("<!--").replace(Regex("[\\x00-\\x1F]+"), " ")).nextValue(), 0) } catch (_: Exception) {}
            i = e + 8
        }
        val sure = out.filter { it.price != null || it.stock != null }.distinctBy { listOf(it.key, it.price, it.currency, it.stock) }.distinctBy { it.key }
        if (sure.isNotEmpty()) {
            // One price for everything it comes in is one thing to watch.
            return if (sure.size > 1 && sure.map { it.name to it.price }.distinct().size == 1) listOf(sure.firstOrNull { it.stock == true } ?: sure[0]) else sure
        }
        val meta = HashMap<String, String>()
        val item = HashMap<String, HashSet<String>>()
        for (m in Regex("<(?:meta|link|span|div|data)\\b[^<>]{0,1200}>", RegexOption.IGNORE_CASE).findAll(html)) {
            val t = m.value
            if (!t.contains("price", true) && !t.contains("availability", true) && !t.contains("og:title", true)) continue
            fun a(k: String) = Regex("\\b$k\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')", RegexOption.IGNORE_CASE).find(t)?.let { it.groupValues[1] + it.groupValues[2] }?.let { tidy(it) }
            val v = a("content") ?: a("href") ?: continue
            (a("property") ?: a("name"))?.let { meta.putIfAbsent(it.lowercase(), v) }
            a("itemprop")?.let { item.getOrPut(it) { HashSet() }.add(v) }
        }
        val title = meta["og:title"] ?: ""
        val og = price(meta["product:price:amount"] ?: meta["og:price:amount"] ?: ""); val ogc = (meta["product:price:currency"] ?: meta["og:price:currency"] ?: "").uppercase()
        val ogs = (meta["product:availability"] ?: meta["og:availability"])?.let { stock(it.replace(" ", "")) }
        if (og != null && ogc.length == 3) return listOf(WatchPick("page", title, og, ogc, ogs, 1))
        val p = item["price"]?.singleOrNull()?.let { price(it) }; val c = item["priceCurrency"]?.singleOrNull()?.uppercase()
        if (p != null && c?.length == 3) return listOf(WatchPick("page", title, p, c, item["availability"]?.singleOrNull()?.let { stock(it) }, 1))
        return if (ogs != null) listOf(WatchPick("page", title, null, "", ogs, 1)) else emptyList()
    }

    // ---- feeds

    /** Reads RSS and Atom without looking anything up that the feed points to. */
    fun feed(xml: String): Pair<String, List<Find>> {
        fun inside(s: String, vararg tags: String): String {
            for (t in tags) {
                val a = Regex("<$t(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE).find(s) ?: continue
                if (a.value.endsWith("/>")) continue
                val e = s.indexOf("</$t", a.range.last + 1, true); if (e < 0) continue
                val v = s.substring(a.range.last + 1, e).trim()
                return if (v.startsWith("<![CDATA[")) v.removePrefix("<![CDATA[").substringBeforeLast("]]>") else decode(v)
            }
            return ""
        }
        fun bare(s: String) = tidy(s.replace(Regex("<[^>]*>"), " "))
        val first = Regex("<(item|entry)[\\s>]", RegexOption.IGNORE_CASE).find(xml)
        if (first == null && !xml.contains("<rss", true) && !xml.contains("<feed", true) && !xml.contains("<rdf", true)) throw Trouble(Why.BAD, "There is no news feed at that address")
        val name = bare(inside(xml.substring(0, first?.range?.first ?: xml.length), "title"))
        if (first == null) return name to emptyList()
        val tag = first.groupValues[1]; val out = ArrayList<Find>()
        var i = first.range.first
        while (out.size < 120) {
            val a = xml.indexOf("<$tag", i, true); if (a < 0) break
            val e = xml.indexOf("</$tag>", a, true); if (e < 0) break
            val s = xml.substring(a, e); i = e + 1
            val from = bare(inside(s, "source"))
            val title = bare(inside(s, "title")).let { if (from.isNotEmpty()) it.removeSuffix(" - $from") else it }
            val link = inside(s, "link").trim().ifEmpty { Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(s).map { it.value }.firstOrNull { !it.contains("rel=", true) || it.contains("alternate", true) }?.let { Regex("href\\s*=\\s*[\"']([^\"']+)").find(it)?.groupValues?.get(1)?.let(::decode) } ?: "" }
            if (title.isEmpty()) continue
            val url = if (link.startsWith("http")) Guard.clean(link) else ""
            out.add(Find(inside(s, "guid", "id").trim().ifEmpty { url }.ifEmpty { title }.take(300), title.take(300), url, date(inside(s, "pubDate", "published", "updated", "dc:date").trim()), if (from.isEmpty()) bare(inside(s, "description", "summary", "content")).take(600) else "", from.ifEmpty { name }))
        }
        return name to out
    }

    fun date(s: String): Long {
        if (s.isEmpty()) return 0L
        try { return OffsetDateTime.parse(s).toInstant().toEpochMilli() } catch (_: Exception) {}
        val fix = s.replace(Regex("\\b(?:GMT|UTC|UT|Z)$"), "+0000").replace("EST", "-0500").replace("EDT", "-0400").replace("PST", "-0800").replace("PDT", "-0700").substringAfter(", ")
        for (p in listOf("d MMM yyyy HH:mm:ss Z", "d MMM yyyy HH:mm Z")) try { return ZonedDateTime.parse(fix, DateTimeFormatter.ofPattern(p, Locale.ENGLISH)).toInstant().toEpochMilli() } catch (_: Exception) {}
        return 0L
    }

    /** The feed a page points to, or null. */
    fun isFeed(s: String) = s.take(1500).let { "<rss" in it || "<feed" in it || "<rdf:RDF" in it }
    fun feedOf(html: String, base: String): String? = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(html.take(600_000)).map { it.value }
        .firstOrNull { it.contains("application/rss+xml", true) || it.contains("application/atom+xml", true) }
        ?.let { Regex("href\\s*=\\s*[\"']([^\"']+)", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }?.let { try { java.net.URL(java.net.URL(base), decode(it)).toString() } catch (_: Exception) { null } }
}
