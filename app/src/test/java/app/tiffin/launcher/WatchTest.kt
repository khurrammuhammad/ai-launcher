package app.tiffin.launcher

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

class WatchTest {
    private val H = 3_600_000L
    private var t = 1_798_600_000_000L
    private fun rate(op: Op = Op.OVER, a: Double = 190.0, once: Boolean = false) = Watch(kind = WatchKind.RATE).apply { base = "AUD"; quote = "PKR"; name = "AUD to PKR"; rule = Rule.Test("value", op, a); this.once = once }
    private fun look(w: Watch, s: WatchState, v: Double): List<WatchNews> { t += H; return WatchJudge.step(w, s, Seen(t, mapOf("value" to v)), t) }
    private fun tells(w: Watch, vararg v: Double): List<Boolean> { val s = WatchState(); return v.map { look(w, s, it).isNotEmpty() } }

    @Test fun onlyCrossingTells() = assertEquals(listOf(false, false, true, false, false, false, true), tells(rate(), 187.0, 189.0, 191.0, 192.0, 191.0, 189.0, 191.0))

    @Test fun hoveringIsQuiet() = assertEquals(listOf(false, true, false, false, false), tells(rate(), 189.0, 190.1, 189.95, 190.1, 189.9))

    @Test fun trueFromTheStartIsNotNews() = assertEquals(listOf(false, false, false, true), tells(rate(), 195.0, 196.0, 188.0, 191.0))

    @Test fun onceIsOver() { val w = rate(once = true); val s = WatchState(); look(w, s, 180.0); assertEquals(1, look(w, s, 191.0).size); assertEquals("met", w.over); assertFalse(w.live) }

    @Test fun ranges() {
        assertEquals(listOf(false, true, false, false, true), tells(rate().apply { rule = Rule.Test("value", Op.IN, 185.0, 190.0) }, 180.0, 186.0, 187.0, 195.0, 189.0))
        assertEquals(listOf(false, true, false, true), tells(rate().apply { rule = Rule.Test("value", Op.OUT, 185.0, 190.0) }, 186.0, 191.0, 188.0, 184.0))
    }

    @Test fun percentCountsAgain() {
        // 100 → 85 is 15% down. After that it counts from 85.
        assertEquals(listOf(false, false, true, false, true), tells(rate(Op.DOWN, 15.0), 100.0, 90.0, 85.0, 80.0, 72.0))
        assertEquals(listOf(false, false, true), tells(rate(Op.REACH, 100.0), 110.0, 104.0, 99.0))
    }

    @Test fun bodySaysWhatHappened() { val w = rate(); val s = WatchState(); look(w, s, 189.0); assertEquals("1 AUD is 191 PKR, was 189", look(w, s, 191.0)[0].body) }

    @Test fun olderAnswersAreIgnored() {
        val w = rate(); val s = WatchState()
        WatchJudge.step(w, s, Seen(1000, mapOf("value" to 189.0)), 1000)
        WatchJudge.step(w, s, Seen(3000, mapOf("value" to 188.0)), 3000)
        assertTrue(WatchJudge.step(w, s, Seen(2000, mapOf("value" to 191.0)), 4000).isEmpty())
        assertEquals(188.0, s.last["value"]!!, 0.0)
    }

    @Test fun failingKeepsWhatWasKnown() {
        val w = rate(); val s = WatchState(); look(w, s, 189.0)
        WatchJudge.fail(w, s, Trouble(Why.SERVER), t); val a = s.next; assertEquals(189.0, s.last["value"]!!, 0.0); assertEquals(1, s.fails)
        WatchJudge.fail(w, s, Trouble(Why.SERVER), t); assertTrue(s.next > a)
        repeat(12) { WatchJudge.fail(w, s, Trouble(Why.SERVER), t) }; assertTrue(s.next <= t + 24 * H)
        WatchJudge.fail(w, s, Trouble(Why.LIMIT, retry = 40 * H), t); assertEquals(t + 24 * H, s.next)
        assertEquals(WatchJudge.Mood.HELP, WatchJudge.mood(w, s, 0, t))
        look(w, s, 189.5); assertEquals(0, s.fails); assertEquals("", s.trouble)
    }

    // ---- prices

    private fun shop(r: Rule) = Watch(kind = WatchKind.SHOP).apply { name = "Printer"; url = "https://shop.example/p/1"; quote = "AUD"; rule = r }
    private fun price(w: Watch, s: WatchState, p: Double?, stock: Boolean? = null): List<WatchNews> { t += H; return WatchJudge.step(w, s, Seen(t, listOfNotNull(p?.let { "price" to it }, stock?.let { "stock" to if (it) 1.0 else 0.0 }).toMap()), t) }

    @Test fun aStrangePriceIsLookedAtTwice() {
        val w = shop(Rule.Test("price", Op.UNDER, 1000.0)); val s = WatchState()
        price(w, s, 1299.0); assertTrue(price(w, s, 12.99).isEmpty()); assertEquals(1299.0, s.last["price"]!!, 0.0); assertTrue(WatchJudge.next(w, s, null, t) <= t + H)
        assertTrue(price(w, s, 1299.0).isEmpty()); assertEquals(1, price(w, s, 950.0).size)
        assertTrue(price(w, s, 200.0).isEmpty()); price(w, s, 200.0); assertEquals(200.0, s.last["price"]!!, 0.0)
    }

    @Test fun priceAndStock() {
        val w = shop(Rule.Both(listOf(Rule.Test("price", Op.UNDER, 1000.0), Rule.Test("stock", Op.LEAST, 1.0)))); val s = WatchState()
        price(w, s, 1200.0, false); assertTrue(price(w, s, 900.0, false).isEmpty())
        // Without a price nothing can be said about it.
        assertTrue(price(w, s, null, true).isEmpty()); assertEquals(1, price(w, s, 900.0, true).size)
        assertEquals("Now A$900 · In stock", WatchWords.happened(w, Seen(t, mapOf("price" to 900.0, "stock" to 1.0)), mapOf("price" to 900.0), emptyMap()))
    }

    @Test fun anyChange() { val w = shop(Rule.Test("price", Op.CHANGE)); val s = WatchState(); assertTrue(price(w, s, 10.0).isEmpty()); assertTrue(price(w, s, 10.0).isEmpty()); assertEquals("Now A$9, was 10", price(w, s, 9.0)[0].body) }

    // ---- stories and versions

    private fun f(id: String, title: String, from: String = "", at: Long = 0, text: String = "") = Find(id, title, "https://x.example/$id", at, text, from)
    @Test fun oldStoriesAreNotNews() {
        val w = Watch(kind = WatchKind.FEED).apply { words = listOf("MagicOS 11"); without = listOf("rumour"); made = t }; val s = WatchState()
        assertTrue(WatchJudge.step(w, s, Seen(t, finds = listOf(f("1", "MagicOS 11 is here"))), t).isEmpty())
        val n = WatchJudge.step(w, s, Seen(t + 1, finds = listOf(f("2", "MagicOS 11 is here!"), f("3", "When will MagicOS 11 arrive", at = t + 1), f("4", "Something else"), f("5", "MagicOS 11 rumour"), f("6", "MagicOS 110 out"), f("1", "MagicOS 11 is here"))), t + 1)
        assertEquals(listOf("When will MagicOS 11 arrive"), n.map { it.title }.filter { "110" !in it })
        assertTrue(WatchJudge.step(w, s, Seen(t + 2, finds = listOf(f("3", "When will MagicOS 11 arrive", at = t + 1))), t + 2).isEmpty())
    }

    @Test fun releases() {
        val w = Watch(kind = WatchKind.CODE).apply { repo = "a/b"; made = t }; val s = WatchState()
        WatchJudge.step(w, s, Seen(t, finds = listOf(f("1", "v1"))), t)
        assertTrue(WatchJudge.step(w, s, Seen(t + 1, finds = listOf(f("2", "v2 beta", "pre", t + 1), f("1", "v1"))), t + 1).isEmpty())
        assertEquals("v2", WatchJudge.step(w, s, Seen(t + 2, finds = listOf(f("3", "v2", "", t + 2), f("2", "v2 beta", "pre"), f("1", "v1"))), t + 2)[0].title)
        assertEquals("v2", s.texts["title"]); assertEquals("v1", s.texts["was"])
    }

    @Test fun bigNewsNeedsSeveralPapers() {
        val w = Watch(kind = WatchKind.FEED).apply { name = "Foldable phones"; big = true; made = t }; val s = WatchState()
        WatchJudge.step(w, s, Seen(t, finds = listOf(f("0", "Quiet day"))), t)
        val a = f("1", "Honor unveils thinnest foldable phone with huge battery", "A"); val b = f("2", "Honor's thinnest foldable has a huge battery", "B"); val c = f("3", "Thinnest foldable from Honor packs huge battery", "C")
        assertTrue(WatchJudge.step(w, s, Seen(t + 1, finds = listOf(a, b)), t + 1).isEmpty())
        val n = WatchJudge.step(w, s, Seen(t + 2, finds = listOf(a, b, c, f("4", "Samsung cuts prices", "D"))), t + 2); assertEquals(1, n.size); assertTrue(n[0].body.startsWith("3 papers"))
        assertTrue(WatchJudge.step(w, s, Seen(t + 3, finds = listOf(a, b, c, f("5", "Honor thinnest foldable huge battery hands on", "E"))), t + 3).isEmpty())
    }

    // ---- pages

    private fun page(w: Watch, s: WatchState, vararg l: String): List<WatchNews> { t += H; return WatchJudge.step(w, s, Seen(t, lines = l.toList()), t) }
    @Test fun pages() {
        val w = Watch(kind = WatchKind.PAGE).apply { url = "https://x.example"; name = "Specs" }; val s = WatchState()
        assertTrue(page(w, s, "Battery 5000 mAh", "Price soon").isEmpty()); assertTrue(page(w, s, "Price soon", "Battery 5000 mAh").isEmpty())
        page(w, s, "Battery 6000 mAh", "Price soon").let { assertEquals(1, it.size); assertTrue(it[0].body.contains("New: Battery 6000 mAh")); assertTrue(it[0].body.contains("Before: Battery 5000 mAh")) }
        // A line that is different every time isn't news.
        val v = Watch(kind = WatchKind.PAGE).apply { url = "https://x.example" }; val r = WatchState()
        assertEquals(listOf(0, 1, 1, 0, 0), listOf(1, 2, 3, 4, 5).map { page(v, r, "Text", "Visitor number $it").size })
        val p = Watch(kind = WatchKind.PAGE).apply { words = listOf("applications open") }; val q = WatchState()
        assertEquals(listOf(0, 1, 0, 0, 1), listOf("Closed", "Applications Open now", "Applications open now", "Closed", "applications open").map { page(p, q, it).size })
    }

    // ---- weather

    private val mel = ZoneId.of("Australia/Melbourne")
    @Test fun stretches() {
        val n = ZonedDateTime.of(2026, 12, 30, 16, 0, 0, 0, mel)
        assertNull(WatchSpan("2026-12-30", 540, 900).next(n)); assertNotNull(WatchSpan("2026-12-30", 900, 1020).next(n))
        assertEquals(LocalDate.of(2026, 12, 31), WatchSpan("daily", 540, 900).next(n)!!.first.toLocalDate())
        assertEquals(LocalDate.of(2027, 1, 2), WatchSpan("weekends").next(n)!!.first.toLocalDate())
        WatchSpan("2026-12-30", 1080, 360).next(n)!!.let { assertEquals(LocalDate.of(2026, 12, 31), it.second.toLocalDate()); assertEquals(6, it.second.hour) }
        // The clocks change in this night, and three in the afternoon is still three.
        assertEquals(15, WatchSpan("2027-04-04", 900, 1020).next(n)!!.first.hour)
        assertFalse(WatchSpan("nonsense").ok()); assertTrue(WatchSpan("2027-01-02/2027-01-03").ok())
    }

    @Test fun weatherTellsOncePerDay() {
        val w = Watch(kind = WatchKind.SKY).apply { place = "M"; rule = Rule.Test("rain", Op.LEAST, 60.0); span = WatchSpan("daily") }; val s = WatchState()
        fun r(day: String, v: Double): Int { t += H; return WatchJudge.step(w, s, Seen(t, mapOf("rain" to v), mapOf("day" to day)), t).size }
        assertEquals(listOf(0, 1, 0, 0, 0), listOf(r("a", 20.0), r("a", 70.0), r("a", 80.0), r("a", 10.0), r("a", 90.0)))
        assertEquals(1, r("b", 65.0)); assertEquals(0, r("b", 65.0)); assertEquals(0, r("c", 5.0)); assertEquals(1, r("c", 61.0))
    }

    @Test fun ends() {
        val w = Watch(kind = WatchKind.SKY).apply { span = WatchSpan("2026-12-30", 900, 1020) }; val s = WatchState().apply { texts = mapOf("zone" to "Australia/Melbourne") }
        fun at(h: Int) = ZonedDateTime.of(2026, 12, 30, h, 0, 0, 0, mel).toInstant().toEpochMilli()
        assertFalse(WatchJudge.past(w, s, at(16))); assertTrue(WatchJudge.past(w, s, at(17)))
        assertTrue(WatchJudge.past(rate().apply { until = 5 }, s, 5)); assertFalse(WatchJudge.past(rate(), s, 5))
    }

    // ---- when to look

    @Test fun times() {
        val z = TimeZone.getTimeZone("UTC"); val noon = Instant.parse("2026-12-30T12:00:00Z").toEpochMilli()
        val r = rate(); assertEquals(noon + 9 * H + 300_000, WatchJudge.next(r, WatchState(), Seen(noon, next = noon + 9 * H), noon, z))
        assertEquals(Long.MAX_VALUE, WatchJudge.next(r.apply { pace = Watch.BY_HAND }, WatchState(), null, noon, z))
        // A shop is left alone at night.
        assertEquals(Instant.parse("2026-12-31T06:00:00Z").toEpochMilli(), WatchJudge.next(shop(Rule.Test("price", Op.CHANGE)), WatchState(), null, noon + 8 * H, z))
        for (k in WatchKind.entries) assertTrue(k.least >= 60)
    }

    // ---- keeping it

    @Test fun definitionsSurvive() {
        val w = rate().apply { until = 77; words = listOf("a"); important = true; rule = Rule.Both(listOf(Rule.Test("value", Op.IN, 1.0, 2.0), Rule.Either(listOf(Rule.Test("value", Op.UP, 3.0))))) }
        val b = w.copy(); assertEquals(w.toJson().toString(), b.toJson().toString()); assertEquals(w.id, b.id)
        assertNull(Watch.from(org.json.JSONObject("{\"k\":\"shell\",\"id\":\"1\"}"))); assertNull(Rule.from(org.json.JSONObject("{\"f\":\"value\",\"o\":\"run\"}")))
        var deep: Rule = Rule.Test("value", Op.UP, 1.0); repeat(5) { deep = Rule.Both(listOf(deep)) }; assertNull(Rule.from(deep.toJson()))
        assertNotNull(rate().apply { rule = Rule.Test("price", Op.OVER, 1.0) }.missing())
        assertNotNull(Watch(kind = WatchKind.PAGE).apply { url = "https://192.168.1.1/x" }.missing())
        val s = WatchState(); look(rate(), s, 3.0); s.noise = listOf("x"); s.tag = "\"e\""; assertEquals(s.toJson(), WatchState.from(s.toJson()).toJson()); assertEquals(-1, WatchState.from("broken").met)
    }

    @Test fun words() {
        assertEquals("1 AUD is above 190 PKR", WatchWords.goal(rate()))
        assertEquals("the price is below A$1,000 and it is in stock", WatchWords.goal(shop(Rule.Both(listOf(Rule.Test("price", Op.UNDER, 1000.0), Rule.Test("stock", Op.LEAST, 1.0))))))
        assertEquals("1 AUD moves by 2%", WatchWords.goal(rate().apply { rule = Rule.Either(listOf(Rule.Test("value", Op.UP, 2.0), Rule.Test("value", Op.DOWN, 2.0))) }))
        assertEquals("in about 3 hours", WatchWords.ahead(3 * H, 0)); assertEquals("5 min ago", WatchWords.ago(0, 300_000))
    }
}
