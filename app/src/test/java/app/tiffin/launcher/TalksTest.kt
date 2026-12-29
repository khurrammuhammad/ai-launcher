package app.tiffin.launcher

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TalksTest {
    private val a = Pick("claude|a", "A"); private val b = Pick("openai|b", "B")
    private fun turn(q: String, vararg s: Pair<Pick, String>) = Turn(q).also { t -> s.forEach { (p, x) -> t.answers.add(Answer(p).apply { text = x }) } }
    private fun Talk.said(i: Int, p: Pick) = heard(i, p) { emptyList() }.map { (if (it.mine) "U:" else "M:") + it.text }

    @Test fun eachModelHearsItself() {
        val t = Talk("x").apply { turns.add(turn("one", a to "from a", b to "from b")); turns.add(Turn("two")) }
        assertEquals(listOf("U:one", "M:from a", "U:two"), t.said(1, a)); assertEquals(listOf("U:one", "M:from b", "U:two"), t.said(1, b))
        assertEquals("M:from a", t.said(1, Pick("gemini|c", "C"))[1])
    }
    @Test fun aChosenAnswerCounts() {
        val t = Talk("x").apply { turns.add(turn("one", a to "from a", b to "from b")); turns.add(Turn("two")) }
        t.turns[0].answers[1].picked = true
        assertEquals("M:from b", t.said(1, a)[1])
    }
    @Test fun questionsWithoutAnAnswerRunTogether() {
        val t = Talk("x").apply { turns.add(turn("one", a to "")); turns.add(Turn("two")) }
        assertEquals(listOf("U:one\n\ntwo"), t.said(1, a))
    }
    private fun merged() = Talk("x", "T").apply { turns.add(Turn("one", listOf(Doc(Piece.Kind.PDF, "a.pdf", "f"))).also { t -> listOf(a to "from a", b to "from b").forEach { (p, s) -> t.answers.add(Answer(p).apply { text = s; cost = 0.5 }) } }); turns.add(Turn("Combine the answers", emptyList(), Talk.merge(turns[0]))) }
    @Test fun combiningSendsEachAnswerOnce() {
        val t = merged()
        val s = t.heard(1, a) { listOf(Piece(Piece.Kind.PDF, name = it.name)) }
        assertEquals(1, s.size); assertEquals(1, Regex("from a").findAll(s[0].text).count()); assertEquals(Piece.Kind.PDF, s[0].pieces[0].kind)
        t.turns[1].answers.add(Answer(a).apply { text = "both" }); t.turns.add(Turn("next"))
        assertEquals(listOf("U:one", "M:both", "U:next"), t.said(2, b))
        t.turns[1].answers[0].text = ""
        assertEquals(listOf("U:one", "M:from b", "U:next"), t.said(2, b))
    }
    @Test fun combiningNeverSearches() {
        val t = merged()
        for (s in Service.entries) assertFalse(t.turns[1].searches(s, true))
        assertTrue(t.turns[0].searches(Service.CLAUDE, true)); assertFalse(t.turns[0].searches(Service.CLAUDE, false)); assertTrue(t.turns[0].searches(Service.PERPLEXITY, false))
    }
    @Test fun branches() {
        val t = merged(); t.threads["openai|b"] = "z"; t.turns.add(turn("later", a to "x"))
        val n = Talk.from(JSONObject(t.branch("y", t.turns[0].answers[1])!!.toJson().toString()))
        assertEquals(listOf("x", 0, "openai|b", 1), listOf(n.root, n.rootTurn, n.rootBy, n.kept)); assertEquals(listOf(b), n.members); assertTrue(n.threads.isEmpty())
        assertEquals("from b", n.turns.single().answers.single().text); assertEquals(0.0, n.cost(), 0.0); assertEquals(1.0, t.cost(), 0.0)
        n.turns.add(Turn("go on")); assertEquals(listOf("U:one", "M:from b", "U:go on"), n.said(1, a))
        assertEquals(3, t.turns.size); assertEquals(2, t.turns[0].answers.size); assertFalse(Talk.from(JSONObject(t.toJson().toString())).branch)
    }
    @Test fun savedAndReadAgain() {
        val t = Talk("x", "Title").apply { pinned = true; members = listOf(a, b); threads["cursor|c"] = "bc"; turns.add(Turn("q", listOf(Doc(Piece.Kind.PDF, "a.pdf", "f1.pdf")), "long").also { it.answers.add(Answer(a).apply { text = "hi"; sources = listOf(Source("S", "https://s")); picked = true }); it.answers.add(Answer(b).apply { text = "ha"; doing = "Writing" }) }) }
        val r = Talk.from(JSONObject(t.toJson().toString()))
        assertEquals(listOf(a, b), r.members); assertTrue(r.pinned); assertEquals("bc", r.threads["cursor|c"])
        val q = r.turns[0]; assertEquals("long", q.sent); assertEquals("f1.pdf", q.docs[0].file); assertTrue(q.answers[0].picked); assertEquals("https://s", q.answers[0].sources[0].url)
        assertNull(q.answers[0].note); assertEquals(Talk.UNFINISHED, q.answers[1].note); assertFalse(q.answers[1].live)
    }

    @Test fun names() {
        assertEquals("Claude Opus 5.6", Models.pretty("claude-opus-5-6")); assertEquals("GPT 5.5 Mini", Models.pretty("gpt-5.5-mini"))
        assertEquals("Claude Haiku 4.5 20251001", Models.pretty("claude-haiku-4-5-20251001")); assertEquals("GPT 5 2026-01-02", Models.pretty("gpt-5-2026-01-02")); assertEquals("Llama3.2:3b", Models.pretty("llama3.2:3b").replaceFirstChar { it.uppercase() })
    }
    @Test fun firstChoice() {
        fun l(s: Service, vararg i: String) = i.map { LiveModel(s, it, it) }
        assertEquals("gpt-6", Models.best(Service.OPENAI, l(Service.OPENAI, "gpt-6-mini", "gpt-6-2026-01-01", "gpt-6-pro", "gpt-6", "gpt-5"))?.id)
        assertEquals("claude-opus-9", Models.best(Service.CLAUDE, l(Service.CLAUDE, "claude-fable-9", "claude-haiku-9", "claude-opus-9", "claude-opus-8"))?.id)
        assertEquals("gemini-4-pro", Models.best(Service.GEMINI, l(Service.GEMINI, "gemini-3-pro", "gemini-4-flash", "gemini-4-pro", "gemini-5-pro-preview"))?.id)
        assertEquals("tiny:1b", Models.best(Service.OWN, l(Service.OWN, "tiny:1b"))?.id)
    }

    @Test fun codeStandsAlone() {
        val m = Marks.blocks("Hi\n\n```kotlin\nval a = 1\n\nval b\n```\nBye\n```\nopen")
        assertEquals(listOf(false, true, false, true), m.map { it.code }); assertEquals("kotlin", m[1].lang); assertEquals("val a = 1\n\nval b", m[1].text); assertEquals("open", m[3].text)
    }
    @Test fun jsonInAReply() {
        assertEquals(listOf("{\"a\":\"}\"}", "{\"b\":{}}"), Describe.objects("Sure: {\"a\":\"}\"} and ```{\"b\":{}}``` { ").toList())
    }
    @Test fun addresses() {
        assertEquals("http://192.168.1.20:11434/v1", AnswersActivity.address(" 192.168.1.20:11434/ ")); assertEquals("https://ai.example.com/v1", AnswersActivity.address("ai.example.com")); assertEquals("https://x.y/api/v1", AnswersActivity.address("https://x.y/api/v1/"))
    }

    private fun zip(vararg f: Pair<String, String>) = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> f.forEach { (n, s) -> z.putNextEntry(ZipEntry(n)); z.write(s.toByteArray()); z.closeEntry() } } }.toByteArray()
    @Test fun officeFiles() {
        assertEquals("One & two\nThree", Attach.office(zip("word/document.xml" to "<w:p><w:t>One &amp; two</w:t></w:p><w:p><w:t>Three</w:t></w:p>")))
        assertEquals("Slide 2\nB\n\nSlide 10\nC", Attach.office(zip("ppt/slides/slide10.xml" to "<a:p><a:t>C</a:t></a:p>", "ppt/slides/slide2.xml" to "<a:p><a:t>B</a:t></a:p>")))
        assertEquals("Sheet 1\nName\t42", Attach.office(zip("xl/sharedStrings.xml" to "<sst><si><t>Name</t></si></sst>", "xl/worksheets/sheet1.xml" to "<sheetData><row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"B1\"><v>42</v></c></row></sheetData>")))
        assertNull(Attach.office(zip("a.txt" to "x"))); assertNull(Attach.words(byteArrayOf(1, 0, 2))); assertEquals("é", Attach.words("é".toByteArray()))
    }
}
