package app.tiffin.launcher

import org.junit.Assert.*
import org.junit.Test

class WatchReadTest {
    private fun ld(s: String) = "<html><head><script type=\"application/ld+json\">$s</script></head><body></body></html>"
    private fun one(s: String) = WatchRead.products(s).single()

    @Test fun product() {
        one(ld("""{"@context":"https://schema.org","@type":"Product","name":"Pro 3","sku":"8","offers":{"@type":"Offer","price":"318.00","priceCurrency":"AUD","availability":"https://schema.org/InStock"}}""")).let { assertEquals(318.0, it.price!!, 0.0); assertEquals("AUD", it.currency); assertEquals(true, it.stock); assertEquals(2, it.sure) }
        one(ld("""{"@graph":[{"@type":"BreadcrumbList"},{"@type":["Product","Thing"],"name":"X","offers":[{"@type":"Offer","price":10,"priceCurrency":"usd","availability":"OutOfStock"}]}]}""")).let { assertEquals("USD", it.currency); assertEquals(false, it.stock) }
        // The price before the discount is not the price.
        one(ld("""{"@type":"Product","name":"X","offers":{"@type":"Offer","priceSpecification":[{"@type":"UnitPriceSpecification","priceType":"https://schema.org/ListPrice","price":99,"priceCurrency":"EUR"},{"@type":"UnitPriceSpecification","price":79,"priceCurrency":"EUR"}]}}""")).let { assertEquals(79.0, it.price!!, 0.0) }
    }
    @Test fun versions() {
        val l = WatchRead.products(ld("""{"@type":"ProductGroup","name":"A1 mini","hasVariant":[{"@type":"Product","sku":"1","name":"A1 mini Combo","offers":{"@type":"Offer","price":529,"priceCurrency":"AUD"}},{"@type":"Product","sku":"2","name":"A1 mini","offers":{"@type":"Offer","price":319,"priceCurrency":"AUD"}}]}"""))
        assertEquals(listOf("1", "2"), l.map { it.key }); assertEquals(319.0, l[1].price!!, 0.0)
        val w = Watch(kind = WatchKind.SHOP).apply { url = "https://x.example/p"; pick = "2"; rule = Rule.Test("price", Op.UNDER, 300.0) }
        val page = Web.Page("", ld("""{"@type":"ProductGroup","name":"A1","hasVariant":[{"@type":"Product","sku":"1","name":"C","offers":{"price":529,"priceCurrency":"AUD"}}]}"""), "", false)
        assertEquals(Why.LOST, try { ShopSource.read(w, WatchState().apply { at = 1 }, page, 5); null } catch (e: Trouble) { e.why })
    }
    @Test fun noGuessing() {
        assertTrue(WatchRead.products("<body>Was $1,299 now $999 or 4 payments of $249. Delivery $12</body>").isEmpty())
        for (p in listOf("\"\"", "0", "\"0.00\"", "\"free\"", "null", "-5", "\"10 or 20\"")) assertTrue(p, WatchRead.products(ld("""{"@type":"Product","name":"X","offers":{"price":$p,"priceCurrency":"AUD"}}""")).none { it.price != null })
        assertTrue(WatchRead.products(ld("{ broken")).isEmpty())
        assertTrue(WatchRead.products("<meta itemprop=\"price\" content=\"10\"><meta itemprop=\"price\" content=\"12\"><meta itemprop=\"priceCurrency\" content=\"AUD\">").isEmpty())
        // A list of other things to buy is not this product.
        assertTrue(WatchRead.products(ld("""{"@type":"ItemList","itemListElement":[{"@type":"Product","name":"Other","offers":{"price":5,"priceCurrency":"AUD"}}]}""")).isEmpty())
        assertEquals(1, WatchRead.products(ld("""{"@type":"Product","name":"X","offers":{"@type":"AggregateOffer","lowPrice":5,"highPrice":50,"priceCurrency":"AUD"}}""")).single().sure)
    }
    @Test fun openGraph() = one("<meta property=\"og:title\" content=\"Pods\"><meta property=\"og:price:amount\" content=\"318.00\"><meta content='AUD' property='og:price:currency'>").let { assertEquals(318.0, it.price!!, 0.0); assertEquals("Pods", it.name); assertEquals(1, it.sure) }
    @Test fun numbers() {
        for ((s, v) in listOf("1,299.00" to 1299.0, "1.299,00" to 1299.0, "AU$ 529" to 529.0, "12,5" to 12.5, "1 299" to 1299.0, "1,299" to 1299.0, "3.5" to 3.5)) assertEquals(s, v, WatchRead.price(s)!!, 0.0)
        assertNull(WatchRead.price("10 - 20")); assertNull(WatchRead.price(""))
    }

    @Test fun text() {
        val t = WatchRead.text("<html><head><title>The &amp; Title</title><script>var a='<p>no</p>'</script></head><body><nav><a>Menu</a><nav>x</nav></nav><div>Hello&nbsp;&#8217;world<!-- <p>no --></div><h2>Specs</h2><p>Battery <b>5000</b> mAh</p><p>Updated 5 minutes ago</p><p>1,204 views</p><script>x<y</script><style>p{}</style><h2>More</h2><p>1 < 2 is true</p><footer>© 2026</footer></body></html>")
        assertEquals("The & Title", t.title); assertEquals(listOf("Hello ’world", "Specs", "Battery 5000 mAh", "More", "1 < 2 is true"), t.lines)
        assertEquals(listOf("Battery 5000 mAh"), WatchRead.under(t, "specs")); assertNull(WatchRead.under(t, "Price"))
        // Broken pages end too.
        for (s in listOf("<", "<p", "<nav><p>a", "<!--", "<script>", "<p title=\"", "a<b", "</", "<nav>x</nav", "&#xFFFFFFF;&#;&;", "")) WatchRead.text(s)
    }
    @Test fun walls() {
        fun w(s: String) = WatchRead.wall(WatchRead.text(s))
        assertEquals(Why.BLOCKED, w("<head><title>Just a moment...</title></head><p>Checking</p>")); assertEquals(Why.SCRIPT, w("<div id=app></div><script src=a></script>")); assertEquals(Why.LOGIN, w("<p>Welcome back, please sign in to go on with your account today.</p><form><input type=password></form><input type=\"password\">")); assertNull(w("<p>${"Real text. ".repeat(40)}</p>"))
    }

    @Test fun feeds() {
        val (n, l) = WatchRead.feed("""<?xml version="1.0"?><!DOCTYPE x [<!ENTITY a SYSTEM "file:///etc/passwd">]><rss><channel><title>Paper</title><item><title><![CDATA[One & two]]></title><link>https://a.example/1?utm_source=rss</link><guid isPermaLink="false">g1</guid><pubDate>Wed, 30 Dec 2026 07:25:42 GMT</pubDate><description>&lt;p&gt;Text &amp;a;&lt;/p&gt;</description></item><item><title>Two - Verge</title><link>https://a.example/2</link><source url="x">Verge</source></item></channel></rss>""")
        assertEquals("Paper", n); assertEquals("One & two", l[0].title); assertEquals("https://a.example/1", l[0].url); assertEquals("g1", l[0].id); assertEquals(1798615542000L, l[0].at); assertFalse(l[0].text.contains("root")); assertEquals("Two", l[1].title); assertEquals("Verge", l[1].from)
        val (_, a) = WatchRead.feed("""<feed xmlns="http://www.w3.org/2005/Atom"><title>B</title><entry><title type="html">E</title><link rel="self" href="https://a.example/s"/><link rel="alternate" href="https://a.example/e"/><id>urn:1</id><published>2026-12-30T07:25:42Z</published></entry></feed>""")
        assertEquals("https://a.example/e", a[0].url); assertEquals(1798615542000L, a[0].at)
        assertEquals(Why.BAD, try { WatchRead.feed("<html>"); null } catch (e: Trouble) { e.why })
    }

    @Test fun forecast() {
        val z = 1798635600L // 31 Dec 2026, midnight in Melbourne
        val hours = (0 until 48).map { z + it * 3600 }
        fun col(f: (Int) -> Any) = hours.indices.joinToString(",", "[", "]") { f(it).toString() }
        val j = """{"timezone":"Australia/Melbourne","hourly":{"time":${col { hours[it] }},"temperature_2m":${col { it }},"precipitation_probability":${col { if (it == 16) 80 else if (it == 17) 95 else 10 }},"weather_code":${col { 1 }},"wind_gusts_10m":${col { "null" }}}}"""
        val w = Watch(kind = WatchKind.SKY).apply { place = "Melbourne"; rule = Rule.Test("rain", Op.LEAST, 60.0); span = WatchSpan("2026-12-31", 900, 1020) }
        val s = WatchState().apply { texts = mapOf("zone" to "Australia/Melbourne") }
        val r = SkySource.read(w, s, Web.Page("", j, "", false), z * 1000 - 7_200_000)
        // Five o'clock itself is outside.
        assertEquals(80.0, r.values["rain"]!!, 0.0); assertEquals(16.0, r.values["high"]!!, 0.0); assertEquals("2026-12-31", r.texts["day"]); assertNull(r.values["wind"])
        assertTrue(WatchWords.happened(w, r, emptyMap(), emptyMap()).startsWith("80% chance of rain around 4:00"))
        w.span = WatchSpan("2027-01-20"); assertEquals("1", SkySource.read(w, s, Web.Page("", j, "", false), z * 1000).texts["wait"])
        assertTrue(SkySource.address(w, s, z * 1000).contains("forecast_days=16"))
    }

    @Test fun rates() {
        val w = Watch(kind = WatchKind.RATE).apply { base = "AUD"; quote = "PKR"; amount = 2.0 }
        val r = RateSource.read(w, WatchState(), Web.Page("", """{"result":"success","time_last_update_unix":10,"time_next_update_unix":20,"rates":{"USD":1,"AUD":2,"PKR":300}}""", "", false), 5)
        assertEquals(300.0, r.values["value"]!!, 1e-9); assertEquals(10_000L, r.at); assertEquals(20_000L, r.next)
        assertEquals(Why.BAD, try { RateSource.read(w, WatchState(), Web.Page("", "<html>", "", false), 5); null } catch (e: Trouble) { e.why })
    }

    @Test fun releases() {
        val r = CodeSource.read(Watch(kind = WatchKind.CODE).apply { repo = "a/b" }, WatchState(), Web.Page("", """[{"id":5,"tag_name":"v2.0","name":"","draft":false,"prerelease":false,"html_url":"https://evil.example/x","published_at":"2026-12-30T07:25:42Z","body":"## New\n- **Fast** [link](https://x)"},{"id":4,"tag_name":"v1","draft":true}]""", "\"t\"", false), 5)
        assertEquals("v2.0", r.finds.single().title); assertEquals("https://github.com/a/b/releases/tag/v2.0", r.finds[0].url); assertEquals("New\n- Fast link", r.finds[0].text); assertEquals("\"t\"", r.tag)
    }
}
