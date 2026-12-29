package app.tiffin.launcher

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class UsageTest {
    private val rates = Prices.read(JSONObject("""{"data":[
        {"id":"anthropic/claude-opus-5.6","pricing":{"prompt":"0.000004","completion":"0.00002","web_search":"0.01","input_cache_read":"0.0000002","input_cache_write":"0.000005"}},
        {"id":"anthropic/claude-opus-5.6:batch","pricing":{"prompt":"1","completion":"1"}},
        {"id":"openai/gpt-6-astra","pricing":{"prompt":"0.00001","completion":"0.00005","overrides":[{"min_prompt_tokens":272000,"prompt":"0.00002","completion":"0.000075"}]}},
        {"id":"google/gemini-3.1-pro-preview","pricing":{"prompt":"0.000002","completion":"0.000012"}},
        {"id":"~x/auto","pricing":{"prompt":"-1","completion":"-1"}}]}"""))

    @Test fun names() {
        assertEquals(4e-6, Prices.find(rates, Service.CLAUDE, "claude-opus-5-6")!!.input, 0.0); assertNotNull(Prices.find(rates, Service.CLAUDE, "claude-opus-5-6-20261201"))
        assertNotNull(Prices.find(rates, Service.OPENAI, "gpt-6-astra-2026-09-01")); assertNotNull(Prices.find(rates, Service.GEMINI, "gemini-3.1-pro")); assertNotNull(Prices.find(rates, Service.OPENROUTER, "anthropic/claude-opus-5.6"))
        assertNull(Prices.find(rates, Service.OPENAI, "gpt-9")); assertNull(Prices.find(rates, Service.OWN, "claude-opus-5-6")); assertEquals(3, rates.size)
    }
    @Test fun sums() {
        val r = Prices.find(rates, Service.CLAUDE, "claude-opus-5-6")!!
        assertEquals(0.004 + 0.0002 + 0.005 + 0.02 + 0.02, r.cost(Spent(1000, 1000, 1000, 1000, 2)), 1e-12)
        val g = Rate.from(JSONObject(rates.getValue("openai/gpt-6-astra").toJson().toString()))
        assertEquals(1.0, g.cost(Spent(100_000)), 1e-9); assertEquals(6.0, g.cost(Spent(200_000, 100_000)), 1e-9)
    }
    private fun use(s: Service, l: List<Spent>, plan: Boolean = false) = Use.of(5, Pick("${s.id}|claude-opus-5-6", "N"), s, Use.Kind.CHAT, 9, l, false, plan) { Prices.find(rates, s, it) }
    @Test fun answers() {
        use(Service.CLAUDE, listOf(Spent(1000), Spent(1000))).let { assertEquals(0.008, it.paid, 1e-12); assertEquals(Use.Sure.COUNTED, it.sure); assertEquals(2000, it.tokens) }
        use(Service.CLAUDE, listOf(Spent(1000)), true).let { assertEquals(0.0, it.paid, 0.0); assertEquals(0.004, it.spent.cost!!, 1e-12) }
        use(Service.GROK, listOf(Spent(10, cost = 0.02))).let { assertEquals(0.02, it.paid, 0.0); assertEquals(Use.Sure.SAID, it.sure) }
        use(Service.OWN, listOf(Spent(10))).let { assertTrue(it.priced); assertEquals(0.0, it.paid, 0.0) }
        assertFalse(use(Service.CURSOR, emptyList()).priced)
        val u = Use.from(JSONObject(use(Service.CLAUDE, listOf(Spent(1, 2, 3, 4, 5))).toJson().toString())); assertEquals(10, u.tokens); assertEquals(5, u.spent.searches); assertTrue(u.priced)
    }
    private fun at(d: LocalDate, h: Int = 12) = d.atTime(h, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    @Test fun stretches() {
        val t = LocalDate.of(2026, 3, 1)
        Window.of(Span.DAY, 1, t).let { assertEquals("Yesterday", it.title); assertEquals(24, it.starts.size); assertTrue(it.has(at(t.minusDays(1)))); assertFalse(it.has(at(t))); assertEquals(12, it.slot(at(t.minusDays(1)))) }
        Window.of(Span.WEEK, 0, t).let { assertEquals(6, it.slot(at(t, 23))); assertEquals(0, it.slot(at(t.minusDays(6), 0))); assertFalse(it.has(at(t.minusDays(7), 23))) }
        Window.of(Span.MONTH, 1, t).let { assertEquals(28, it.starts.size); assertEquals("February 2026", it.title); assertTrue(it.has(at(LocalDate.of(2026, 2, 28), 23))) }
        Window.of(Span.YEAR, 0, t).let { assertEquals(12, it.starts.size); assertEquals(2, it.slot(at(t))) }
        Window.of(Span.ALL, 0, t, LocalDate.of(2025, 11, 20)).let { assertEquals(5, it.starts.size); assertEquals(4, it.slot(at(t))) }
    }
    @Test fun words() {
        assertEquals(listOf("$0", "<$0.001", "$0.012", "$1,234.50"), listOf(0.0, 0.0004, 0.0121, 1234.5).map { Usage.money(it) }); assertEquals(listOf("999", "1.2K", "340K", "1.2M"), listOf(999L, 1234L, 340_000L, 1_234_567L).map { Usage.count(it) })
        assertEquals(listOf(0.02, 0.06, 1.0, 3.0), listOf(0.013, 0.05, 0.9, 2.1).map { Math.round(UsageChart.nice(it) * 1e6) / 1e6 })
    }
}
