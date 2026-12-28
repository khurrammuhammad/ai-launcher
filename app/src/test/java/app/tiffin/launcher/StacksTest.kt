package app.tiffin.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** Putting widgets and cards together, taking them apart, and choosing the one on top. */
class StacksTest {
    private var last = 100L
    private fun thing(id: Long, type: String = "card", w: Int = 3, h: Int = 2) = Item(id, type, "home", 1, 4).apply { page = 2; spanX = w; spanY = h; widgetId = if (type == "widget") id.toInt() * 10 else -1 }
    private fun put(l: MutableList<Item>, at: Item, new: Item) = Stacks.put(l, at, new) { ++last }

    @Test fun `two things become one stack in the first one's place`() {
        val a = thing(1); val b = thing(2, "widget", 6, 3).apply { col = 0; row = 0; page = 0 }; val l = arrayListOf(thing(9), a, b)
        val s = put(l, a, b)
        assertEquals(2, l.size); assertSame(s, l[1])
        assertEquals("stack", s.type); assertEquals(listOf(1L, 2L), s.kids.map { it.id })
        assertEquals(listOf(1, 4, 2, 3, 2), listOf(s.col, s.row, s.page, s.spanX, s.spanY))
        assertEquals("its own size is kept for later", 6, b.spanX)
    }

    @Test fun `a stack dropped on a stack brings everything along`() {
        val l = arrayListOf(thing(1), thing(2), thing(3), thing(4))
        val s = put(l, l[0], l[1]); val t = put(l, l[1], l[2])
        assertSame(s, put(l, s, t))
        assertEquals(1, l.size); assertEquals(listOf(1L, 2L, 3L, 4L), s.kids.map { it.id })
    }

    @Test fun `the last one left stands alone in the same place`() {
        val l = arrayListOf(thing(1), thing(2, "widget").apply { col = 5 })
        val s = put(l, l[0], l[1]).apply { row = 7; spanX = 6 }
        Stacks.drop(l, s, s.kids[0])
        assertEquals(2L, l.single().id); assertEquals(listOf(1, 7, 2, 6), l[0].let { listOf(it.col, it.row, it.page, it.spanX) })
    }

    @Test fun `there is a limit`() {
        val s = Item(1, "stack", "home", 0, 0).apply { repeat(7) { kids.add(thing(it + 2L)) } }
        assertTrue(Stacks.roomFor(s, thing(50)))
        assertFalse(Stacks.roomFor(s, Item(2, "stack", "home", 0, 0).apply { kids.add(thing(60)); kids.add(thing(61)) }))
    }

    @Test fun `a stack is saved with all that is in it`() {
        val s = Item(1, "stack", "home", 2, 3).apply { smart = false; kids.add(thing(5, "widget").apply { pkg = "a.b" }); kids.add(thing(6).apply { data = CardSpec(CardKind.NOTE).apply { text = "say \"hi\"" }.toJson() }) }
        val r = Item.from(org.json.JSONObject(s.toJson().toString()))
        assertFalse(r.smart); assertEquals(listOf(50, -1), r.kids.map { it.widgetId }); assertEquals("a.b", r.kids[0].pkg)
        assertEquals("say \"hi\"", CardSpec.from(r.kids[1].data)!!.text)
        assertFalse("other things look the same as before", thing(3).toJson().has("kids"))
    }

    private val day = LocalDate.of(2026, 12, 29)
    private fun say(c: CardSpec, hour: Int, rain: Boolean = false) = Stacks.moment(c, day.atTime(hour, 0), rain)

    @Test fun `each card has its moment`() {
        val today = CardSpec(CardKind.TODAY)
        assertTrue(say(today, 7) > say(today, 15))
        assertTrue(say(CardSpec(CardKind.WEATHER), 15, true) > say(CardSpec(CardKind.WEATHER), 15))
        val trip = CardSpec(CardKind.COUNTDOWN).apply { date = "2026-12-29T16:30" }
        assertTrue(say(trip, 15) > say(trip, 9)); assertEquals(0f, say(CardSpec(CardKind.COUNTDOWN).apply { date = "2027-03-14" }, 9))
        val habit = CardSpec(CardKind.HABIT)
        assertTrue(say(habit, 20) > say(habit, 10)); habit.days = habit.days + day.toEpochDay(); assertTrue(say(habit, 20) < 0)
    }

    @Test fun `habits decide when nothing else does, and small ones don't`() {
        assertEquals(2L, Stacks.best(listOf(Triple(1L, 0f, 0), Triple(2L, 0f, 4)), 1))
        assertEquals(1L, Stacks.best(listOf(Triple(1L, 0f, 0), Triple(2L, 0f, 0)), 1))
        assertEquals(1L, Stacks.best(listOf(Triple(1L, 0f, 3), Triple(2L, 0.4f, 3)), 1))
        assertEquals("a countdown that is due wins", 3L, Stacks.best(listOf(Triple(1L, 0f, 20), Triple(3L, 6f, 0)), 1))
    }
}
