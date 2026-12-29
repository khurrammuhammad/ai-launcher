package app.tiffin.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/** What AI Launcher makes of the things people type. */
class WordsTest {
    private val now = LocalDateTime.of(2026, 12, 28, 10, 0)   // a Monday
    private val here = ZonedDateTime.of(now, ZoneId.of("Australia/Sydney"))

    /** The sentences here never get as far as reading anything from the phone. */
    @Suppress("DiscouragedPrivateApi")
    private fun <T> bare(c: Class<T>): T = Class.forName("sun.misc.Unsafe").let { u ->
        val f = u.getDeclaredField("theUnsafe").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (u.getMethod("allocateInstance", Class::class.java).invoke(f.get(null), c) as T)
    }
    private val store by lazy { bare(Store::class.java) }
    private val model by lazy { bare(ShelfModel::class.java) }
    private fun card(s: String): CardSpec? = (Describe.local(store, model, s)?.steps?.single() as? Step.Card)?.spec

    @Before fun language() = Locale.setDefault(Locale.UK)

    @Test fun countdowns() {
        card("countdown to my trip on 14 March")!!.let { assertEquals(CardKind.COUNTDOWN, it.kind); assertTrue(it.title, it.title.equals("trip", true)); assertTrue(it.date, it.date.endsWith("-03-14")) }
        assertEquals(CardKind.COUNTDOWN, card("Add a countdown to Christmas")!!.kind)
        assertEquals(CardKind.COUNTDOWN, card("how many days until new year")?.kind)
    }

    @Test fun lists() {
        card("shopping list: milk, eggs and bread")!!.let { assertEquals("Shopping list", it.title); assertEquals(listOf("Milk", "Eggs", "Bread"), it.items.map { i -> i.first }) }
        card("groceries: milk, eggs, bread")!!.let { assertEquals("Groceries", it.title); assertEquals(3, it.items.size) }
        card("Trip\n- passport\n- charger\n- socks")!!.let { assertEquals("Trip", it.title); assertEquals(3, it.items.size) }
    }

    @Test fun otherCards() {
        assertEquals("call the plumber", card("note: call the plumber")!!.text)
        assertEquals(listOf("London", "Tokyo"), card("time in London and Tokyo")!!.zones.map { it.first })
        assertEquals("Reading", card("track reading every day")!!.title)
        assertEquals("year", card("year progress")!!.from)
        assertEquals(CardKind.WEATHER, card("weather")!!.kind)
        assertEquals(CardKind.TODAY, card("my day at a glance")!!.kind)
        assertEquals(CardKind.PROMPT, card("button that asks for a dinner idea")!!.kind)
    }

    @Test fun settings() {
        fun set(s: String) = Options.match(s)?.let { it.first.key to it.second }
        assertEquals("search" to "4", set("hide the search bar"))
        assertEquals("locked" to "on", set("lock the layout"))
        assertEquals("locked" to "off", set("unlock the layout"))
        assertEquals("themed" to "off", set("turn off themed icons"))
        assertEquals("columns" to "6", set("6 columns"))
        assertNull(set("camera"))
    }

    @Test fun ordinarySearchesMakeNothing() {
        for (s in listOf("cam", "camera", "whatsapp", "clock", "settings", "john smith", "maps", "calculator", "play store", "photos", "list", "note", "news", "tiktok"))
            assertNull(s, Describe.local(store, model, s))
    }

    @Test fun refine() {
        val l = CardSpec(CardKind.LIST).apply { items = listOf("Milk" to true) }
        assertEquals(listOf("Milk", "Eggs"), Describe.refine(l, "add eggs")!!.items.map { it.first })
        assertEquals(0, Describe.refine(l, "remove milk")!!.items.size)
        assertEquals("Green", CARD_COLOURS[Describe.refine(l, "make it green")!!.colour].second)
        assertEquals("Shops", Describe.refine(l, "call it Shops")!!.title)
        assertNull(Describe.refine(l, "sort it by aisle please"))
    }

    @Test fun dates() {
        fun d(s: String) = Say.date(s, now)?.text()
        assertEquals("2026-12-29", d("tomorrow")); assertEquals("2027-03-14", d("14 march")); assertEquals("2027-03-14", d("March 14th"))
        assertEquals("2027-01-01", d("on friday")); assertEquals("2026-12-29T15:30", d("tomorrow at 3:30pm")); assertEquals("2028-02-05", d("5 feb 2028"))
        assertNull(d("31 february")); assertNull(d("some words"))
    }

    @Test fun commands() {
        assertEquals(600, (Say.command("10 minute timer", true, now) as Say.Command.Timer).seconds)
        assertEquals(5400, (Say.command("timer 1 h 30 min", true, now) as Say.Command.Timer).seconds)
        assertEquals(LocalTime.of(6, 30), (Say.command("wake me at 6:30am", true, now) as Say.Command.Alarm).at)
        assertEquals(LocalTime.of(7, 0), (Say.command("alarm 7", true, now) as Say.Command.Alarm).at)
        (Say.command("meeting with Sam tomorrow at 3pm", true, now) as Say.Command.Event).let { assertEquals(LocalDateTime.of(2026, 12, 29, 15, 0), it.at); assertEquals("Sam", it.label) }
        for (s in listOf("torchlight radio", "calendar", "alarm", "timer", "camera")) assertNull(s, Say.command(s, true, now))
    }

    @Test fun answers() {
        assertEquals("8.0467 km", Say.convert("5 miles in km")!!.title)
        assertEquals("22.222°C", Say.convert("72 f to c")!!.title)
        assertEquals("32°F", Say.convert("0 c in f")!!.title)
        assertNull(Say.convert("5 miles in kg"))
        assertEquals("08:00", Say.timeIn("time in tokyo", true, here)!!.title)
        assertEquals("04:00", Say.timeIn("3pm in London", true, here)!!.title)
        assertEquals("4 days", Say.dayMaths("days until 1 january", now)!!.title)
        assertEquals("28 Mar 2027", Say.dayMaths("90 days from today", now)!!.title)
        assertEquals("Wednesday", Say.dayMaths("what day is 3 march", now)!!.title)
    }

    @Test fun cardsSurviveSaving() {
        val c = CardSpec(CardKind.COUNTDOWN).apply { title = "Birthday"; date = "2020-05-01"; yearly = true; colour = 3 }
        assertEquals(c.toJson(), c.copy().toJson())
        assertEquals(LocalDate.of(2027, 5, 1), Dates.next(c, now.toLocalDate())!!.toLocalDate())
        assertNull(CardSpec.from("{\"k\":\"script\"}")); assertNull(CardSpec.from("not a card")); assertNotNull(CardSpec.from("{\"k\":\"clocks\",\"z\":[[\"X\",\"No/Where\"]]}"))
    }

    private fun stack(s: String) = Describe.local(store, model, s)?.takeIf { it.stacked }?.steps?.map { (it as Step.Card).spec.kind }

    @Test fun stacks() {
        assertEquals(listOf(CardKind.WEATHER, CardKind.TODAY), stack("a stack with weather and today"))
        assertEquals(listOf(CardKind.CLOCKS, CardKind.WEATHER, CardKind.PROGRESS), stack("make me a smart stack of clocks for London and Tokyo, weather and year progress"))
        assertNull(stack("stack of weather"))
        assertNull(stack("stack of weather and nonsense words"))
    }
}
