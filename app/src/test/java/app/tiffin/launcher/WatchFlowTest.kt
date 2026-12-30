package app.tiffin.launcher

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** When things are looked at and told, and what goes with a card, a stack and a backup. */
class WatchFlowTest {
    private val z = ZoneId.of("Australia/Melbourne")
    private fun at(s: String) = LocalDateTime.parse(s).atZone(z).toInstant().toEpochMilli()
    private val t = WatchTell.Times(true, 22 * 60, 7 * 60, 8 * 60, 18 * 60 + 30)
    private fun w(tell: Int = Watch.NOW) = Watch(kind = WatchKind.RATE).apply { name = "AUD to PKR"; base = "AUD"; quote = "PKR"; rule = Rule.Test("value", Op.OVER, 190.0); this.tell = tell }

    @Test fun toldAtOnceButNotAtNight() {
        val s = WatchState()
        assertEquals(at("2027-02-01T14:00"), WatchTell.due(w(), s, at("2027-02-01T14:00"), t, z))
        assertEquals(at("2027-02-02T07:00"), WatchTell.due(w(), s, at("2027-02-01T23:10"), t, z))
        assertEquals(at("2027-02-01T07:00"), WatchTell.due(w(), s, at("2027-02-01T03:00"), t, z))
        assertEquals(at("2027-02-01T03:00"), WatchTell.due(w(), s, at("2027-02-01T03:00"), WatchTell.Times(false, 0, 0, 480, 1110), z))
    }
    @Test fun summaries() {
        val s = WatchState()
        assertEquals(at("2027-02-02T08:00"), WatchTell.due(w(Watch.MORNING), s, at("2027-02-01T09:00"), t, z))
        assertEquals(at("2027-02-01T18:30"), WatchTell.due(w(Watch.EVENING), s, at("2027-02-01T09:00"), t, z))
    }
    @Test fun snoozed() {
        val s = WatchState().apply { quietUntil = at("2027-02-02T12:00") }
        assertEquals(at("2027-02-02T12:00"), WatchTell.due(w(), s, at("2027-02-01T12:00"), t, z))
    }
    @Test fun clockChange() {
        // The clocks go back in Melbourne on 4 April 2027. Eight is still eight.
        assertEquals(at("2027-04-04T08:00"), WatchTell.coming(at("2027-04-03T20:00"), 480, z))
    }

    @Test fun rounds() {
        val now = at("2027-02-01T12:00"); val h = 3_600_000L
        fun s(n: Long) = WatchState().apply { next = n }
        assertEquals(Long.MAX_VALUE, WatchRun.soonest(emptyList(), 0, now))
        assertEquals(Long.MAX_VALUE, WatchRun.soonest(listOf(w() to s(Long.MAX_VALUE)), 0, now))
        assertEquals(now + 2 * h, WatchRun.soonest(listOf(w() to s(now + 3 * h), w() to s(now + 2 * h)), 0, now))
        assertEquals("not right after the last one", now + 10 * 60_000, WatchRun.soonest(listOf(w() to s(now - h)), now - 5 * 60_000, now))
        assertEquals("a last round in the future", now + 15 * 60_000, WatchRun.soonest(listOf(w() to s(now)), now + 90 * h, now))
        assertEquals(now + h, WatchRun.soonest(listOf(w().apply { until = now + h } to s(now + 9 * h)), 0, now))
    }

    @Test fun listsSurviveAndBadOnesDont() {
        val a = w(); val b = w().apply { name = "B" }
        val back = Watches.parse(Watches.write(listOf(a, b, a)))
        assertEquals(listOf(a.id, b.id), back.map { it.id })
        assertEquals("AUD", back[0].base)
        assertTrue(Watches.parse("not json").isEmpty()); assertTrue(Watches.parse(null).isEmpty())
        assertEquals(1, Watches.parse("[5, {\"k\":\"nonsense\"}, ${a.toJson()}]").size)
    }
    @Test fun anotherPhoneWaits() {
        val a = w(); val b = w()
        val l = Watches.parse(Watches.arrive(Watches.write(listOf(a, b)), Watches.write(listOf(a))))
        assertFalse("already runs here", l[0].other); assertTrue(l[1].other); assertFalse(l[1].live)
    }
    @Test fun card() {
        val c = CardSpec(CardKind.WATCH).apply { text = "abc"; title = "AUD" }
        val d = CardSpec.from(c.toJson())!!
        assertEquals("abc", d.text); assertNull(d.missing()); assertNotNull(CardSpec(CardKind.WATCH).missing())
    }
    @Test fun stackOrder() {
        val now = System.currentTimeMillis(); val x = w()
        fun s(v: Double, f: WatchState.() -> Unit = {}) = WatchState().apply { at = now; okAt = now; last = mapOf("value" to v); first = last; met = if (v > 190) 1 else 0; f() }
        val new = Stacks.watch(x, s(191.0), 1, now); val near = Stacks.watch(x, s(188.0), 0, now); val far = Stacks.watch(x, s(150.0), 0, now)
        val help = Stacks.watch(x, s(150.0) { why = "LOST" }, 0, now); val off = Stacks.watch(x.copy().apply { paused = true }, s(191.0), 0, now)
        assertTrue(new > near && near > help && help > far && far > off)
        assertTrue("read news has had its turn", Stacks.watch(x, s(191.0), 0, now) < near)
        assertTrue(Stacks.watch(x.copy().apply { important = true }, s(191.0), 1, now) > new)
    }
    @Test fun wantsOne() {
        assertTrue(WatchSay.wants("please tell me when the thing happens")); assertFalse(WatchSay.wants("a list of groceries"))
        val here = WatchSay.Here(setOf("AUD", "USD", "PKR", "EUR"), "AUD", null, false, LocalDateTime.of(LocalDate.of(2027, 2, 1), java.time.LocalTime.NOON), z)
        val h = WatchSay.hear("tell me when 100 aud to pkr", here)!!
        assertEquals(WatchKind.RATE, h.watch.kind); assertEquals(100.0, h.watch.amount, 0.0); assertNull(h.watch.missing())
    }

    /** Reading the list and planning have to stay cheap, however many there are. The limits are far above what was measured. */
    @Test fun manyWatches() {
        for (n in listOf(0, 1, 10, 50, 100)) {
            val now = System.currentTimeMillis(); val json = Watches.write(List(n) { w().apply { name = "Watch $it" } })
            val s = WatchState().apply { at = now; okAt = now; last = mapOf("value" to 180.0); first = last; next = now + 3_600_000 }
            fun round() { val l = Watches.parse(json); assertEquals(n, l.size); WatchRun.soonest(l.map { it to s }, 0, now); for (x in l) { WatchJudge.mood(x, s, 0, now); WatchWords.now(x, s); Stacks.watch(x, s, 0, now) } }
            repeat(20) { round() }
            val t = System.nanoTime(); repeat(20) { round() }; val ms = (System.nanoTime() - t) / 20e6
            println("MANY $n watches: ${"%.2f".format(ms)} ms, ${json.length / 1024} KB")
            assertTrue("$n watches took $ms ms", ms < 150)
        }
    }
}
