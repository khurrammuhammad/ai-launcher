package app.tiffin.launcher

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** The ways of talking to an AI service. Most have settled on one of a few. */
enum class Wire { CLAUDE, RESPONSES, CHAT, GEMINI, CURSOR, AGENT }

/**
 * An AI service that can be used with the user's own key. No model is named here: each service is asked what it has.
 * [mark] and [colour] stand in for its logo.
 */
enum class Service(val id: String, val title: String, val mark: String, val colour: Int, val wire: Wire, val base: String, val keys: String, val about: String) {
    CLAUDE("claude", "Claude", "C", 0xFFE08A6B.toInt(), Wire.CLAUDE, "https://api.anthropic.com/v1", "https://platform.claude.com/settings/keys", "Anthropic"),
    OPENAI("openai", "OpenAI", "O", 0xFF5FC9A8.toInt(), Wire.RESPONSES, "https://api.openai.com/v1", "https://platform.openai.com/api-keys", "The models behind ChatGPT"),
    GEMINI("gemini", "Gemini", "G", 0xFF8AB4F8.toInt(), Wire.GEMINI, "https://generativelanguage.googleapis.com/v1beta", "https://aistudio.google.com/apikey", "Google"),
    GROK("grok", "Grok", "X", 0xFFD5D8DE.toInt(), Wire.RESPONSES, "https://api.x.ai/v1", "https://console.x.ai", "xAI"),
    META("meta", "Meta Muse", "M", 0xFF6FA8FF.toInt(), Wire.RESPONSES, "https://api.meta.ai/v1", "https://dev.meta.ai", "Meta Model API"),
    PERPLEXITY("perplexity", "Perplexity", "P", 0xFF5CC8D7.toInt(), Wire.RESPONSES, "https://api.perplexity.ai/v1", "https://console.perplexity.ai", "Answers from the web, with sources"),
    OPENROUTER("openrouter", "OpenRouter", "R", 0xFFB7A0FF.toInt(), Wire.CHAT, "https://openrouter.ai/api/v1", "https://openrouter.ai/settings/keys", "Hundreds of models with one key"),
    CURSOR("cursor", "Cursor", "Cu", 0xFFF2C879.toInt(), Wire.CURSOR, "https://api.cursor.com/v1", "https://cursor.com/dashboard/api-keys", "Coding agents that work in the cloud. Slower to start"),
    TYPINGMIND("typingmind", "TypingMind", "T", 0xFFF39AC0.toInt(), Wire.AGENT, "https://api.typingmind.com", "https://docs.typingmind.com/typingmind-team/integrations/api-integration-overview", "Agents you made in TypingMind for Teams"),
    OWN("own", "Your own server", "S", 0xFFA9C97A.toInt(), Wire.CHAT, "", "", "Ollama, LM Studio or any OpenAI-compatible address");

    /** The name in the middle of a sentence. */
    val called get() = if (this == OWN) "your server" else title

    companion object { fun of(id: String) = entries.find { it.id == id } }
}

/** A model as its service describes it. [sees] and [reads] say whether it takes pictures and PDFs; null when the service doesn't tell. */
class LiveModel(val service: Service, val id: String, val name: String, val made: Long = 0L, val sees: Boolean? = null, val reads: Boolean? = null, val room: Long = 0L, val out: Long = 0L, val price: String = "") {
    val key get() = "${service.id}|$id"
    fun toJson(): JSONObject = JSONObject().put("i", id).put("n", name).put("m", made).put("r", room).put("o", out).put("p", price).also { j -> sees?.let { j.put("s", it) }; reads?.let { j.put("d", it) } }

    companion object {
        fun from(s: Service, o: JSONObject) = LiveModel(s, o.getString("i"), o.optString("n").ifEmpty { o.getString("i") }, o.optLong("m"),
            if (o.has("s")) o.getBoolean("s") else null, if (o.has("d")) o.getBoolean("d") else null, o.optLong("r"), o.optLong("o"), o.optString("p"))
    }
}

/** One bit of a message: words, or a picture or PDF in base64. */
class Piece(val kind: Kind, val text: String = "", val mime: String = "", val data: String = "", val name: String = "") { enum class Kind { TEXT, IMAGE, PDF } }
class Said(val mine: Boolean, val pieces: List<Piece>) {
    constructor(mine: Boolean, text: String) : this(mine, listOf(Piece(Piece.Kind.TEXT, text)))
    val text get() = pieces.filter { it.kind == Piece.Kind.TEXT }.joinToString("\n\n") { it.text }
}
class Source(val title: String, val url: String)

/** Everything a service needs to answer. [thread] is the conversation as the service itself knows it, for those that keep one. */
class Asking(val service: Service, val key: String, val base: String, val model: String, val turns: List<Said>, val system: String = "", val web: Boolean = false, val thread: String = "", val out: Long = 0L)

/** Hears an answer as it is written. Called off the main thread. */
interface Ear {
    fun text(s: String)
    /** What the service is busy with before or between words. */
    fun doing(s: String) {}
    fun source(s: Source) {}
    fun thread(id: String) {}
}

/** A failure in words for the user. [code] is the HTTP status, or 0. */
class AiError(message: String, val code: Int = 0) : IOException(message)

/** A request on its way, which can be cut off from another thread. */
class Line {
    @Volatile var cut = false
        private set
    @Volatile private var hang: (() -> Unit)? = null
    fun hold(how: () -> Unit) { hang = how; if (cut) how() }
    fun stop() { cut = true; val h = hang; hang = null; if (h != null) Thread { try { h() } catch (_: Exception) {} }.start() }
}

/** Talks to every service except Claude, which has Anthropic's own library (see Claude.kt). Nothing here logs or shows a key. */
object Wires {
    private const val BUSY = "is busy right now. Try again in a moment"

    /** Asks, and returns once the answer is complete. The result says what is missing from it, or is null. */
    fun ask(a: Asking, ear: Ear, line: Line): String? = when (a.service.wire) {
        Wire.CLAUDE -> error("Claude has its own way")
        Wire.RESPONSES -> responses(a, ear, line)
        Wire.CHAT -> chat(a, ear, line)
        Wire.GEMINI -> gemini(a, ear, line)
        Wire.CURSOR -> cursor(a, ear, line)
        Wire.AGENT -> agent(a, ear, line)
    }

    // ---- which models there are

    /** Asks the service for its models, newest first. It fails when the key isn't accepted. */
    fun models(s: Service, key: String, base: String): List<LiveModel> {
        val line = Line()
        val got: List<LiveModel> = when (s) {
            Service.GEMINI -> ArrayList<LiveModel>().also { all ->
                var page = ""
                do {
                    val o = json(s, "$base/models?pageSize=1000$page", key, line)
                    o.list("models").forEach { m ->
                        val id = m.optString("name").removePrefix("models/")
                        val can = m.optJSONArray("supportedGenerationMethods")?.toString() ?: ""
                        if (can.isEmpty() || can.contains("generateContent") || can.contains("nteraction")) all.add(LiveModel(s, id, m.optString("displayName").ifEmpty { id }, 0, true, true, m.optLong("inputTokenLimit"), m.optLong("outputTokenLimit")))
                    }
                    page = o.optString("nextPageToken").let { if (it.isEmpty()) "" else "&pageToken=" + java.net.URLEncoder.encode(it, "UTF-8") }
                } while (page.isNotEmpty())
            }
            Service.GROK -> json(s, "$base/language-models", key, line).list("models").map { m -> LiveModel(s, m.getString("id"), m.getString("id"), m.optLong("created"), m.optJSONArray("input_modalities")?.toString()?.contains("image"), false, m.optLong("context_length")) }
            Service.OPENROUTER -> {
                // The list is open to all, so the key is checked first.
                json(s, "$base/key", key, line)
                json(s, "$base/models", key, line).list("data").filter { m -> m.optJSONObject("architecture")?.optJSONArray("output_modalities")?.let { it.toString().contains("text") } != false }.map { m ->
                    val takes = m.optJSONObject("architecture")?.optJSONArray("input_modalities")?.toString() ?: ""
                    LiveModel(s, m.getString("id"), m.optString("name").ifEmpty { m.getString("id") }, m.optLong("created"), takes.contains("image"), true, m.optLong("context_length"), 0, price(m.optJSONObject("pricing")))
                }
            }
            Service.CURSOR -> json(s, "$base/models", key, line).list("items").map { m -> LiveModel(s, m.getString("id"), m.optString("displayName").ifEmpty { m.getString("id") }, 0, true, false) }
            Service.CLAUDE, Service.TYPINGMIND -> emptyList()
            else -> json(s, "$base/models", key, line).list("data").map { m -> LiveModel(s, m.getString("id"), m.getString("id"), m.optLong("created"), null, if (s == Service.OWN) false else null, m.optLong("context_length"), 0, price(m.optJSONObject("pricing"))) }
        }
        return got.filter { s == Service.OWN || talks(it.id) }.distinctBy { it.id }.sortedByDescending { it.made }
    }

    /** Lists mix chat models with ones that only make pictures, sound or numbers. */
    private val other = Regex("embed|whisper|tts|dall-e|imagen|image|audio|realtime|moderation|transcri|sora|veo|video|voice|segment|lyria|robotics|-live|rerank|davinci|babbage|computer-use|nano-banana", RegexOption.IGNORE_CASE)
    fun talks(id: String) = !other.containsMatchIn(id)

    /** Dollars for a million words in and out, roughly. OpenRouter gives them per token, Perplexity per million. */
    private fun price(p: JSONObject?): String {
        if (p == null) return ""
        val i = p.optString("prompt").toDoubleOrNull()?.times(1e6) ?: p.optDouble("input", -1.0)
        val o = p.optString("completion").toDoubleOrNull()?.times(1e6) ?: p.optDouble("output", -1.0)
        if (i < 0 || o < 0) return ""
        if (i == 0.0 && o == 0.0) return "Free"
        fun f(d: Double) = "$" + String.format(java.util.Locale.US, if (d < 0.1) "%.3f" else "%.2f", d).trimEnd('0').trimEnd('.')
        return "${f(i)} in, ${f(o)} out per million tokens"
    }

    // ---- OpenAI's Responses format: OpenAI, Grok, Meta and Perplexity

    private fun responses(a: Asking, ear: Ear, line: Line): String? {
        val input = JSONArray()
        if (a.system.isNotEmpty()) input.put(JSONObject().put("type", "message").put("role", "system").put("content", a.system))
        for (t in a.turns) {
            val m = JSONObject().put("type", "message").put("role", if (t.mine) "user" else "assistant")
            if (!t.mine || t.pieces.all { it.kind == Piece.Kind.TEXT }) m.put("content", t.text)
            else m.put("content", JSONArray().also { c -> t.pieces.forEach { p -> c.put(when (p.kind) {
                Piece.Kind.TEXT -> JSONObject().put("type", "input_text").put("text", p.text)
                Piece.Kind.IMAGE -> JSONObject().put("type", "input_image").put("image_url", "data:${p.mime};base64,${p.data}")
                Piece.Kind.PDF -> JSONObject().put("type", "input_file").put("filename", p.name).put("file_data", "data:application/pdf;base64,${p.data}")
            }) } })
            input.put(m)
        }
        val body = JSONObject().put("model", a.model).put("input", input).put("stream", true).put("store", false)
        if (a.web) body.put("tools", JSONArray().put(JSONObject().put("type", "web_search")))
        var note: String? = null
        var any = false
        fun finish(r: JSONObject?) {
            if (r == null) return
            for (item in r.list("output")) {
                item.list("results").forEach { source(it, ear) }
                for (c in item.list("content")) {
                    if (!any && c.optString("type") == "output_text") ear.text(c.optString("text"))
                    if (!any && c.optString("type") == "refusal") ear.text(c.optString("refusal"))
                    c.list("annotations").forEach { source(it, ear) }
                }
            }
            if (r.optString("status") == "incomplete") note = if (r.optJSONObject("incomplete_details")?.optString("reason")?.contains("filter") == true) "${a.service.title} stopped this answer" else CUT
            r.optJSONObject("error")?.let { throw AiError(words(a.service, it, a.key)) }
        }
        willing(a, body, line) { b -> stream(a.service, "${a.base}/responses", a.key, b, line) { name, o ->
            when (o.optString("type").ifEmpty { name }) {
                "response.output_text.delta", "response.refusal.delta" -> { any = true; ear.text(o.optString("delta")) }
                // Two messages in one answer are two paragraphs
                "response.output_item.added" -> if (any && o.optJSONObject("item")?.optString("type") == "message") ear.text("\n\n")
                "response.output_text.annotation.added" -> o.optJSONObject("annotation")?.let { source(it, ear) }
                "response.reasoning.search_results" -> o.list("results").forEach { source(it, ear) }
                "response.web_search_call.in_progress", "response.web_search_call.searching", "response.reasoning.search_queries" -> ear.doing(SEARCHING)
                "response.completed", "response.done" -> finish(o.optJSONObject("response"))
                "response.incomplete" -> { finish(o.optJSONObject("response")); note = note ?: CUT }
                "response.failed" -> throw AiError(words(a.service, o.optJSONObject("response")?.optJSONObject("error") ?: o, a.key))
                "error" -> throw AiError(words(a.service, o.optJSONObject("error") ?: o, a.key))
                "" -> if (o.has("output")) finish(o)
            }
        } }?.let { note = note ?: it }
        return note
    }

    // ---- the older chat format: OpenRouter and everything that copies OpenAI

    private fun chat(a: Asking, ear: Ear, line: Line): String? {
        val list = JSONArray()
        if (a.system.isNotEmpty()) list.put(JSONObject().put("role", "system").put("content", a.system))
        for (t in a.turns) list.put(JSONObject().put("role", if (t.mine) "user" else "assistant").put("content", parts(t)))
        val body = JSONObject().put("model", a.model).put("messages", list).put("stream", true)
        if (a.web && a.service == Service.OPENROUTER) body.put("tools", JSONArray().put(JSONObject().put("type", "openrouter:web_search")))
        var note: String? = null
        willing(a, body, line) { b -> stream(a.service, "${a.base}/chat/completions", a.key, b, line) { _, o ->
            o.optJSONObject("error")?.let { throw AiError(words(a.service, it, a.key)) }
            val c = o.optJSONArray("choices")?.optJSONObject(0)
            val d = c?.optJSONObject("delta") ?: c?.optJSONObject("message")
            if (d != null) {
                d.say("content").let { if (it.isNotEmpty()) ear.text(it) }
                if (d.say("reasoning").isNotEmpty() || d.say("reasoning_content").isNotEmpty()) ear.doing(THINKING)
                d.list("annotations").forEach { source(it.optJSONObject("url_citation") ?: it, ear) }
            }
            when (c?.say("finish_reason")) { "length" -> note = CUT; "content_filter" -> note = "${a.service.title} stopped this answer" }
        } }?.let { note = note ?: it }
        return note
    }

    private fun parts(t: Said): Any = if (!t.mine || t.pieces.all { it.kind == Piece.Kind.TEXT }) t.text else JSONArray().also { c -> t.pieces.forEach { p -> c.put(when (p.kind) {
        Piece.Kind.TEXT -> JSONObject().put("type", "text").put("text", p.text)
        Piece.Kind.IMAGE -> JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:${p.mime};base64,${p.data}"))
        Piece.Kind.PDF -> JSONObject().put("type", "file").put("file", JSONObject().put("filename", p.name).put("file_data", "data:application/pdf;base64,${p.data}"))
    }) } }

    // ---- Gemini's Interactions

    private fun gemini(a: Asking, ear: Ear, line: Line): String? {
        val input = JSONArray()
        for (t in a.turns) input.put(JSONObject().put("type", if (t.mine) "user_input" else "model_output").put("content", JSONArray().also { c -> t.pieces.forEach { p -> c.put(when (p.kind) {
            Piece.Kind.TEXT -> JSONObject().put("type", "text").put("text", p.text)
            Piece.Kind.IMAGE -> JSONObject().put("type", "image").put("mime_type", p.mime).put("data", p.data)
            Piece.Kind.PDF -> JSONObject().put("type", "document").put("mime_type", "application/pdf").put("data", p.data)
        }) } }))
        val body = JSONObject().put("model", a.model).put("input", input).put("stream", true).put("store", false)
        if (a.system.isNotEmpty()) body.put("system_instruction", a.system)
        if (a.web) body.put("tools", JSONArray().put(JSONObject().put("type", "google_search")))
        var note: String? = null
        fun whole(o: JSONObject) { for (s in o.list("steps")) if (s.optString("type") == "model_output") s.list("content").forEach { c -> ear.text(c.optString("text")); c.list("annotations").forEach { source(it, ear) } } }
        willing(a, body, line) { b -> stream(a.service, "${a.base}/interactions", a.key, b, line) { name, o ->
            when (o.optString("event_type").ifEmpty { name }) {
                "step.start" -> when (o.optJSONObject("step")?.optString("type")) { "thought" -> ear.doing(THINKING); "google_search_call" -> ear.doing(SEARCHING) }
                "step.delta" -> o.optJSONObject("delta")?.let { d -> when (d.optString("type")) { "text" -> ear.text(d.optString("text")); "text_annotation_delta" -> d.list("annotations").forEach { source(it, ear) } } }
                "interaction.completed" -> when (o.optJSONObject("interaction")?.optString("status")) { "incomplete" -> note = CUT; "failed" -> throw AiError("Gemini couldn't answer that") }
                "error" -> throw AiError(words(a.service, o.optJSONObject("error") ?: o, a.key))
                "" -> whole(o)
            }
        } }?.let { note = note ?: it }
        return note
    }

    // ---- Cursor: an agent of its own for each conversation, without a code repository

    private fun cursor(a: Asking, ear: Ear, line: Line): String? {
        fun prompt(all: Boolean): JSONObject {
            val last = a.turns.last()
            val before = if (all && a.turns.size > 1) "The conversation so far:\n\n" + a.turns.dropLast(1).joinToString("\n\n") { (if (it.mine) "User: " else "Assistant: ") + it.text } + "\n\nThe user now says:\n\n" else ""
            val p = JSONObject().put("text", (if (all && a.system.isNotEmpty()) a.system + " Answer in the chat; don't create files unless asked.\n\n" else "") + before + last.text)
            val pics = last.pieces.filter { it.kind == Piece.Kind.IMAGE }.take(5)
            if (pics.isNotEmpty()) p.put("images", JSONArray().also { l -> pics.forEach { l.put(JSONObject().put("data", it.data).put("mimeType", it.mime)) } })
            return JSONObject().put("prompt", p)
        }
        ear.doing("Starting an agent")
        var agent = a.thread
        var run: String? = null
        if (agent.isNotEmpty()) try {
            run = read(call(a.service, "${a.base}/agents/$agent/runs", a.key, prompt(false), line)).optJSONObject("run")?.optString("id")
        } catch (e: AiError) { if (e.code !in listOf(400, 404, 409, 410)) throw e }
        if (run.isNullOrEmpty()) {
            val made = read(call(a.service, "${a.base}/agents", a.key, prompt(true).put("model", JSONObject().put("id", a.model)), line))
            agent = made.getJSONObject("agent").getString("id"); run = made.getJSONObject("run").getString("id")
            ear.thread(agent)
        }
        var any = false
        var note: String? = null
        line.hold { read(call(a.service, "${a.base}/agents/$agent/runs/$run/cancel", a.key, JSONObject(), Line())) }
        events(call(a.service, "${a.base}/agents/$agent/runs/$run/stream", a.key, null, null, true), line) { name, o ->
            when (name) {
                "assistant" -> { any = true; ear.text(o.optString("text")) }
                "thinking" -> ear.doing(THINKING)
                "tool_call" -> ear.doing("Using ${o.optString("name").replace('_', ' ').ifEmpty { "a tool" }}")
                "result" -> {
                    if (!any) ear.text(o.optString("text"))
                    when (o.optString("status")) { "CANCELLED" -> note = "Cursor stopped this run"; "ERROR", "FAILED" -> note = "Cursor couldn't finish this"; "EXPIRED" -> note = "Cursor took too long" }
                }
                "error" -> throw AiError(words(a.service, o, a.key))
            }
        }
        return note
    }

    // ---- TypingMind's agents, which answer in one go

    private fun agent(a: Asking, ear: Ear, line: Line): String? {
        val list = JSONArray()
        // It takes pictures by address only, so just the words go.
        for (t in a.turns) list.put(JSONObject().put("role", if (t.mine) "user" else "assistant").put("content", t.text))
        ear.doing("Waiting for the whole answer")
        val o = read(call(a.service, "${a.base}/api/v2/agents/${java.net.URLEncoder.encode(a.model, "UTF-8")}/chat", a.key, JSONObject().put("messages", list), line))
        for (m in o.list("messages")) if (m.optString("role") == "assistant") {
            val c = m.opt("content")
            ear.text(if (c is JSONArray) c.objects().joinToString("") { it.optString("text") } else m.say("content").let { if (it.isEmpty()) "" else "$it\n\n" })
        }
        return null
    }

    // ---- the network

    private const val CUT = "This answer was cut off because it got too long"
    private const val SEARCHING = "Searching the web"
    private const val THINKING = "Thinking"

    /** Some models refuse a tool or a setting that others take. Those are left out, and the question is asked once more. */
    private fun willing(a: Asking, body: JSONObject, line: Line, go: (JSONObject) -> Unit): String? {
        var note: String? = null
        for (n in 0..2) try { go(body); return note } catch (e: AiError) {
            val m = e.message.orEmpty().lowercase()
            if (line.cut || e.code !in listOf(400, 404, 422)) throw e
            if (body.has("tools") && Regex("tool|search|ground|function").containsMatchIn(m)) { body.remove("tools"); note = "This model can't search the web, so it answered from memory" }
            else if (body.has("store") && m.contains("store")) body.remove("store")
            else throw e
        }
        throw AiError("${a.service.title} couldn't answer that")
    }

    private fun stream(s: Service, url: String, key: String, body: JSONObject, line: Line, on: (String, JSONObject) -> Unit) = events(call(s, url, key, body, line, true), line, on)

    /** Reads a stream of server-sent events. A server that answers in one piece instead is read as one event without a name. */
    private fun events(c: HttpURLConnection, line: Line, on: (String, JSONObject) -> Unit) {
        try {
            if (c.contentType?.contains("json") == true) { on("", JSONObject(c.inputStream.bufferedReader().use { it.readText() })); return }
            c.inputStream.bufferedReader().use { r ->
                var name = ""
                val data = StringBuilder()
                fun send() {
                    val d = data.toString(); data.setLength(0); val n = name; name = ""
                    if (d.isBlank() || d.trim() == "[DONE]") return
                    on(n, try { JSONObject(d) } catch (_: org.json.JSONException) { return })
                }
                while (!line.cut) {
                    val l = r.readLine() ?: break
                    if (l.isEmpty()) send()
                    else if (l.startsWith("data:")) { if (data.isNotEmpty()) data.append('\n'); data.append(l.substring(5).trimStart()) }
                    else if (l.startsWith("event:")) name = l.substring(6).trim()
                }
                if (!line.cut) send()
            }
        } finally { c.disconnect() }
    }

    private fun json(s: Service, url: String, key: String, line: Line) = read(call(s, url, key, null, line))
    private fun read(c: HttpURLConnection): JSONObject = try {
        val t = c.inputStream.bufferedReader().use { it.readText() }
        try { if (t.isBlank()) JSONObject() else JSONObject(t) } catch (_: org.json.JSONException) { throw AiError("That address didn't answer like an AI service") }
    } finally { c.disconnect() }

    /** Sends a request and checks that it was accepted. Without a [body] it is a GET. */
    private fun call(s: Service, url: String, key: String, body: JSONObject?, line: Line?, sse: Boolean = false): HttpURLConnection {
        if (!allowed(url)) throw AiError("Tiffin only uses http for a server in your own network. Use https")
        val c = URL(url).openConnection() as HttpURLConnection
        line?.hold { c.disconnect() }
        c.connectTimeout = 15_000
        // Models that think first can stay silent for minutes.
        c.readTimeout = if (body == null && !sse) 20_000 else 600_000
        // A key never follows a redirect to another address.
        c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", "Tiffin/1.0")
        c.setRequestProperty("Accept", if (sse) "text/event-stream" else "application/json")
        if (key.isNotEmpty()) when (s.wire) {
            Wire.GEMINI -> c.setRequestProperty("x-goog-api-key", key)
            Wire.AGENT -> c.setRequestProperty("X-API-KEY", key)
            else -> c.setRequestProperty("Authorization", "Bearer $key")
        }
        if (body != null) {
            val b = body.toString().toByteArray()
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setFixedLengthStreamingMode(b.size)
            c.outputStream.use { it.write(b) }
        }
        val code = c.responseCode
        if (code in 200..299) return c
        val t = try { c.errorStream?.bufferedReader()?.use { it.readText().take(20_000) } ?: "" } catch (_: IOException) { "" }
        c.disconnect()
        throw refused(s, code, t, key)
    }

    /** Keys and questions go over plain http only to the phone itself or the network it is in. */
    fun allowed(url: String): Boolean {
        if (url.startsWith("https://")) return true
        val h = try { if (!url.startsWith("http://")) return false; java.net.URI(url).host ?: return false } catch (_: Exception) { return false }
        if (h == "localhost" || h.endsWith(".local") || h == "[::1]") return true
        val n = h.split('.').map { it.toIntOrNull() ?: return false }
        return n.size == 4 && n.all { it in 0..255 } && (n[0] == 10 || n[0] == 127 || n[0] == 192 && n[1] == 168 || n[0] == 172 && n[1] in 16..31 || n[0] == 100 && n[1] in 64..127)
    }

    fun refused(s: Service, code: Int, body: String, key: String): AiError {
        val o = try { JSONObject(body) } catch (_: Exception) { try { JSONArray(body).optJSONObject(0) } catch (_: Exception) { null } }
        val e = o?.optJSONObject("error") ?: o
        val said = detail(e, key)
        val l = (said + " " + body.take(2000)).lowercase()
        return AiError(when {
            code == 401 || l.contains("api key not valid") || l.contains("incorrect api key") || l.contains("invalid_api_key") -> "Your ${s.title} key wasn't accepted. Check it in AI services"
            code == 402 || l.contains("insufficient_quota") || l.contains("credit balance") || l.contains("insufficient credits") -> "Your ${s.title} account is out of credit"
            code == 429 -> "Too many requests to ${s.called}, or your limit is used up. Try again in a moment"
            code in 300..399 -> "${s.title} sent this somewhere else, so Tiffin stopped"
            code >= 500 -> "${s.title} $BUSY"
            said.isNotEmpty() -> "${s.title}: $said"
            code == 403 -> "Your ${s.title} key isn't allowed to do this"
            else -> "${s.title} couldn't answer that (error $code)"
        }, code)
    }

    private fun words(s: Service, e: JSONObject, key: String) = detail(e, key).let { if (it.isEmpty()) "${s.title} couldn't finish this answer" else if (it.contains("overloaded", true)) "${s.title} $BUSY" else "${s.title}: $it" }

    /** What the service says went wrong, in one short line and without the key. */
    private fun detail(e: JSONObject?, key: String): String {
        if (e == null) return ""
        var s = e.say("message").ifEmpty { e.opt("error") as? String ?: "" }.ifEmpty { e.opt("detail") as? String ?: "" }
        if (key.length > 5) s = s.replace(key, "…")
        return s.replace(Regex("\\s+"), " ").trim().take(220)
    }

    private fun source(o: JSONObject, ear: Ear) {
        val u = o.say("url")
        if (u.startsWith("http")) ear.source(Source(o.say("title").trim(), u))
    }

    fun JSONObject.list(k: String): List<JSONObject> = optJSONArray(k)?.objects() ?: emptyList()
    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
    /** A string, where JSON's null counts as empty. */
    private fun JSONObject.say(k: String): String = if (isNull(k)) "" else opt(k) as? String ?: ""
}
