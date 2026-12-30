package app.tiffin.launcher

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class AskPlaceTest {
    @After fun clean() { AskPlace.forgetAll(); AskPlace.put(null, Draft()) }

    private fun step(leaving: Boolean = false, keyboard: Boolean = false, overlay: Boolean = false, editing: Boolean = false, loading: Boolean = false, parent: Boolean = false, chat: Boolean = false) =
        BackStep.of(leaving, keyboard, overlay, editing, loading, parent, chat)

    @Test fun oneBackOneStep() {
        assertEquals(BackStep.LEAVE, step())
        assertEquals(BackStep.START, step(chat = true))
        assertEquals(BackStep.PARENT, step(chat = true, parent = true))
        assertEquals(BackStep.LOADING, step(loading = true, chat = true))
        assertEquals(BackStep.EDIT, step(editing = true, chat = true, parent = true))
        assertEquals(BackStep.OVERLAY, step(overlay = true, editing = true, loading = true, chat = true))
        assertEquals(BackStep.KEYBOARD, step(keyboard = true, overlay = true, chat = true))
        assertEquals(BackStep.WAIT, step(leaving = true, keyboard = true, overlay = true, chat = true))
    }

    /** From every state, Back ends outside, and only the last step leaves the page. */
    @Test fun backAlwaysEnds() {
        for (n in 0 until 64) {
            var k = n and 1 > 0; var o = n and 2 > 0; var e = n and 4 > 0; var l = n and 8 > 0; var p = n and 16 > 0; var c = n and 32 > 0
            var left = 0
            for (i in 0..8) when (step(false, k, o, e, l, p, c)) {
                BackStep.KEYBOARD -> k = false
                BackStep.OVERLAY -> { o = false; l = false }
                BackStep.EDIT -> e = false
                BackStep.LOADING -> l = false
                BackStep.PARENT -> p = false
                BackStep.START -> { c = false; p = false }
                BackStep.LEAVE -> { left = i; assertFalse(k || o || e || l || c); break }
                BackStep.WAIT -> fail()
            }
            assertTrue(left <= 6)
        }
    }

    private fun pull() = UpPull(10f, 100f, 40f, 800f)
    @Test fun pullsUp() {
        pull().run { down(50f, 500f); assertFalse(move(50f, 495f)); assertTrue(move(52f, 480f)); assertTrue(move(60f, 390f)); assertTrue(far); assertTrue(up(0f)); assertFalse(pulling) }
        pull().run { down(50f, 500f); move(50f, 450f); assertFalse("too short", up(-100f)) }
        pull().run { down(50f, 500f); move(50f, 450f); assertTrue("a flick", up(-900f)) }
        pull().run { down(50f, 500f); move(50f, 480f); assertFalse("a twitch", up(-900f)) }
    }
    @Test fun leavesOtherSwipesAlone() {
        pull().run { down(50f, 500f); assertFalse("diagonal", move(65f, 480f)); assertFalse("decided once", move(65f, 300f)); assertFalse(up(-900f)) }
        pull().run { down(50f, 500f); assertFalse("down", move(50f, 520f)); assertFalse(move(50f, 300f)); assertFalse(up(0f)) }
        pull().run { down(50f, 500f); move(50f, 380f); move(50f, 470f); assertFalse("a change of mind", up(0f)) }
        pull().run { down(50f, 500f); move(50f, 380f); assertFalse("thrown back down", up(900f)) }
        pull().run { down(50f, 500f); move(50f, 380f); drop(); assertFalse(move(50f, 300f)); assertFalse(up(-900f)) }
    }

    @Test fun draftsStayWithTheirChat() {
        val a = Talk("a"); val b = Talk("b")
        AskPlace.draft(null).text = "start"; AskPlace.draft(a).text = "to a"
        assertEquals("", AskPlace.draft(b).text); assertEquals("to a", AskPlace.draft(Talk("a")).text); assertEquals("start", AskPlace.draft(null).text)
        assertTrue(AskPlace.draft(b).empty); assertFalse(AskPlace.draft(a).empty)
        assertFalse("a file on its way counts", Draft().apply { opening = 1 }.empty)
        val d = Doc(Piece.Kind.TEXT, "n", "f"); val from = arrayListOf(d); val e = Draft("x", from); e.docs.clear(); assertEquals("the question keeps its files", 1, from.size)
    }
    @Test fun deletedChatsAreForgotten() {
        val a = Talk("a"); val b = Talk("b")
        AskPlace.talk = b; AskPlace.last = a; AskPlace.trail.add(a); AskPlace.draft(null).text = "start"; AskPlace.draft(a).text = "x"
        AskPlace.forget(a); assertNull(AskPlace.last); assertTrue(AskPlace.trail.isEmpty()); assertSame(b, AskPlace.talk)
        AskPlace.forgetAll(); assertNull(AskPlace.talk); assertEquals("", AskPlace.draft(a).text); assertEquals("start", AskPlace.draft(null).text)
    }
    @Test fun theLastChatStaysOnThisPhone() { assertFalse(Backup.keeps("aiLast")) }
}
