package app.tiffin.launcher

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** A prompt kept for later. {clipboard} in the text is swapped for what was copied last. The [pinned] ones are under the box on the Ask AI page. */
class SavedPrompt(val title: String, val text: String, val pinned: Boolean = false)

/** One line of the reading list on the AI page. */
class Story(val title: String, val sub: String, val url: String)

/** The AI apps on this phone, and handing them a prompt. */
object Assistants {
    /** Chat sites that take a prompt in the address, for apps that don't accept shared text. */
    private val sites = mapOf(
        "com.anthropic.claude" to "https://claude.ai/new?q=", "com.openai.chatgpt" to "https://chatgpt.com/?q=",
        "ai.perplexity.app.android" to "https://www.perplexity.ai/search?q=", "ai.x.grok" to "https://grok.com/?q=",
    )

    /** Everything on the AI shelf: the user's choice first, then the ones that take a prompt, then by use. */
    fun all(ctx: Context, store: Store, model: ShelfModel): List<AppEntry> {
        val on = AppRepo.visible(store).filter { model.shelfOf(it) == Categories.AI }
        return on.sortedWith(compareBy<AppEntry>({ it.key != store.aiApp }, { !takesText(ctx, it) }).thenByDescending { store.launchCount(it.pkg) }.thenBy { it.label.lowercase() })
    }

    fun chosen(ctx: Context, store: Store, model: ShelfModel): AppEntry? = all(ctx, store, model).firstOrNull()

    private fun share(e: AppEntry, s: String) = Intent(Intent.ACTION_SEND).setType("text/plain").setPackage(e.pkg).putExtra(Intent.EXTRA_TEXT, s)

    fun takesText(ctx: Context, e: AppEntry) = !e.work && share(e, "").resolveActivity(ctx.packageManager) != null

    /** Opens the app with the prompt filled in. When it can't take one, the prompt is copied so it can be pasted. */
    fun send(act: HomeActivity, e: AppEntry, prompt: String) {
        act.store.bumpLaunch(e.pkg)
        val s = prompt.trim()
        if (s.isEmpty()) { AppRepo.launch(act, e, null); return }
        act.store.addRecentPrompt(s)
        if (takesText(act, e)) try { act.startActivity(share(e, s).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: Exception) {}
        if (!e.work) sites[e.pkg]?.let { u ->
            try { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u + Uri.encode(s))).setPackage(e.pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: Exception) {}
        }
        act.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Prompt", s))
        act.toast("Prompt copied. Paste it in ${e.label}")
        AppRepo.launch(act, e, null)
    }

    /** Puts what was copied last where a saved prompt asks for it. */
    fun fill(ctx: Context, s: String): String {
        if (!s.contains("{clipboard}")) return s
        val clip = ctx.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString() ?: ""
        return s.replace("{clipboard}", clip)
    }

    // ---- reading list

    /** Today's papers from Hugging Face and the AI stories people are discussing on Hacker News. Call it off the main thread. */
    fun stories(): List<Story> {
        val papers = try {
            val a = JSONArray(Net.get("https://huggingface.co/api/daily_papers?limit=20"))
            List(a.length()) { a.getJSONObject(it).getJSONObject("paper") }.sortedByDescending { it.optInt("upvotes") }.take(5)
                .map { Story(it.getString("title").replace(Regex("\\s+"), " "), "Paper  ·  ${it.optInt("upvotes")} upvotes", "https://huggingface.co/papers/${Uri.encode(it.getString("id"))}") }
        } catch (_: Exception) { emptyList() }
        val news = try {
            val since = System.currentTimeMillis() / 1000 - 3 * 86_400
            val words = Uri.encode("AI LLM Claude OpenAI Gemini agents")
            val a = JSONObject(Net.get("https://hn.algolia.com/api/v1/search?tags=story&query=$words&optionalWords=$words&hitsPerPage=40&numericFilters=" + Uri.encode("created_at_i>$since,points>40"))).getJSONArray("hits")
            List(a.length()) { a.getJSONObject(it) }.sortedByDescending { it.optInt("points") }.take(6).map {
                val url = it.optString("url").takeIf { u -> u.startsWith("http") } ?: "https://news.ycombinator.com/item?id=${it.getString("objectID")}"
                Story(it.getString("title"), "${Uri.parse(url).host?.removePrefix("www.")}  ·  ${it.optInt("points")} points", url)
            }
        } catch (_: Exception) { emptyList() }
        return (0 until maxOf(papers.size, news.size)).flatMap { listOfNotNull(news.getOrNull(it), papers.getOrNull(it)) }
    }
}

// ---- what the AI page remembers

/** Key of the assistant prompts go to. */
var Store.aiApp: String?
    get() = sp.getString("aiApp", null)
    set(v) = sp.edit().putString("aiApp", v).apply()
var Store.aiReading: Boolean
    get() = sp.getBoolean("aiReading", true)
    set(v) = sp.edit().putBoolean("aiReading", v).apply()
var Store.prompts: List<SavedPrompt>
    get() = try {
        val a = JSONArray(sp.getString("prompts", null) ?: throw NoSuchElementException())
        List(a.length()) { a.getJSONObject(it).let { o -> SavedPrompt(o.getString("t"), o.getString("p"), o.optBoolean("k")) } }
    } catch (_: Exception) { STARTERS }
    set(v) = sp.edit().putString("prompts", JSONArray().also { a -> v.forEach { a.put(JSONObject().put("t", it.title).put("p", it.text).apply { if (it.pinned) put("k", true) }) } }.toString()).apply()
val Store.recentPrompts: List<String>
    get() = try { JSONArray(sp.getString("recentPrompts", "[]")).let { a -> List(a.length()) { a.getString(it) } } } catch (_: Exception) { emptyList() }
fun Store.addRecentPrompt(s: String) = sp.edit().putString("recentPrompts", JSONArray((listOf(s) + recentPrompts.filter { it != s }).take(5)).toString()).apply()
fun Store.clearRecentPrompts() = sp.edit().remove("recentPrompts").apply()
var Store.stories: List<Story>
    get() = try { JSONArray(sp.getString("feed", "[]")).let { a -> List(a.length()) { a.getJSONObject(it).let { o -> Story(o.getString("t"), o.getString("s"), o.getString("u")) } } } } catch (_: Exception) { emptyList() }
    set(v) = sp.edit().putString("feed", JSONArray().also { a -> v.forEach { a.put(JSONObject().put("t", it.title).put("s", it.sub).put("u", it.url)) } }.toString()).putLong("feedTs", System.currentTimeMillis()).apply()

private val STARTERS = listOf(
    SavedPrompt("Summarise what I copied", "Summarise this in five bullet points, then give me the one thing I should remember:\n\n{clipboard}"),
    SavedPrompt("Improve this prompt", "Act as a prompt engineer. Point out what is vague in this prompt, then rewrite it to be clearer and easier to evaluate:\n\n{clipboard}"),
    SavedPrompt("Explain this code", "Explain what this code does, step by step, and list any bugs or edge cases you see:\n\n{clipboard}"),
    SavedPrompt("Review a paper", "Give me the problem, method, key results, limitations and what I could reuse from this paper:\n\n{clipboard}"),
)
