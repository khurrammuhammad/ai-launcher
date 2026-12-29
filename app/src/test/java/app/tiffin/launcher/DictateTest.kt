package app.tiffin.launcher

import org.junit.Assert.*
import org.junit.Test

class DictateTest {
    @Test fun parts() {
        assertEquals("one two", Listener.join("one", "two")); assertEquals("one", Listener.join("one", "")); assertEquals("two", Listener.join("", "two")); assertEquals("one two", Listener.join("one ", " two"))
    }
    @Test fun exactWords() {
        assertEquals("new", Tidy.plain("", "new")); assertEquals("new", Tidy.plain("  ", "new")); assertEquals("Done. new", Tidy.plain("Done. ", "new")); assertEquals("half\nnew", Tidy.plain("half", "new"))
    }
    @Test fun keepsToTheWords() {
        val raw = "um what is the uh capital of France"
        assertEquals("What is the capital of France?", Tidy.check("", raw, " What is the capital of France?\n")); assertEquals("Hi", Tidy.check("", "hi", "<spoken>\nHi\n</spoken>"))
        assertNull(Tidy.check("", raw, "  ")); assertNull(Tidy.check("", raw, "Paris is the capital of France. ".repeat(8)))
        assertNotNull(Tidy.check("A longer text that was there. ".repeat(8), "make it shorter", "A longer text that was there. ".repeat(7)))
    }
    @Test fun whatIsAsked() {
        assertFalse(Tidy.ask("", "hello").contains("<box>")); assertTrue(Tidy.ask("Dear Sam", "hello").startsWith("<box>\nDear Sam\n</box>"))
        assertFalse(Tidy.brief(false, emptyList()).contains("<box>")); assertTrue(Tidy.brief(true, listOf("Xiomara")).let { it.contains("<box>") && it.contains("Xiomara") })
    }
    @Test fun hearers() {
        val l = Models.hearers(listOf("gemini-3.1-pro", "gemini-3.5-flash-lite", "gemini-3.6-flash", "gemini-3.8-flash", "gemini-3.9-flash-preview", "gemini-3.9-flash-tts", "gemini-3-flash-image", "gemini-live-1", "gemini-transcribe-1", "gemma-4", "gemini-flash-latest", "gemini-2.0-flash-001").map { LiveModel(Service.GEMINI, it, it) })
        assertEquals(listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite", "gemini-3.1-pro"), l.map { it.id })
    }
    @Test fun written() {
        assertEquals("Hello", Tidy.heard("", 3, " Hello\n")); assertEquals("", Tidy.heard("", 3, "[nothing said]")); assertNull(Tidy.heard("", 3, "word ".repeat(60))); assertNull(Tidy.heard("", 3, " "))
        val t = Tidy.hearing(false, listOf("Xiomara"), "English (India)", true); assertTrue(t.contains("Xiomara") && t.contains("English (India)") && t.contains("ums")); assertFalse(t.contains("<spoken>"))
        assertFalse(Tidy.hearing(false, emptyList(), "English", false).contains("ums"))
    }
    @Test fun mixed() {
        val a = Tidy.hearing(false, emptyList(), "English (India)", true); val b = Tidy.hearing(false, emptyList(), "English (India)", false, true)
        assertTrue(a.contains("Hinglish") && a.contains("its own script.") && a.contains("Never translate")); assertTrue(b.contains("Write everything in Latin letters") && b.contains("Never translate")); assertFalse(b.contains("on its own"))
        assertTrue(Tidy.brief(false, emptyList()).contains("Hinglish"))
    }
    @Test fun recording() {
        val w = Mic.wav(ByteArray(3200)); assertEquals(3244, w.size); assertEquals("RIFF", String(w, 0, 4)); assertEquals("data", String(w, 36, 4)); assertEquals(16000, java.nio.ByteBuffer.wrap(w).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(24))
        assertEquals(0f, Mic.loud(ByteArray(3200))); assertTrue(Mic.loud(ByteArray(3200) { if (it % 2 == 1) (if (it % 4 == 1) 16 else -16).toByte() else 0 }) > 0.6f)
    }
    @Test fun quickModels() {
        fun pick(s: Service, vararg ids: String) = Models.quick(ids.map { LiveModel(s, it, it) })?.id
        assertEquals("claude-haiku-5-5", pick(Service.CLAUDE, "claude-opus-5-6", "claude-haiku-4-5", "claude-haiku-5-5")); assertEquals("gpt-6.1-luna", pick(Service.OPENAI, "gpt-6.1-sol", "gpt-6.1-luna", "gpt-5-mini"))
        assertEquals("gemini-3-flash", pick(Service.GEMINI, "gemini-3.1-pro", "gemini-3-flash", "gemini-4-flash-preview")); assertNull(pick(Service.GEMINI, "gemini-3.1-pro"))
    }
}
