package app.tiffin.launcher

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/** Every way of talking to a service, against a pretend one that answers the way its documentation says. */
class ServicesTest {
    private lateinit var web: ServerSocket
    private val base get() = "http://127.0.0.1:${web.localPort}"
    private val got = ArrayList<Triple<String, JSONObject?, Map<String, String>>>()
    private val replies = ArrayList<Triple<Int, String, String>>()

    @Before fun open() {
        web = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        Thread { while (true) { val s = try { web.accept() } catch (_: Exception) { break }; s.use { serve(it) } } }.apply { isDaemon = true }.start()
    }
    @After fun close() = web.close()

    private fun serve(s: Socket) {
        val i = s.getInputStream().buffered()
        fun line(): String { val b = StringBuilder(); while (true) { val c = i.read(); if (c < 0 || c == 10) break; if (c != 13) b.append(c.toChar()) }; return b.toString() }
        val first = line().split(' '); val head = HashMap<String, String>()
        while (true) { val l = line(); if (l.isEmpty()) break; head[l.substringBefore(':').lowercase()] = l.substringAfter(':').trim() }
        val b = i.readNBytes(head["content-length"]?.toInt() ?: 0).decodeToString()
        got.add(Triple(first[0] + " " + first[1], if (b.isEmpty()) null else JSONObject(b), head))
        val (code, type, text) = if (replies.size > 1) replies.removeAt(0) else replies[0]
        val out = text.toByteArray()
        s.getOutputStream().apply { write("HTTP/1.1 $code X\r\nContent-Type: $type\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(out); flush() }
    }

    private fun sse(vararg s: String) = replies.add(Triple(200, "text/event-stream", s.joinToString("") { if (it.contains("\ndata:")) "$it\n\n" else "data: $it\n\n" }))
    private fun json(s: String, code: Int = 200) = replies.add(Triple(code, "application/json", s))

    private class Heard : Ear {
        val t = StringBuilder(); val s = ArrayList<Source>(); val d = ArrayList<String>(); var th = ""
        override fun text(s: String) { t.append(s) }
        override fun whole(s: String) { t.setLength(0); t.append(s) }
        override fun source(s: Source) { this.s.add(s) }
        override fun doing(s: String) { d.add(s) }
        override fun thread(id: String) { th = id }
        val u = ArrayList<Spent>()
        override fun spent(s: Spent) { u.add(s) }
    }
    private fun ask(s: Service, web: Boolean = false, turns: List<Said> = listOf(Said(true, "Hi")), thread: String = "", h: Heard = Heard()): Pair<Heard, String?> =
        h to Wires.ask(Asking(s, "test-key-1", base, "m1", turns, "Be brief", web, thread), h, Line())
    private fun fails(f: () -> Unit): AiError = try { f(); throw AssertionError("should fail") } catch (e: AiError) { e }

    @Test fun responses() {
        sse("""{"type":"response.created","response":{}}""", """{"type":"response.web_search_call.searching"}""", """{"type":"response.output_text.delta","delta":"Hel"}""", """{"type":"response.output_text.delta","delta":"lo"}""",
            """{"type":"response.output_text.annotation.added","annotation":{"type":"url_citation","url":"https://a.b/c","title":"A"}}""",
            """{"type":"response.completed","response":{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"Hello","annotations":[]}]}]}}""", "[DONE]")
        val pdf = Said(true, listOf(Piece(Piece.Kind.TEXT, "Read"), Piece(Piece.Kind.PDF, data = "QUJD", name = "a.pdf"), Piece(Piece.Kind.IMAGE, mime = "image/png", data = "QUJD")))
        val (h, note) = ask(Service.OPENAI, true, listOf(Said(true, "One"), Said(false, "Two"), pdf))
        assertEquals("Hello", h.t.toString()); assertNull(note); assertEquals("https://a.b/c", h.s.single().url); assertEquals(listOf("Searching the web"), h.d)
        val (path, b, head) = got.single()
        assertEquals("POST /responses", path); assertEquals("Bearer test-key-1", head["authorization"])
        val i = b!!.getJSONArray("input")
        assertEquals(listOf("system", "user", "assistant", "user"), List(4) { i.getJSONObject(it).getString("role") })
        assertEquals("input_file", i.getJSONObject(3).getJSONArray("content").getJSONObject(1).getString("type"))
        assertFalse(b.getBoolean("store")); assertEquals("web_search", b.getJSONArray("tools").getJSONObject(0).getString("type"))
    }

    @Test fun whatItUsed() {
        fun one(s: Service): Spent = ask(s, true).first.u.single()
        sse("""{"type":"response.completed","response":{"status":"completed","output":[{"type":"web_search_call","action":{"type":"search"}},{"type":"web_search_call","action":{"type":"open_page"}}],"usage":{"input_tokens":1000,"input_tokens_details":{"cached_tokens":400},"output_tokens":50}}}""")
        one(Service.OPENAI).let { assertEquals(listOf(600L, 400L, 50L), listOf(it.input, it.cached, it.out)); assertEquals(1, it.searches); assertNull(it.cost) }
        replies.clear(); sse("""{"type":"response.completed","response":{"status":"completed","output":[],"usage":{"input_tokens":10,"output_tokens":5,"cost_in_usd_ticks":37756000}}}""")
        assertEquals(0.0037756, one(Service.GROK).cost!!, 1e-12)
        replies.clear(); sse("""{"type":"response.completed","response":{"status":"completed","output":[],"usage":{"input_tokens":10,"output_tokens":5,"cost":{"currency":"USD","total_cost":0.0061}}}}""")
        assertEquals(0.0061, one(Service.PERPLEXITY).cost!!, 1e-12)
        replies.clear(); sse("""{"choices":[{"delta":{"content":"a"}}]}""", """{"choices":[],"usage":{"prompt_tokens":20,"completion_tokens":7,"cost":0.95}}""", "[DONE]")
        one(Service.OPENROUTER).let { assertEquals(0.95, it.cost!!, 1e-12); assertEquals(7L, it.out) }
        replies.clear(); sse("""{"event_type":"interaction.completed","interaction":{"status":"completed","usage":{"total_input_tokens":7,"total_output_tokens":23,"total_thought_tokens":49,"total_cached_tokens":2,"grounding_tool_count":[{"type":"google_search","count":3}]}}}""")
        one(Service.GEMINI).let { assertEquals(listOf(5L, 2L, 72L), listOf(it.input, it.cached, it.out)); assertEquals(3, it.searches) }
    }

    @Test fun quickJobs() {
        json("""{"error":{"message":"Unsupported parameter: 'reasoning.effort' is not supported with this model."}}""", 400)
        sse("""{"type":"response.output_text.delta","delta":"Hi"}""", """{"type":"response.completed","response":{}}""")
        val h = Heard()
        assertNull(Wires.ask(Asking(Service.OPENAI, "test-key-1", base, "m1", listOf(Said(true, "Hi")), "Be brief", quick = true), h, Line()))
        assertEquals("Hi", h.t.toString()); assertEquals("low", got[0].second!!.getJSONObject("reasoning").getString("effort")); assertFalse(got[1].second!!.has("reasoning"))
    }
    @Test fun recordings() {
        json("""{"error":{"message":"Thinking level low is not supported for this model"}}""", 400); json("""{"steps":[{"type":"model_output","content":[{"type":"text","text":"Hi"}]}]}""")
        val h = Heard()
        assertNull(Wires.ask(Asking(Service.GEMINI, "test-key-1", base, "m1", listOf(Said(true, listOf(Piece(Piece.Kind.AUDIO, mime = "audio/wav", data = "QUJD")))), "Write it down", quick = true), h, Line()))
        assertEquals("Hi", h.t.toString()); val b = got[0].second!!; assertEquals("low", b.getJSONObject("generation_config").getString("thinking_level")); assertFalse(got[1].second!!.has("generation_config"))
        b.getJSONArray("input").getJSONObject(0).getJSONArray("content").getJSONObject(0).let { assertEquals("audio", it.getString("type")); assertEquals("audio/wav", it.getString("mime_type")); assertEquals("QUJD", it.getString("data")) }
    }
    @Test fun serversWithoutUsage() {
        json("""{"error":{"message":"unknown field"}}""", 400); sse("""{"choices":[{"delta":{"content":"ok"}}]}""")
        val (h, note) = ask(Service.OWN)
        assertEquals("ok", h.t.toString()); assertNull(note); assertTrue(h.u.isEmpty()); assertTrue(got[0].second!!.has("stream_options")); assertFalse(got[1].second!!.has("stream_options"))
    }

    @Test fun withoutSearch() {
        json("""{"error":{"message":"Hosted tool 'web_search' is not supported with m1"}}""", 400)
        sse("""{"type":"response.output_text.delta","delta":"ok"}""", """{"type":"response.incomplete","response":{"status":"incomplete","incomplete_details":{"reason":"max_output_tokens"}}}""")
        val (h, note) = ask(Service.GROK, true)
        assertEquals("ok", h.t.toString()); assertEquals(2, got.size); assertFalse(got[1].second!!.has("tools")); assertTrue(note!!.contains("cut off"))
    }

    @Test fun perplexitySources() {
        sse("""{"type":"response.reasoning.search_results","results":[{"id":1,"url":"https://x.y","title":"X"}]}""", """{"type":"response.output_text.delta","delta":"Yes [1]"}""")
        assertEquals("X", ask(Service.PERPLEXITY).first.s.single().title)
    }

    @Test fun chat() {
        sse("""{"choices":[{"delta":{"role":"assistant","content":null,"reasoning":"hm"}}]}""", """{"choices":[{"delta":{"content":"A"}}]}""", """{"choices":[{"delta":{"content":"B","annotations":[{"type":"url_citation","url_citation":{"url":"https://q.r","title":"Q"}}]},"finish_reason":"length"}]}""", "[DONE]")
        val (h, note) = ask(Service.OPENROUTER, true)
        assertEquals("AB", h.t.toString()); assertEquals("Q", h.s.single().title); assertEquals(listOf("Thinking"), h.d); assertNotNull(note)
        assertEquals("openrouter:web_search", got[0].second!!.getJSONArray("tools").getJSONObject(0).getString("type"))
    }

    @Test fun chatInOnePiece() { json("""{"choices":[{"message":{"content":"Whole"},"finish_reason":"stop"}]}"""); assertEquals("Whole", ask(Service.OWN).first.t.toString()) }

    @Test fun gemini() {
        sse("event: step.start\ndata: {\"index\":0,\"step\":{\"type\":\"google_search_call\"},\"event_type\":\"step.start\"}", """{"index":1,"delta":{"text":"1, ","type":"text"},"event_type":"step.delta"}""", """{"index":1,"delta":{"text":"2","type":"text"},"event_type":"step.delta"}""",
            """{"index":1,"delta":{"type":"text_annotation_delta","annotations":[{"type":"url_citation","url":"https://g.h","title":"G"}]},"event_type":"step.delta"}""", """{"interaction":{"status":"completed"},"event_type":"interaction.completed"}""", "[DONE]")
        val (h, note) = ask(Service.GEMINI, true, listOf(Said(true, "a"), Said(false, "b"), Said(true, "c")))
        assertEquals("1, 2", h.t.toString()); assertNull(note); assertEquals("G", h.s.single().title)
        val (path, b, head) = got.single()
        assertEquals("POST /interactions", path); assertEquals("test-key-1", head["x-goog-api-key"]); assertNull(head["authorization"])
        assertEquals("model_output", b!!.getJSONArray("input").getJSONObject(1).getString("type")); assertEquals("Be brief", b.getString("system_instruction"))
    }

    @Test fun cursor() {
        json("""{"agent":{"id":"bc-1"},"run":{"id":"run-1"}}""")
        sse("event: status\ndata: {\"status\":\"RUNNING\"}", "event: assistant\ndata: {\"text\":\"Do\"}", "event: tool_call\ndata: {\"name\":\"read_file\",\"status\":\"running\"}", "event: assistant\ndata: {\"text\":\"ne\"}", "event: result\ndata: {\"status\":\"FINISHED\",\"text\":\"Done\"}", "event: done\ndata: {}")
        val (h, note) = ask(Service.CURSOR)
        assertEquals("Done", h.t.toString()); assertNull(note); assertEquals("bc-1", h.th); assertTrue(h.d.contains("Using read file"))
        assertEquals(listOf("POST /agents", "GET /agents/bc-1/runs/run-1/stream"), got.map { it.first }); assertFalse(got[0].second!!.has("repos"))
    }

    @Test fun cursorCarriesOn() {
        json("""{"run":{"id":"run-2"}}"""); sse("event: result\ndata: {\"status\":\"FINISHED\",\"text\":\"Again\"}")
        val h = ask(Service.CURSOR, thread = "bc-1", turns = listOf(Said(true, "a"), Said(false, "b"), Said(true, "c"))).first
        assertEquals("Again", h.t.toString()); assertEquals("POST /agents/bc-1/runs", got[0].first); assertEquals("c", got[0].second!!.getJSONObject("prompt").getString("text")); assertEquals("", h.th)
    }

    @Test fun cursorStartsOver() {
        json("""{"message":"gone"}""", 404); json("""{"agent":{"id":"bc-9"},"run":{"id":"r"}}"""); sse("event: result\ndata: {\"text\":\"New\"}")
        val h = ask(Service.CURSOR, thread = "bc-1", turns = listOf(Said(true, "first"), Said(false, "b"), Said(true, "c"))).first
        assertEquals("bc-9", h.th); assertTrue(got[1].second!!.getJSONObject("prompt").getString("text").contains("first"))
    }

    @Test fun typingMind() {
        json("""{"messages":[{"role":"tool","content":"x"},{"role":"assistant","content":[{"type":"text","text":"Hey"}]}]}""")
        assertEquals("Hey", ask(Service.TYPINGMIND).first.t.toString().trim()); assertEquals("POST /api/v2/agents/m1/chat", got[0].first); assertEquals("test-key-1", got[0].third["x-api-key"])
    }

    @Test fun models() {
        json("""{"data":[{"id":"gpt-old","created":5},{"id":"text-embedding-9","created":9},{"id":"gpt-new","created":7},{"id":"gpt-image-3","created":8}]}""")
        assertEquals(listOf("gpt-new", "gpt-old"), Wires.models(Service.OPENAI, "k", base).map { it.id })
        replies.clear(); json("""{"models":[{"name":"models/gemini-x","displayName":"Gemini X","supportedGenerationMethods":["generateContent"]},{"name":"models/aqa","supportedGenerationMethods":["generateAnswer"]}]}""")
        assertEquals(listOf("Gemini X"), Wires.models(Service.GEMINI, "k", base).map { it.name })
        replies.clear(); json("""{"models":[{"id":"grok-9","created":1,"input_modalities":["text","image"]}]}""")
        assertEquals(true, Wires.models(Service.GROK, "k", base).single().sees)
        replies.clear(); json("""{"items":[{"id":"composer","displayName":"Composer"}]}""")
        assertEquals("Composer", Wires.models(Service.CURSOR, "k", base).single().name)
        replies.clear(); json("{}"); json("""{"data":[{"id":"a/b","name":"B","pricing":{"prompt":"0.0000003","completion":"0.0000012"},"architecture":{"input_modalities":["text"],"output_modalities":["text"]}}]}""")
        val m = Wires.models(Service.OPENROUTER, "k", base).single()
        assertEquals("$0.3 in, $1.2 out per million tokens", m.price); assertEquals(false, m.sees)
        assertEquals(m.key, LiveModel.from(Service.OPENROUTER, m.toJson()).key)
    }

    @Test fun failures() {
        json("""{"code":"invalid-argument","error":"Incorrect API key provided: test-key-1"}""", 400)
        fails { ask(Service.GROK) }.message!!.let { assertTrue(it, it.contains("wasn't accepted")); assertFalse(it.contains("test-key-1")) }
        replies.clear(); json("""{"error":{"message":"Too long for test-key-1"}}""", 400)
        assertEquals("OpenAI: Too long for …", fails { ask(Service.OPENAI) }.message)
        replies.clear(); json("""{"error":{"code":"insufficient_quota","message":"x"}}""", 429)
        assertTrue(fails { ask(Service.OPENAI) }.message!!.contains("out of credit"))
        replies.clear(); json("oops", 503)
        assertTrue(fails { ask(Service.META) }.message!!.contains("busy"))
        replies.clear(); sse("""{"choices":[{"delta":{"content":"par"}}]}""", """{"error":{"message":"Provider went away"}}""")
        val h = Heard()
        assertTrue(fails { ask(Service.OPENROUTER, h = h) }.message!!.contains("went away")); assertEquals("par", h.t.toString())
    }

    @Test fun plainHttpStaysHome() {
        for (u in listOf("https://x.com", "http://localhost:1/v1", "http://192.168.1.5:11434/v1", "http://10.0.0.2", "http://172.20.1.1", "http://pc.local/v1")) assertTrue(u, Wires.allowed(u))
        for (u in listOf("http://x.com", "http://8.8.8.8", "http://172.40.1.1", "http://192.168.evil.com", "http://10.0.0.2@evil.com/", "ftp://localhost", "")) assertFalse(u, Wires.allowed(u))
    }

    // ---- subscriptions

    private fun plan(s: Service, web: Boolean = false, turns: List<Said> = listOf(Said(true, "Hi")), thread: String = "", h: Heard = Heard()): Pair<Heard, String?> =
        h to Wires.ask(Asking(s, "test-pass-1", base, "m1", turns, "Be brief", web, thread, plan = true), h, Line())

    @Test fun chatGptPlan() {
        sse("""{"type":"response.output_text.delta","delta":"Hello"}""", """{"type":"response.completed","response":{"status":"completed","output":[]}}""")
        val (h, note) = plan(Service.OPENAI, true)
        assertEquals("Hello", h.t.toString()); assertNull(note)
        val b = got.single().second!!
        assertEquals("Be brief", b.getString("instructions")); assertFalse(b.toString().contains("\"system\"")); assertFalse(b.getBoolean("store")); assertTrue(b.getBoolean("stream"))
        replies.clear(); sse("""{"type":"response.output_text.delta","delta":"Hel"}""")
        assertTrue(plan(Service.OPENAI).second!!.contains("isn't finished"))
    }

    @Test fun chatGptPlanModels() {
        json("""{"models":[{"slug":"gpt-9-b","display_name":"GPT-9 B","visibility":"list"},{"slug":"hid","display_name":"H","visibility":"hide"},{"slug":"gpt-9-a","visibility":"list"}]}""")
        val l = Wires.models(Service.OPENAI, "p", base, true)
        assertEquals(listOf("gpt-9-b", "gpt-9-a"), l.map { it.id }); assertEquals("GPT-9 B", l[0].name); assertEquals("gpt-9-b", Models.best(Service.OPENAI, l)!!.id)
    }

    @Test fun chatGptPlanTrouble() {
        fun why(code: Int, body: String) = fails { replies.clear(); json(body, code); plan(Service.OPENAI) }.message!!
        assertTrue(why(429, """{"error":{"code":"subscription_sharing_usage_limit_exceeded","message":"x"}}""").contains("limit of your ChatGPT plan"))
        assertTrue(why(403, """{"error":{"code":"subscription_sharing_user_not_eligible","message":"x"}}""").contains("admin"))
        assertTrue(why(401, """{"detail":"no"}""").contains("Sign in again"))
        replies.clear(); sse("""{"type":"response.failed","response":{"error":{"code":"subscription_sharing_usage_limit_exceeded","message":"x"}}}""")
        assertTrue(fails { plan(Service.OPENAI) }.message!!.contains("limit of your ChatGPT plan"))
        // A tool the plan doesn't take is left out and the question asked again.
        replies.clear(); got.clear(); json("""{"error":{"code":"subscription_sharing_unsupported_capability","param":"tools","message":"Not supported"}}""", 400)
        sse("""{"type":"response.output_text.delta","delta":"Ok"}""", """{"type":"response.completed","response":{"status":"completed"}}""")
        val (h, note) = plan(Service.OPENAI, true)
        assertEquals("Ok", h.t.toString()); assertTrue(note!!.contains("from memory")); assertFalse(got.last().second!!.has("tools"))
    }

    private fun said(vararg t: String) = """{"id":"c1","messages":[${t.joinToString(",") { """{"text":${JSONObject.quote(it)},"attributions":[{"attributionType":"citation","providerDisplayName":"Plan","seeMoreWebUrl":"https://x.y/p"}]}""" }}]}"""

    @Test fun copilot() {
        json("""{"id":"c1"}""", 201)
        sse(said("You have"), said("You have <Event>one</Event> meeting[^1^]"), """{"id":"c1","messages":[]}""", said("Hi", "You've one meeting"))
        val (h, note) = plan(Service.COPILOT, turns = listOf(Said(true, "One"), Said(false, "Two"), Said(true, "Hi")))
        assertEquals("You've one meeting", h.t.toString()); assertNull(note); assertEquals("c1", h.th); assertEquals("Plan", h.s.first().title)
        assertEquals("POST /copilot/conversations", got[0].first); assertEquals("POST /copilot/conversations/c1/chatOverStream", got[1].first); assertEquals("Bearer test-pass-1", got[1].third["authorization"])
        val b = got[1].second!!
        assertEquals("Hi", b.getJSONObject("message").getString("text")); assertTrue(b.getJSONObject("locationHint").getString("timeZone").isNotEmpty())
        assertTrue(b.getJSONArray("additionalContext").toString().contains("Assistant: Two")); assertFalse(b.getJSONObject("contextualResources").getJSONObject("webContext").getBoolean("isWebEnabled"))
    }

    @Test fun pagesAmongModels() {
        assertTrue(Sites.picks.all { it in Sites.list }); assertFalse(Service.OPENAI in Sites.picks)
    }

    @Test fun copilotGoesOn() {
        sse(said("Sure"))
        val (h, _) = plan(Service.COPILOT, true, thread = "c7")
        assertEquals("Sure", h.t.toString()); assertEquals("POST /copilot/conversations/c7/chatOverStream", got.single().first); assertFalse(got.single().second!!.has("contextualResources"))
        // A conversation Microsoft has dropped is started again.
        replies.clear(); got.clear(); json("""{"error":{"code":"notFound","message":"x"}}""", 404); json("""{"id":"c8"}""", 201); sse(said("Again"))
        val (g, _) = plan(Service.COPILOT, thread = "c7"); assertEquals("Again", g.t.toString()); assertEquals("c8", g.th)
        replies.clear(); json("""{"error":{"code":"Forbidden","message":"No licence"}}""", 403)
        assertTrue(fails { plan(Service.COPILOT) }.message!!.contains("Copilot licence"))
    }
}
