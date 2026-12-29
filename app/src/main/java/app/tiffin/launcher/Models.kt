package app.tiffin.launcher

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The user's own API keys, one for each service. They are encrypted with a key that never leaves this phone's Keystore, so a copy of the settings is no use. */
object ApiKey {
    const val PREF = "aiKey"
    private const val ALIAS = "tiffin-ai"

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private fun pref(s: Service) = if (s == Service.CLAUDE) PREF else "$PREF.${s.id}"
    fun isSet(store: Store, s: Service) = store.sp.contains(pref(s))

    fun save(store: Store, s: Service, key: String) = seal(store, pref(s), key)
    fun read(store: Store, s: Service): String? = open(store, pref(s))

    /** Writes [words] encrypted under [name], and is only done once they are on disk. */
    fun seal(store: Store, name: String, words: String) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secret()) }
        store.sp.edit().putString(name, Base64.encodeToString(c.iv + c.doFinal(words.toByteArray()), Base64.NO_WRAP)).commit()
    }

    fun open(store: Store, name: String): String? = try {
        val b = Base64.decode(store.sp.getString(name, null)!!, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, b, 0, 12)) }
        String(c.doFinal(b, 12, b.size - 12))
    } catch (_: Exception) { null }

    fun clear(store: Store, s: Service) { store.sp.edit().remove(pref(s)).apply() }
}

/** A chosen model. The name is kept with it, so it can be shown before the lists are read. */
class Pick(val key: String, val name: String) {
    val service get() = Service.of(key.substringBefore('|'))
    val id get() = key.substringAfter('|')
    fun toJson(): JSONObject = JSONObject().put("k", key).put("n", name)
    override fun equals(other: Any?) = other is Pick && other.key == key
    override fun hashCode() = key.hashCode()

    companion object {
        fun from(o: JSONObject) = Pick(o.getString("k"), o.getString("n"))
        fun list(s: String?): List<Pick> = try { JSONArray(s ?: "[]").let { a -> List(a.length()) { from(a.getJSONObject(it)) } } } catch (_: Exception) { emptyList() }
        fun json(l: List<Pick>) = JSONArray().also { a -> l.forEach { a.put(it.toJson()) } }
    }
}

/** The models that answer the next new chat. */
var Store.aiPicks: List<Pick>
    get() = Pick.list(sp.getString("aiPicks", null)).ifEmpty { listOfNotNull(sp.getString("aiModel", null)?.let { Pick("claude|$it", Models.pretty(it)) }) }.filter { it.service?.let { s -> Models.on(this, s) } == true }
    set(v) = sp.edit().putString("aiPicks", Pick.json(v).toString()).apply()
/** The model behind Create with Tiffin and the wallpaper studio. Without a choice it is the first that answers chats. */
var Store.aiMaker: Pick?
    get() = Pick.list("[${sp.getString("aiMaker", null) ?: ""}]").firstOrNull()?.takeIf { it.service?.let { s -> Models.on(this, s) } == true } ?: (aiPicks + Models.defaults(this)).firstOrNull { it.service?.wire?.let { w -> w != Wire.CURSOR && w != Wire.AGENT && w != Wire.GRAPH } == true }
    set(v) = sp.edit().apply { if (v == null) remove("aiMaker") else putString("aiMaker", v.toJson().toString()) }.apply()
var Store.aiStars: Set<String>
    get() = sp.getStringSet("aiStars", null) ?: emptySet()
    set(v) = sp.edit().putStringSet("aiStars", v).apply()
/** Whether an AI may see the names of the apps on this phone when it makes something. Off until the user says so, and never copied to another phone. */
var Store.aiApps: Boolean
    get() = sp.getBoolean("aiApps", false)
    set(v) = sp.edit().putBoolean("aiApps", v).apply()
/** On until the user switches it off. It has a new name since it was off to begin with. */
var Store.aiWeb: Boolean
    get() = sp.getBoolean("aiSearch", true)
    set(v) = sp.edit().putBoolean("aiSearch", v).apply()
/** Uses the signed-in ChatGPT plan rather than the key, when there are both. */
var Store.aiPlan: Boolean
    get() = sp.getBoolean("aiPlan", true)
    set(v) = sp.edit().putBoolean("aiPlan", v).apply()
/** The service whose page the next question opens in, chosen in place of a model. */
var Store.aiSheet: Service?
    get() = sp.getString("aiSheet", null)?.let { Service.of(it) }?.takeIf { it in Sites.picks }
    set(v) = sp.edit().apply { if (v == null) remove("aiSheet") else putString("aiSheet", v.id) }.apply()
var Store.aiKeep: Boolean
    get() = sp.getBoolean("aiKeep", true)
    set(v) = sp.edit().putBoolean("aiKeep", v).apply()
/** The address of the user's own server. Never restored from a backup: a changed address would be sent the key. */
var Store.aiOwn: String
    get() = sp.getString("aiOwn", null) ?: ""
    set(v) = sp.edit().putString("aiOwn", v).apply()
var Store.aiEurope: Boolean
    get() = sp.getBoolean("aiEurope", false)
    set(v) = sp.edit().putBoolean("aiEurope", v).apply()
/** TypingMind has no list of agents to ask for, so the user names theirs. */
var Store.aiAgents: List<Pick>
    get() = Pick.list(sp.getString("aiAgents", null))
    set(v) = sp.edit().putString("aiAgents", Pick.json(v).toString()).apply()

/** What each service offers right now. The lists are asked for again when they get old, and kept in a file in between. */
object Models {
    private class Shelf(val at: Long, val list: List<LiveModel>, val seen: Map<String, Long>)
    private const val WEEK = 7 * 86_400_000L
    private val shelves = HashMap<Service, Shelf>()
    private val asking = HashSet<Service>()
    private val io = Executors.newCachedThreadPool()
    private val ui by lazy { Handler(Looper.getMainLooper()) }
    /** Why the last try failed, for each service. */
    val trouble = HashMap<Service, String>()
    /** Called on the main thread when a list has changed or a try has ended. */
    val watchers = LinkedHashSet<() -> Unit>()

    fun on(store: Store, s: Service) = when (s) { Service.OWN -> store.aiOwn.isNotEmpty(); Service.TYPINGMIND -> ApiKey.isSet(store, s) && store.aiAgents.isNotEmpty(); Service.COPILOT -> Accounts.on(store, s); else -> ApiKey.isSet(store, s) || Accounts.on(store, s) }
    fun connected(store: Store) = Service.entries.filter { on(store, it) }
    fun base(store: Store, s: Service) = when (s) { Service.OWN -> store.aiOwn; Service.TYPINGMIND -> if (store.aiEurope) "https://api.eu.typingmind.com" else s.base; else -> s.base }

    fun of(store: Store, s: Service): List<LiveModel> = if (s == Service.TYPINGMIND) store.aiAgents.map { LiveModel(s, it.id, it.name, 0, false, false) } else shelves[s]?.list ?: emptyList()
    fun find(store: Store, p: Pick): LiveModel? = p.service?.let { s -> of(store, s).find { it.id == p.id } }
    fun fresh(m: LiveModel) = System.currentTimeMillis() - (shelves[m.service]?.seen?.get(m.id) ?: 0L) < WEEK
    fun busy() = asking.isNotEmpty()
    fun busy(s: Service) = s in asking
    /** When the oldest of the lists in use was asked for, or 0. */
    fun updated(store: Store) = connected(store).filter { it != Service.TYPINGMIND }.minOfOrNull { shelves[it]?.at ?: 0L } ?: 0L

    private fun file(ctx: Context, s: Service) = File(File(ctx.filesDir, "models").apply { mkdirs() }, "${s.id}.json")

    /** Reads the kept lists, then asks again for each one older than [age]. */
    fun refresh(ctx: Context, store: Store, age: Long) {
        val app = ctx.applicationContext
        for (s in connected(store)) {
            if (s == Service.TYPINGMIND || s in asking) continue
            val had = shelves[s]
            if (had != null && System.currentTimeMillis() - had.at < age) continue
            asking.add(s)
            io.execute {
                val kept = had ?: load(app, s)
                if (had == null && kept != null) ui.post { if (shelves[s] == null) { shelves[s] = kept; tell() } }
                if (kept != null && System.currentTimeMillis() - kept.at < age) { ui.post { asking.remove(s); tell() }; return@execute }
                val err = try { val p = Accounts.pass(store, s); fetch(app, store, s, p.key, base(store, s), kept, p.plan); null } catch (e: Exception) { e }
                ui.post { asking.remove(s); if (err == null) trouble.remove(s) else trouble[s] = explain(s, err); tell() }
            }
        }
        tell()
    }

    /** Asks for the list with a key that isn't saved yet, which also shows whether the key works. */
    fun check(ctx: Context, store: Store, s: Service, key: String, base: String, done: (Exception?) -> Unit) {
        val app = ctx.applicationContext
        io.execute {
            val err = try { if (s != Service.TYPINGMIND) fetch(app, store, s, key, base, null); null } catch (e: Exception) { e }
            ui.post { if (err == null) trouble.remove(s); done(err); tell() }
        }
    }

    private fun fetch(app: Context, store: Store, s: Service, key: String, base: String, had: Shelf?, plan: Boolean = false) {
        val list = if (s == Service.CLAUDE) Claude.models(key) else Wires.models(s, key, base, plan)
        if (list.isEmpty()) throw AiError("${s.title} didn't name any models")
        val now = System.currentTimeMillis()
        // Everything in the first list is old news. After that, what wasn't there before is new.
        val shelf = Shelf(now, list, list.associate { it.id to (if (had == null) 0L else had.seen[it.id] ?: now) })
        val o = JSONObject().put("t", now).put("m", JSONArray().also { a -> list.forEach { a.put(it.toJson().put("f", shelf.seen[it.id])) } })
        android.util.AtomicFile(file(app, s)).let { f -> val w = f.startWrite(); try { w.write(o.toString().toByteArray()); f.finishWrite(w) } catch (e: Exception) { f.failWrite(w) } }
        ui.post { shelves[s] = shelf; if (store.aiPicks.isEmpty()) defaults(store).firstOrNull()?.let { store.aiPicks = listOf(it) } }
    }

    private fun load(app: Context, s: Service): Shelf? = try {
        val o = JSONObject(file(app, s).readText()); val a = o.getJSONArray("m")
        Shelf(o.getLong("t"), List(a.length()) { LiveModel.from(s, a.getJSONObject(it)) }, (0 until a.length()).associate { a.getJSONObject(it).let { m -> m.getString("i") to m.optLong("f") } })
    } catch (_: Exception) { null }

    fun forget(ctx: Context, s: Service) { shelves.remove(s); trouble.remove(s); file(ctx, s).delete(); tell() }
    fun tell() = watchers.toList().forEach { it() }

    fun explain(s: Service, e: Throwable): String = when (e) {
        is AiError -> e.message ?: ""
        is java.net.SocketTimeoutException -> "${s.title} took too long to answer. Try again"
        is java.io.IOException -> if (s == Service.OWN) "Your server didn't answer. Check that it's on and in the same network" else "No connection to ${s.title}. Check your internet"
        else -> "Something went wrong. Try again"
    }

    // ---- a sensible first choice, without naming one

    /** One model from each service, for when the user hasn't chosen. */
    fun defaults(store: Store): List<Pick> = connected(store).mapNotNull { s -> best(s, of(store, s))?.let { Pick(it.key, show(it)) } }

    private val small = Regex("(?<!ge)mini|nano|lite|flash|haiku|small|tiny|fast|preview|exp|beta|oss|codex|code|guard|safety|search|research|chat-latest|instruct|free|vision|fable|mythos|:|\\d{4}-\\d\\d-\\d\\d", RegexOption.IGNORE_CASE)

    /** The newest full-size model for everyday use: not a cut-down one, a trial or a dated copy, nor the dearest of all. */
    fun best(s: Service, list: List<LiveModel>): LiveModel? {
        val main = list.filter { !small.containsMatchIn(it.id) }
        return when (s) {
            Service.CLAUDE -> main.firstOrNull { it.id.contains("opus") }
            Service.GEMINI -> main.filter { it.id.startsWith("gemini") }.maxByOrNull { version(it.id) * 10 + (if (it.id.contains("pro")) 1 else 0) }
            Service.OPENAI -> if (list.isNotEmpty() && list.all { it.made < 0 }) null else main.filter { it.id.startsWith("gpt") && !it.id.contains("pro") }.maxByOrNull { version(it.id) }
            Service.OPENROUTER -> list.find { it.id == "openrouter/auto" }
            Service.PERPLEXITY -> list.find { it.id.startsWith("perplexity/") }
            else -> null
        } ?: main.firstOrNull() ?: list.firstOrNull()
    }

    private val quick = Regex("haiku|flash|luna|(?<!ge)mini|nano|lite|fast", RegexOption.IGNORE_CASE)
    private fun chats(s: Service) = s.wire != Wire.CURSOR && s.wire != Wire.AGENT && s.wire != Wire.GRAPH

    /** A small, fast model for a small job, from the service the user asks most. Without one, the model they use anyway. */
    fun quick(store: Store): Pick? {
        val all = (store.aiPicks.mapNotNull { it.service } + connected(store)).distinct().filter { chats(it) }
        return all.firstNotNullOfOrNull { s -> quick(of(store, s))?.let { Pick(it.key, show(it)) } } ?: store.aiMaker
    }
    fun quick(l: List<LiveModel>): LiveModel? = l.filter { quick.containsMatchIn(it.id) && !it.id.contains("preview") && !it.id.contains(':') }.maxByOrNull { version(it.id) }

    private val deaf = Regex("image|tts|live|transcribe|embed|audio|robot|computer|omni|preview|exp|veo|lyria|\\d{3}$")
    /** The models that can take dictation from the recording itself, the one to begin with first: the newest Flash, which is quick and hears well. */
    fun hearers(l: List<LiveModel>): List<LiveModel> = l.filter { it.id.startsWith("gemini-") && !deaf.containsMatchIn(it.id) && version(it.id) > 0 }
        .sortedWith(compareBy<LiveModel> { if (it.id.endsWith("-flash")) 0 else if (it.id.contains("flash")) 1 else 2 }.thenByDescending { version(it.id) })

    private fun version(id: String) = Regex("\\d+(\\.\\d+)?").find(id)?.value?.toDoubleOrNull() ?: 0.0

    fun show(m: LiveModel) = if (m.name == m.id) pretty(m.id) else m.name.substringAfter(": ")

    /** "claude-opus-5-6" as "Claude Opus 5.6", for services that only give codes. */
    fun pretty(id: String): String {
        val s = id.substringAfterLast('/').replace(Regex("(\\d{4})-(\\d\\d)-(\\d\\d)"), "$1_$2_$3").replace(Regex("(?<![\\d.])(\\d{1,2})-(\\d{1,2})(?![\\d.])"), "$1.$2")
        return s.split('-').filter { it.isNotEmpty() }.joinToString(" ") { w -> if (w == "gpt") "GPT" else if (w.all { it.isLetter() }) w.replaceFirstChar { it.uppercase() } else w }.replace('_', '-')
    }
}
