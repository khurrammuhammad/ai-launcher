package app.tiffin.launcher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Everything AI Launcher remembers, as one file the user keeps. */
object Backup {
    private val skip = setOf("weather", "rates", "ratesTs", "drawerSpot", "counts", "feed", "feedTs", "news", "recentPrompts", "aiOwn", "aiPane", "aiLast", "dockMisses", "honorSaw", "honorMisses", "aiPlan",
        "opens", "stackNow", "stackHabit", "seen", "aiApps", "resetTs", "resetDay", "rankTs", "bigCount", "medCount", "toneSeed", "wall", "wallId", "wallNight", "wallLight", "wallSeed", "wallW", "wallH", "lockWall", "lockWallId", "lockWallNight")
    /** False for what only means something on this phone, or changes all the time. */
    fun keeps(key: String) = key !in skip && !key.startsWith(ApiKey.PREF) && !key.startsWith("asked") && !key.startsWith("refused") && key != "contactsAsked" && key != "usageAsked"

    /** Work apps are known by a number that differs between phones, so the file says which number was whose. */
    private fun serials(ctx: Context) = JSONArray().put(AppRepo.serialOfMe(ctx)).put(work(ctx))
    private fun work(ctx: Context) = Profiles.work(ctx)?.let { ctx.getSystemService(android.os.UserManager::class.java).getSerialNumberForUser(it) } ?: -1L

    fun write(ctx: Context): String = JSONObject().put("tiffin", 1).put("settings", settings(ctx)).toString(2)

    fun settings(ctx: Context): JSONObject {
        val out = JSONObject()
        out.put("#serials", JSONArray().put("t").put(serials(ctx).toString()))
        out.put("#install", JSONArray().put("t").put(Sync.id(ctx)))
        for ((k, v) in Store.get(ctx).sp.all.toSortedMap()) {
            if (!keeps(k) || v == null) continue
            val (t, x) = when (v) {
                is Boolean -> "b" to v
                is Int -> "i" to v
                is Long -> "l" to v
                is Float -> "f" to v.toDouble()
                is Set<*> -> "s" to JSONArray(v.toList())
                else -> "t" to v.toString()
            }
            out.put(k, JSONArray().put(t).put(x))
        }
        return out
    }

    /** Turns the other phone's profile numbers into this one's. Without a work profile here, work apps keep a number nobody has. */
    private fun renumber(ctx: Context, s: JSONObject): (Long) -> Long {
        val was = try { JSONArray(s.getJSONArray("#serials").getString(1)) } catch (_: Exception) { return { it } }
        val me = AppRepo.serialOfMe(ctx); val work = work(ctx)
        val me0 = was.getLong(0); val work0 = was.getLong(1)
        return { n -> if (n == me0) me else if (n == work0 && n >= 0) (if (work >= 0) work else 9_000L) else n }
    }
    private val tail = Regex("@(\\d+)(?=$|[\"\\n])")

    /** Returns false, and changes nothing, when the text is not an AI Launcher backup. */
    fun read(ctx: Context, text: String): Boolean {
        val s = try { JSONObject(text).also { if (it.optInt("tiffin") != 1) return false }.getJSONObject("settings") } catch (_: Exception) { return false }
        return apply(ctx, s)
    }

    fun apply(ctx: Context, s: JSONObject): Boolean {
        val store = Store.get(ctx)
        val e = store.sp.edit()
        try {
            if (!s.has("items")) return false
            val num = renumber(ctx, s)
            fun fix(t: String) = tail.replace(t) { "@" + num(it.groupValues[1].toLong()) }
            val same = s.optJSONArray("#install")?.optString(1) == Sync.id(ctx)
            for (k in store.sp.all.keys) if (keeps(k) && !s.has(k)) e.remove(k)
            for (k in s.keys()) {
                if (!keeps(k) || k.startsWith("#")) continue
                val a = s.getJSONArray(k)
                when (a.getString(0)) {
                    "b" -> e.putBoolean(k, a.getBoolean(1))
                    "i" -> e.putInt(k, a.getInt(1))
                    "l" -> e.putLong(k, a.getLong(1))
                    "f" -> e.putFloat(k, a.getDouble(1).toFloat())
                    "s" -> e.putStringSet(k, a.getJSONArray(1).let { j -> List(j.length()) { fix(j.getString(it)) }.toHashSet() })
                    "t" -> e.putString(k, if (k == "items") things(a.getString(1), same, num) else if (k == Watches.PREF && !same) Watches.arrive(a.getString(1), store.sp.getString(k, null)) else fix(a.getString(1)))
                    else -> return false
                }
            }
        } catch (_: Exception) { return false }
        e.commit()
        store.reload()
        return true
    }

    /** Widgets keep their place, but another phone's widget numbers mean nothing here. */
    private fun things(s: String, same: Boolean, num: (Long) -> Long): String {
        val a = JSONArray(s)
        val out = JSONArray()
        for (i in 0 until a.length()) {
            val o = Item.from(a.getJSONObject(i))
            o.user = num(o.user)
            for (k in o.kids) { k.user = num(k.user); if (k.type == "widget" && !same) k.widgetId = -1 }
            o.kids.removeAll { it.type == "widget" && it.widgetId < 0 && it.pkg == null }
            if (o.type == "stack" && o.kids.isEmpty()) continue
            // The apps in a folder are known by the same numbers.
            if (o.type == "folder") o.data = o.data?.let { d -> tail.replace(d) { "@" + num(it.groupValues[1].toLong()) } }
            if (o.type == "widget" && !same) { if (o.pkg == null) continue; o.widgetId = -1 }
            out.put(o.toJson())
        }
        return out.toString()
    }
}

class BackupActivity : PageActivity() {
    override fun title() = "Backup"

    override fun fill(col: android.widget.LinearLayout) {
        card(col, null) {
            link("Save a backup", "Your layout, shelves, prompts and settings, as a file") {
                startActivityForResult(android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).setType("application/json")
                    .addCategory(android.content.Intent.CATEGORY_OPENABLE).putExtra(android.content.Intent.EXTRA_TITLE, "ai-launcher-backup.json"), SAVE)
            }
            link("Restore a backup", "Replaces what is here now") {
                startActivityForResult(android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(android.content.Intent.CATEGORY_OPENABLE), OPEN)
            }
        }
        card(col, null) { link("Sync with Google Drive", "Saves by itself, and carries over to a new phone") { startActivity(android.content.Intent(this@BackupActivity, SyncActivity::class.java)) } }
        note(col, "On another phone each widget comes back in its place and needs one tap, because Android asks again on every phone.")
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: android.content.Intent?) {
        super.onActivityResult(code, result, data)
        val uri = data?.data ?: return
        if (result != RESULT_OK) return
        val said = try {
            if (code == SAVE) {
                contentResolver.openOutputStream(uri, "wt")!!.use { it.write(Backup.write(this).toByteArray()) }
                "Backup saved"
            } else {
                val s = contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
                if (Backup.read(this, s)) "Restored" else "That isn't an AI Launcher backup"
            }
        } catch (_: Exception) { "That didn't work" }
        android.widget.Toast.makeText(this, said, android.widget.Toast.LENGTH_LONG).show()
    }

    private companion object { const val SAVE = 1; const val OPEN = 2 }
}
