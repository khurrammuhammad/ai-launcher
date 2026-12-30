package app.tiffin.launcher

import org.junit.Assert.*
import org.junit.Test

class SlipsTest {
    @Test fun messagesAreLeftOut() {
        val e = IllegalStateException("key sk-abc123 for me@example.com", java.io.IOException("https://example.com/?q=secret\nsecond secret line"))
        val s = Slips.clean(e.stackTraceToString())
        for (x in listOf("sk-abc", "example", "secret", "key")) assertFalse(x, x in s)
        assertTrue(s.startsWith("java.lang.IllegalStateException\nat "))
        assertTrue("Caused by: java.io.IOException" in s)
    }
    @Test fun aMessageThatLooksLikeAnErrorIsCutToo() = assertEquals("android.view.WindowManager\$BadTokenException", Slips.clean("android.view.WindowManager\$BadTokenException: Unable to add window for Sam"))
    @Test fun onlyTheMainThreadIsRead() {
        val t = sequenceOf("Cmd line: x", "\"Signal Catcher\" daemon", "  at a.B.c(B.kt:1)", "", "\"main\" prio=5 tid=1 Runnable", "  | group=\"main\"", "  native: #00 pc 1 libc.so", "  at app.X.y(X.kt:9)", "", "\"other\"", "  at no.No.no(No.kt)")
        assertEquals("main\nnative: #00 pc 1 libc.so\nat app.X.y(X.kt:9)", Slips.mainThread(t))
    }
}
