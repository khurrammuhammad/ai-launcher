package app.tiffin.launcher

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** Something added to a question. [file] is its name in Tiffin's own storage: a picture, a PDF, or the words that were in it. */
class Doc(val kind: Piece.Kind, val name: String, val file: String, val note: String = "")

/** What one model said to one question. */
class Answer(val by: Pick) {
    var text = ""
    /** What went wrong or is missing. */
    var note: String? = null
    var sources: List<Source> = emptyList()
    /** The user went on from this one, so the others hear this as what was said. */
    var picked = false
    var took = 0L
    /** What the model is busy with, or null when it has finished. */
    var doing: String? = null
    val live get() = doing != null
}

/** A question and every answer to it. [sent] is what the models get when that is more than what the user sees. */
class Turn(val text: String, val docs: List<Doc> = emptyList(), val sent: String? = null) { val answers = ArrayList<Answer>() }

/** A conversation with one or more models. */
class Talk(val id: String, var title: String = "", val made: Long = System.currentTimeMillis()) {
    var used = made
    var pinned = false
    /** Who answers the next question. */
    var members: List<Pick> = emptyList()
    val turns = ArrayList<Turn>()
    /** The conversation as a service knows it itself, by model. */
    val threads = HashMap<String, String>()

    fun toJson(): JSONObject = JSONObject().put("id", id).put("t", title).put("a", made).put("u", used).put("p", pinned).put("m", Pick.json(members))
        .put("th", JSONObject(threads as Map<*, *>))
        .put("q", JSONArray().also { q -> for (t in turns) q.put(JSONObject().put("x", t.text).putOpt("s", t.sent)
            .put("d", JSONArray().also { d -> t.docs.forEach { d.put(JSONObject().put("k", it.kind.name).put("n", it.name).put("f", it.file).put("o", it.note)) } })
            .put("a", JSONArray().also { a -> t.answers.forEach { n -> a.put(JSONObject().put("m", n.by.toJson()).put("x", n.text).putOpt("o", if (n.live) UNFINISHED else n.note).put("p", n.picked).put("ms", n.took)
                .put("r", JSONArray().also { r -> n.sources.forEach { r.put(JSONObject().put("t", it.title).put("u", it.url)) } })) } })) })

    /**
     * The conversation up to and including question [upTo], as [who] should hear it. Its own answers come first, unless the
     * user went on from another one. Everyone gets plain words, so any model can carry on what another began.
     */
    fun heard(upTo: Int, who: Pick, docs: (Doc) -> List<Piece>): List<Said> {
        val out = ArrayList<Said>()
        var mine = ArrayList<Piece>()
        for (i in 0..upTo) {
            val t = turns[i]
            t.docs.forEach { mine.addAll(docs(it)) }
            (t.sent ?: t.text).let { if (it.isNotBlank()) mine.add(Piece(Piece.Kind.TEXT, it)) }
            if (i == upTo) break
            val a = t.answers.firstOrNull { it.picked && it.text.isNotBlank() } ?: t.answers.firstOrNull { it.by == who && it.text.isNotBlank() } ?: t.answers.firstOrNull { it.text.isNotBlank() } ?: continue
            out.add(Said(true, mine)); out.add(Said(false, a.text)); mine = ArrayList()
        }
        return out + Said(true, mine)
    }

    /** Everything as text, to send somewhere else. */
    fun script() = turns.joinToString("\n\n") { t -> "## ${t.text}\n\n" + t.answers.filter { it.text.isNotBlank() }.joinToString("\n\n") { "**${it.by.name}**\n\n${it.text}" } }

    companion object {
        const val UNFINISHED = "This answer was interrupted"
        fun from(o: JSONObject): Talk = Talk(o.getString("id"), o.optString("t"), o.optLong("a")).apply {
            used = o.optLong("u"); pinned = o.optBoolean("p"); members = Pick.list(o.optJSONArray("m")?.toString())
            o.optJSONObject("th")?.let { h -> h.keys().forEach { threads[it] = h.getString(it) } }
            val q = o.getJSONArray("q")
            for (i in 0 until q.length()) {
                val t = q.getJSONObject(i); val d = t.getJSONArray("d"); val a = t.getJSONArray("a")
                turns.add(Turn(t.getString("x"), List(d.length()) { d.getJSONObject(it).let { x -> Doc(Piece.Kind.valueOf(x.getString("k")), x.getString("n"), x.getString("f"), x.optString("o")) } }, if (t.has("s")) t.getString("s") else null).also { n ->
                    for (j in 0 until a.length()) a.getJSONObject(j).let { x -> n.answers.add(Answer(Pick.from(x.getJSONObject("m"))).apply {
                        text = x.getString("x"); note = if (x.has("o")) x.getString("o") else null; picked = x.optBoolean("p"); took = x.optLong("ms")
                        sources = x.getJSONArray("r").let { r -> List(r.length()) { r.getJSONObject(it).let { s -> Source(s.getString("t"), s.getString("u")) } } }
                    }) }
                })
            }
        }

        /** The question that gets one answer out of several. */
        fun merge(t: Turn): String = "Several AI models answered my last question. Combine their answers into one better answer: keep what they agree on, settle or point out where they disagree, and leave out anything wrong or repeated. " +
            "Write it as a direct answer to the question, and end with one short line on where they differed, if they did.\n\nThe question:\n${t.sent ?: t.text}\n\n" +
            t.answers.filter { it.text.isNotBlank() }.joinToString("\n\n") { "Answer from ${it.by.name}:\n${it.text}" }
    }
}

/** A line in the history. */
class TalkHead(val id: String, val title: String, val used: Long, val pinned: Boolean, val peek: String, val who: String)

/** The saved conversations: a file for each, and a list of them. They stay on this phone and out of backups. Main thread only, except where it says so. */
object Talks {
    private val io = Executors.newSingleThreadExecutor()
    private val ui by lazy { Handler(Looper.getMainLooper()) }
    private var read = false
    private val open = HashMap<String, Talk>()
    var heads: List<TalkHead> = emptyList()
        private set
    /** Told when the list has changed. */
    var onChange: (() -> Unit)? = null

    private fun dir(ctx: Context) = File(ctx.filesDir, "talks").apply { mkdirs() }
    fun files(ctx: Context) = File(dir(ctx), "files").apply { mkdirs() }
    private fun file(ctx: Context, id: String) = File(dir(ctx), "$id.json")

    /** Reads the list, once. */
    fun load(ctx: Context) {
        if (read) return
        read = true
        val app = ctx.applicationContext
        io.execute {
            val d = dir(app)
            d.listFiles { f -> f.name.endsWith(".gone") }?.forEach { it.delete() }
            val used = HashSet<String>(); val name = Regex("\"f\":\"([^\"]+)\"")
            val all = (d.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray()).mapNotNull { f -> try { val s = f.readText(); name.findAll(s).forEach { used.add(it.groupValues[1]) }; headOf(Talk.from(JSONObject(s))) } catch (_: Exception) { null } }
            // What was added to a question that was never asked, or to a chat that is gone
            files(app).listFiles()?.forEach { if (it.name !in used && System.currentTimeMillis() - it.lastModified() > 600_000L) it.delete() }
            ui.post { heads = sort(all + heads.filter { h -> all.none { it.id == h.id } }); onChange?.invoke() }
        }
    }

    private fun sort(l: List<TalkHead>) = l.sortedWith(compareByDescending<TalkHead> { it.pinned }.thenByDescending { it.used })
    private fun headOf(t: Talk) = TalkHead(t.id, t.title, t.used, t.pinned,
        t.turns.lastOrNull()?.answers?.firstOrNull { it.text.isNotBlank() }?.text?.take(300)?.replace(Regex("[#*`>|\\s]+"), " ")?.trim()?.take(120) ?: "",
        t.turns.flatMap { q -> q.answers.map { it.by.name } }.distinct().joinToString(", "))

    fun create() = Talk(java.util.UUID.randomUUID().toString().take(13))

    fun save(ctx: Context, store: Store, t: Talk) {
        if (!store.aiKeep || t.turns.isEmpty()) return
        open[t.id] = t
        heads = sort(heads.filter { it.id != t.id } + headOf(t))
        val s = t.toJson().toString().toByteArray(); val app = ctx.applicationContext
        io.execute { val f = AtomicFile(file(app, t.id)); try { val w = f.startWrite(); try { w.write(s); f.finishWrite(w) } catch (e: Exception) { f.failWrite(w) } } catch (_: Exception) {} }
        onChange?.invoke()
    }

    fun get(ctx: Context, id: String, done: (Talk?) -> Unit) {
        open[id]?.let { done(it); return }
        val app = ctx.applicationContext
        io.execute { val t = try { Talk.from(JSONObject(file(app, id).readText())) } catch (_: Exception) { null }; ui.post { done(open[id] ?: t?.also { open[id] = it }) } }
    }

    /** Takes a chat away. The returned call brings it back, until the next start. */
    fun delete(ctx: Context, id: String): () -> Unit {
        val app = ctx.applicationContext
        val h = heads.find { it.id == id }
        open[id]?.let { Runs.stop(it) }
        heads = heads.filter { it.id != id }
        val f = file(app, id); val gone = File(dir(app), "$id.gone")
        io.execute { f.renameTo(gone) }
        onChange?.invoke()
        return { io.execute { gone.renameTo(f) }; if (h != null) { heads = sort(heads + h); onChange?.invoke() } }
    }

    fun deleteAll(ctx: Context) {
        val app = ctx.applicationContext
        open.values.forEach { Runs.stop(it) }; open.clear(); heads = emptyList()
        io.execute { dir(app).deleteRecursively() }
        onChange?.invoke()
    }

    /** The chats with [q] anywhere in them. */
    fun search(ctx: Context, q: String, done: (List<TalkHead>) -> Unit) {
        val app = ctx.applicationContext; val all = heads
        val want = JSONObject.quote(q).drop(1).dropLast(1)
        io.execute { val hit = all.filter { it.title.contains(q, true) || try { file(app, it.id).readText().contains(want, true) } catch (_: Exception) { false } }; ui.post { done(hit) } }
    }
}

/** Answers on their way. They belong to the app and not to the page, so they go on when the page is closed. */
object Runs {
    private const val SYSTEM = "You are answering inside a chat on a phone, on a narrow screen. Lead with the answer and keep it short unless the user asks for depth. " +
        "Use Markdown: short paragraphs, lists, bold, headings and code blocks. Keep tables to three narrow columns or fewer. Don't use LaTeX or HTML, because the chat can't show them."
    private val lines = HashMap<Answer, Line>()
    private val ui by lazy { Handler(Looper.getMainLooper()) }
    /** Told on the main thread when an answer has grown, and when it has ended. */
    var onChange: ((Talk, Answer) -> Unit)? = null

    fun busy(t: Talk) = t.turns.any { q -> q.answers.any { it.live } }
    fun stop(a: Answer) { lines[a]?.stop() }
    fun stop(t: Talk) = t.turns.forEach { q -> q.answers.forEach { if (it.live) stop(it) } }

    /** Has [answer]'s model answer the question it belongs to. [again] is for a second try. */
    fun start(ctx: Context, store: Store, talk: Talk, answer: Answer, again: Boolean = false) {
        val app = ctx.applicationContext
        val at = talk.turns.indexOfFirst { answer in it.answers }
        val s = answer.by.service ?: return
        stop(answer)
        answer.text = ""; answer.note = null; answer.sources = emptyList(); answer.took = 0; answer.doing = "Thinking"
        val line = Line(); lines[answer] = line
        val key = if (s == Service.OWN) ApiKey.read(store, s) ?: "" else ApiKey.read(store, s)
        val m = Models.find(store, answer.by)
        val base = Models.base(store, s); val web = store.aiWeb || s == Service.PERPLEXITY
        // An agent only knows what it was asked itself. After a detour through another model it starts again, with everything said so far.
        val prev = talk.turns.getOrNull(at - 1)?.answers
        val follows = !again && prev != null && prev.any { it.by == answer.by && it.text.isNotBlank() } && prev.none { it.picked && it.by != answer.by }
        val thread = if (follows) talk.threads[answer.by.key] ?: "" else ""
        // The turns are only changed on this thread, so the other one gets a copy.
        val copy = Talk(talk.id).apply { talk.turns.take(at + 1).forEach { t -> turns.add(Turn(t.text, t.docs, t.sent).also { c -> t.answers.forEach { a -> c.answers.add(Answer(a.by).apply { text = a.text; picked = a.picked }) } }) } }
        val began = System.currentTimeMillis()
        Thread {
            val text = StringBuilder(); val from = LinkedHashMap<String, Source>()
            var note: String? = null; var shown = 0L; var doing = "Thinking"
            fun push(force: Boolean = false) {
                val now = System.nanoTime() / 1_000_000
                if (!force && now - shown < 80) return
                shown = now
                val t = text.toString(); val d = doing; val r = from.values.toList()
                ui.post { if (lines[answer] === line) { answer.text = t; answer.doing = d; answer.sources = r; onChange?.invoke(talk, answer) } }
            }
            val ear = object : Ear {
                override fun text(s: String) { if (s.isEmpty()) return; text.append(s); doing = "Writing"; push() }
                override fun doing(s: String) { if (doing != s) { doing = s; push(true) } }
                override fun source(s: Source) { if (from.size < 40) from.putIfAbsent(s.url, s) }
                override fun thread(id: String) { ui.post { talk.threads[answer.by.key] = id } }
            }
            try {
                if (key == null) throw AiError("Your ${s.title} key is missing. Add it in AI services")
                val left = LinkedHashSet<String>()
                val said = copy.heard(at, answer.by) { d -> Attach.pieces(app, d, s, m, left) }
                val a = Asking(s, key, base, answer.by.id, said, SYSTEM, web, thread, m?.out ?: 0L)
                note = if (s == Service.CLAUDE) Claude.ask(a, ear, line) else Wires.ask(a, ear, line)
                note = listOfNotNull(note, *left.toTypedArray()).joinToString(". ").ifEmpty { null }
            } catch (e: OutOfMemoryError) { note = "The files in this chat are too big for this phone" }
            catch (e: Exception) { note = if (text.isNotEmpty() && e !is AiError) "The connection was lost, so this answer isn't finished" else Models.explain(s, e) }
            val t = text.toString().trim(); val r = from.values.toList(); val n = note
            ui.post {
                if (lines[answer] !== line) return@post
                lines.remove(answer)
                answer.text = t; answer.sources = r; answer.doing = null; answer.took = System.currentTimeMillis() - began
                answer.note = if (line.cut) "Stopped" else n ?: if (t.isEmpty()) "${s.title} sent an empty answer. Try again" else null
                Talks.save(app, store, talk)
                onChange?.invoke(talk, answer)
            }
        }.start()
    }
}
