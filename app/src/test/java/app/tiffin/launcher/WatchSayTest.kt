package app.tiffin.launcher

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class WatchSayTest {
    // A Wednesday
    private val here = WatchSay.Here(setOf("AUD", "USD", "EUR", "GBP", "PKR", "INR", "AED", "JPY", "TRY", "ALL", "CAD", "MAD"), "AUD", Place(-37.81, 144.96, "Melbourne, Victoria"), false, LocalDateTime.of(2026, 12, 30, 10, 0), ZoneId.of("Australia/Melbourne"))
    private fun hear(s: String) = WatchSay.hear(s, here)
    private fun w(s: String) = hear(s)?.watch ?: throw AssertionError("not understood: $s")
    private fun one(w: Watch) = w.rule as Rule.Test
    private fun check(t: Rule.Test, f: String, op: Op, a: Double) { assertEquals(f, t.field); assertEquals(op, t.op); assertEquals(a, t.a, 0.001) }

    @Test fun rates() {
        w("Tell me when AUD to PKR exceeds 190.").let { assertEquals(WatchKind.RATE, it.kind); assertEquals("AUD", it.base); assertEquals("PKR", it.quote); check(one(it), "value", Op.OVER, 190.0); assertNull(it.missing()) }
        w("Watch AUD to PKR and tell me when it exceeds 190").let { check(one(it), "value", Op.OVER, 190.0) }
        w("let me know if 1 AUD is worth more than 190 Pakistani rupees").let { assertEquals("PKR", it.quote); assertEquals(1.0, it.amount, 0.0); check(one(it), "value", Op.OVER, 190.0) }
        w("Tell me when 5,000 AED is worth less than 2,000 AUD").let { assertEquals("AED", it.base); assertEquals(5000.0, it.amount, 0.0); check(one(it), "value", Op.UNDER, 2000.0) }
        w("Alert me if the euro drops by 3% against the US dollar").let { assertEquals("EUR", it.base); assertEquals("USD", it.quote); check(one(it), "value", Op.DOWN, 3.0) }
        w("notify me when USD to INR is between 80 and 85").let { val t = one(it); assertEquals(Op.IN, t.op); assertEquals(85.0, t.b, 0.0) }
        w("monitor GBP to AUD").let { assertTrue(it.rule is Rule.Either); assertNull(it.missing()) }
        w("tell me when aud reaches 0.7 usd").let { check(one(it), "value", Op.REACH, 0.7) }
    }

    @Test fun oneQuestion() {
        val h = hear("Watch the dollar.")!!
        assertEquals("Which exchange rate would you like to watch?", h.ask)
        assertTrue(h.choices.size in 2..4 && h.choices.all { it.second.missing() == null })
        assertEquals("USD to AUD", h.choices[0].first)
    }

    @Test fun weather() {
        w("Tell me if rain is expected tomorrow between 3pm and 5pm").let { assertEquals(WatchKind.SKY, it.kind); check(one(it), "rain", Op.LEAST, 50.0); assertEquals("2026-12-31", it.span.day); assertEquals(900, it.span.from); assertEquals(1020, it.span.to); assertEquals("Melbourne, Victoria", it.place) }
        w("let me know if I need an umbrella tomorrow").let { assertEquals("rain", one(it).field); assertEquals("2026-12-31", it.span.day) }
        w("Tell me if Melbourne goes above 35°C this weekend").let { check(one(it), "high", Op.OVER, 35.0); assertEquals("2027-01-02/2027-01-03", it.span.day); assertEquals("Melbourne", it.place); assertEquals(0.0, it.lat, 0.0) }
        w("warn me if there will be frost tonight in Canberra").let { check(one(it), "low", Op.MOST, 2.0); assertEquals("Canberra", it.place); assertEquals(1080, it.span.from) }
        w("alert me when rain is above 70% and temperature is below 18 on Friday").let { val b = it.rule as Rule.Both; check(b.all[0] as Rule.Test, "rain", Op.LEAST, 70.0); check(b.all[1] as Rule.Test, "low", Op.UNDER, 18.0); assertEquals("2027-01-01", it.span.day) }
        w("tell me if it will rain every weekday morning").let { assertEquals("weekdays", it.span.day); assertEquals(360, it.span.from) }
        w("let me know if a thunderstorm is coming").let { assertEquals("storm", one(it).field); assertEquals("", it.span.day) }
    }

    @Test fun air() {
        w("Alert me when Melbourne air quality becomes unhealthy").let { assertEquals(WatchKind.AIR, it.kind); check(one(it), "aqi", Op.LEAST, 151.0); assertEquals("Melbourne", it.place) }
        w("tell me when the air quality in Lahore is above 200").let { check(one(it), "aqi", Op.LEAST, 200.0); assertEquals("Lahore", it.place) }
    }

    @Test fun shops() {
        hear("Watch the Bambu Lab X2D Combo and tell me when the price is below AUD 1,000")!!.let { assertEquals(WatchKind.SHOP, it.watch.kind); check(one(it.watch), "price", Op.UNDER, 1000.0); assertEquals("AUD", it.watch.quote); assertEquals("Bambu Lab X2D Combo", it.watch.name); assertNotNull(it.ask) }
        w("Tell me when https://au.store.bambulab.com/products/a1-mini?utm_source=x&id=57 drops by at least 15%").let { assertEquals("https://au.store.bambulab.com/products/a1-mini?id=57", it.url); check(one(it), "price", Op.DOWN, 15.0) }
        w("notify me when https://www.jbhifi.com.au/products/airpods is back in stock").let { check(one(it), "stock", Op.LEAST, 1.0) }
        w("tell me when https://shop.example.com/p/12 is under $1000 and in stock").let { assertEquals(2, (it.rule as Rule.Both).all.size); assertEquals("AUD", it.quote) }
    }

    @Test fun pagesAndCode() {
        w("Watch this webpage https://example.com/specs until 31 March and then stop").let { assertEquals(WatchKind.PAGE, it.kind); assertTrue(it.until > 0); assertEquals("Wed 31 Mar", WatchWords.ends(it).takeLast(6).let { x -> "Wed $x" }) }
        w("tell me when https://example.com/jobs says \"applications open\"").let { assertEquals(listOf("applications open"), it.words) }
        w("Tell me when there's a new release of https://github.com/LawnchairLauncher/lawnchair").let { assertEquals(WatchKind.CODE, it.kind); assertEquals("LawnchairLauncher/lawnchair", it.repo); assertEquals("", it.url) }
        w("monitor khurrammuhammad/ai-launcher releases including betas").let { assertEquals("khurrammuhammad/ai-launcher", it.repo); assertTrue(it.pre) }
        hear("tell me when there is a new GitHub release of Lawnchair")!!.let { assertEquals("", it.watch.repo); assertEquals("Lawnchair", it.watch.name); assertNotNull(it.ask) }
    }

    @Test fun topics() {
        w("Tell me about new articles mentioning MagicOS 11").let { assertEquals(WatchKind.FEED, it.kind); assertEquals(listOf("MagicOS 11"), it.words); assertTrue(it.url.contains("%22MagicOS%2011%22")) }
        w("Keep an eye on significant developments in foldable phones").let { assertTrue(it.big); assertEquals("Foldable phones", it.name) }
        w("keep me posted on Formula 1 without rumours").let { assertEquals("Formula 1", it.name); assertEquals(listOf("rumours"), it.without); assertEquals(Watch.MORNING, it.tell) }
        w("Monitor https://9to5google.com/feed/ rss about Android launchers").let { assertEquals("https://9to5google.com/feed/", it.url); assertEquals(listOf("Android launchers"), it.words) }
    }

    @Test fun notWatches() {
        for (s in listOf("tell me about Rome", "a countdown to christmas", "groceries: milk, eggs", "remind me when I get home", "track water every day habit please and thank you", "what is the time in Tokyo", "watch", "clocks for London and Tokyo")) assertNull(s, hear(s)?.takeIf { it.sure })
    }

    @Test fun anAiCantLeadAnywhere() {
        val j = JSONObject().put("kind", "shop").put("name", "X").put("url", "https://evil.example/p").put("tests", org.json.JSONArray().put(JSONObject().put("field", "price").put("op", "under").put("a", 10)))
        assertEquals("", WatchSay.read(j.toString(), "watch the X under 10", here)!!.watch.url)
        assertEquals("Add the link", WatchSay.read(j.toString(), "watch the X under 10", here)!!.watch.missing())
        j.put("url", "https://good.example/p"); assertEquals("https://good.example/p", WatchSay.read(j.toString(), "watch https://good.example/p under 10", here)!!.watch.url)
        assertNull(WatchSay.read("{\"kind\":\"run\"}", "x", here)); assertNull(WatchSay.read("nonsense", "x", here))
        assertNull(WatchSay.read(JSONObject().put("kind", "rate").put("base", "AUD").put("quote", "PKR").put("tests", org.json.JSONArray().put(JSONObject().put("field", "exec").put("op", "over").put("a", 1))).toString(), "x", here)!!.watch.rule)
    }
}
