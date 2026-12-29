package app.tiffin.launcher

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.widget.LinearLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Keeps the layout in one file that the user picks, in Google Drive or anywhere else the phone's file picker reaches.
 * AI Launcher never sees the account. Each phone has its own part of the file, so two phones can share it without
 * overwriting each other, and either can take over the other's layout.
 */
object Sync {
    class Device(val id: String, val name: String, val at: Long, val settings: JSONObject)
    /** The file is there but holds something else, so it is left alone. */
    class NotOurs : Exception()

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    // Android only holds on to it weakly, and nothing reads it here, so it has to be kept from being optimised away.
    @androidx.annotation.Keep @JvmField var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    var onChange: (() -> Unit)? = null
    @Volatile var working = false
        private set

    // Kept apart from the settings, so none of this ends up in the file.
    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("sync", Context.MODE_PRIVATE)
    fun uri(ctx: Context): Uri? = sp(ctx).getString("uri", null)?.let(Uri::parse)
    fun last(ctx: Context) = sp(ctx).getLong("last", 0L)
    fun error(ctx: Context) = sp(ctx).getString("error", null)
    fun id(ctx: Context): String = sp(ctx).let { p ->
        p.getString("id", null) ?: UUID.randomUUID().toString().take(8).also { p.edit().putString("id", it).apply() }
    }
    private fun name(): String = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }.let { if (Build.MODEL.startsWith(it, true)) Build.MODEL else "$it ${Build.MODEL}" }

    private val soon = Runnable { save(false) }
    private lateinit var app: Context

    fun start(ctx: Context) {
        app = ctx.applicationContext
        listener = SharedPreferences.OnSharedPreferenceChangeListener { _, k -> if (uri(app) != null && (k == null || Backup.keeps(k))) { main.removeCallbacks(soon); main.postDelayed(soon, 20_000) } }
            .also { Store.get(app).sp.registerOnSharedPreferenceChangeListener(it) }
        // Something may have changed right before AI Launcher was last stopped.
        if (uri(app) != null) main.postDelayed(soon, 20_000)
    }

    /** Leaving the home screen is a good moment: whatever is waiting is saved right away. */
    fun flush() { if (main.hasCallbacks(soon)) { main.removeCallbacks(soon); save(false) } }

    fun use(ctx: Context, uri: Uri) {
        val both = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        ctx.contentResolver.takePersistableUriPermission(uri, both)
        uri(ctx)?.let { old -> if (old != uri) try { ctx.contentResolver.releasePersistableUriPermission(old, both) } catch (_: Exception) {} }
        sp(ctx).edit().putString("uri", uri.toString()).remove("last").remove("sum").remove("error").apply()
        save(true)
    }

    /** Stops syncing. The file stays where it is. */
    fun stop(ctx: Context) {
        main.removeCallbacks(soon)
        uri(ctx)?.let { try { ctx.contentResolver.releasePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_: Exception) {} }
        sp(ctx).edit().remove("uri").remove("last").remove("sum").remove("error").apply()
        onChange?.invoke()
    }

    private fun load(ctx: Context, uri: Uri): JSONObject {
        val s = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
        if (s.isBlank()) return JSONObject().put("tiffin", 2).put("devices", JSONObject())
        val o = try { JSONObject(s) } catch (_: Exception) { throw NotOurs() }
        if (o.optInt("tiffin") == 1 && o.has("settings")) return JSONObject().put("tiffin", 2)
            .put("devices", JSONObject().put("backup", JSONObject().put("name", "Saved backup").put("at", 0L).put("settings", o.getJSONObject("settings"))))
        if (o.optInt("tiffin") != 2 || o.optJSONObject("devices") == null) throw NotOurs()
        return o
    }

    /** The layouts in a file, newest first. Call it off the main thread. */
    fun devices(ctx: Context, uri: Uri): List<Device> = load(ctx, uri).getJSONObject("devices").let { d ->
        d.keys().asSequence().map { k -> d.getJSONObject(k).let { Device(k, it.optString("name"), it.optLong("at"), it.getJSONObject("settings")) } }.sortedByDescending { it.at }.toList()
    }

    fun read(ctx: Context, uri: Uri, done: (List<Device>?, String?) -> Unit) = io.execute {
        val (list, said) = try { devices(ctx, uri) to null } catch (e: Exception) { null to why(e) }
        main.post { done(list, said) }
    }

    private fun why(e: Exception) = when (e) {
        is NotOurs -> "That file isn't from AI Launcher, so it was left alone"
        is SecurityException -> "AI Launcher may no longer open the file. Choose it again"
        is java.io.FileNotFoundException -> "The file couldn't be opened. It may have been removed, or the phone is offline"
        else -> "The file couldn't be saved. AI Launcher tries again after the next change"
    }

    fun save(always: Boolean) {
        val uri = uri(app) ?: return
        working = true
        onChange?.invoke()
        io.execute {
            val e = sp(app).edit()
            try {
                val mine = Backup.settings(app)
                val sum = mine.toString().hashCode()
                if (always || sum != sp(app).getInt("sum", 0) || error(app) != null) {
                    // Read first: the other phones' parts have to stay, and a file that can't be read is never written over.
                    val o = load(app, uri)
                    o.getJSONObject("devices").put(id(app), JSONObject().put("name", name()).put("at", System.currentTimeMillis()).put("settings", mine))
                    app.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(o.toString(1).toByteArray()) }
                    e.putInt("sum", sum).putLong("last", System.currentTimeMillis())
                }
                e.remove("error")
            } catch (x: Exception) { e.putString("error", why(x)) }
            // Syncing may have been stopped, or moved to another file, in the meantime.
            if (uri(app) == uri) e.apply()
            main.post { working = false; onChange?.invoke() }
        }
    }
}

class SyncActivity : PageActivity() {
    override fun title() = "Sync"

    override fun fill(col: LinearLayout) {
        val on = Sync.uri(this)
        if (on == null) {
            note(col, "Keep your layout in a file in your Google Drive. It is saved again whenever you change something, and a new phone can pick up from it.")
            card(col, null) {
                link("Start a new sync file", "In the file picker, open the menu and choose Drive") {
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, "ai-launcher-sync.json"), NEW)
                }
                link("Use a sync file from another phone", "Choose the sync file you made there, in Drive") { open() }
            }
        } else {
            val err = Sync.error(this)
            val where = if (on.authority == "com.google.android.apps.docs.storage") "Google Drive" else "a file on this phone or in another app"
            card(col, null) {
                link(if (Sync.working) "Saving…" else if (err != null) "Not saved" else "Synced with $where",
                    err ?: Sync.last(this@SyncActivity).let { if (it == 0L) "Not saved yet" else "Saved " + ago(it) }, false) { Sync.save(true) }
                link("Use a layout from another phone", "Replaces what is on this one") { Sync.read(this@SyncActivity, on) { l, said -> choose(l, said, null) } }
                link("Choose another file", "Start using a different sync file") { open() }
                link("Stop syncing", "The file stays where it is", false) { Sync.stop(this@SyncActivity) }
            }
            note(col, "Tap the first line to save now. Changes are saved by themselves.")
        }
        note(col, "The file holds your layout, pages, shelves, prompts and settings, along with the name and city you entered. Your AI keys and chats are never in it. Widgets come back in their place and need one tap each, because Android asks again on every phone.")
    }

    private fun ago(t: Long): CharSequence =
        if (System.currentTimeMillis() - t < 60_000) "just now" else DateUtils.getRelativeTimeSpanString(t, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)

    private fun open() = startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE), OPEN)

    override fun onStart() { super.onStart(); Sync.onChange = { if (!isFinishing) build() } }
    override fun onStop() { super.onStop(); Sync.onChange = null }

    private fun say(s: String) = android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show()

    /** Asks which layout to go on with. [uri] is a file that isn't in use yet: it is taken on afterwards. */
    private fun choose(list: List<Sync.Device>?, said: String?, uri: Uri?) {
        if (isFinishing) return
        if (list == null) { say(said ?: "That didn't work"); return }
        val others = list.filter { it.id != Sync.id(this) }
        if (others.isEmpty()) { if (uri != null) take(uri) else say("There is no layout from another phone in the file yet"); return }
        val names = others.map { it.name + if (it.at > 0) ", saved " + ago(it.at) else "" } + if (uri != null) listOf("Keep the layout on this phone") else emptyList()
        MaterialAlertDialogBuilder(this).setTitle("Which layout?").setItems(names.toTypedArray()) { _, i ->
            val d = others.getOrNull(i)
            if (d == null || Backup.apply(this, d.settings)) { if (d != null) say("Layout from ${d.name} is on this phone now"); if (uri != null) take(uri) else Sync.save(true) }
            else say("That layout couldn't be read")
        }.setNegativeButton("Cancel", null).show()
    }

    private fun take(uri: Uri) = try { Sync.use(this, uri) } catch (_: SecurityException) { say("That app doesn't let AI Launcher keep the file open. Choose another place") }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        val uri = data?.data ?: return
        if (result != RESULT_OK) return
        if (code == NEW) take(uri) else Sync.read(this, uri) { l, said -> choose(l, said, uri) }
    }

    private companion object { const val NEW = 1; const val OPEN = 2 }
}
