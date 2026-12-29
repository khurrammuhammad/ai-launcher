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
    @Test fun quickModels() {
        fun pick(s: Service, vararg ids: String) = Models.quick(ids.map { LiveModel(s, it, it) })?.id
        assertEquals("claude-haiku-5-5", pick(Service.CLAUDE, "claude-opus-5-6", "claude-haiku-4-5", "claude-haiku-5-5")); assertEquals("gpt-6.1-luna", pick(Service.OPENAI, "gpt-6.1-sol", "gpt-6.1-luna", "gpt-5-mini"))
        assertEquals("gemini-3-flash", pick(Service.GEMINI, "gemini-3.1-pro", "gemini-3-flash", "gemini-4-flash-preview")); assertNull(pick(Service.GEMINI, "gemini-3.1-pro"))
    }
}
