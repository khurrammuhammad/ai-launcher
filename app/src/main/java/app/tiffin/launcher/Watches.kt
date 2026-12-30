package app.tiffin.launcher

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

// ---- what the user can choose

var Store.watchOn: Boolean get() = sp.getBoolean("watchOn", true); set(v) = sp.edit().putBoolean("watchOn", v).apply()
/** How often new ones look. */
var Store.watchPace: Int get() = sp.getInt("watchPace", Watch.AUTO).coerceIn(0, 4); set(v) = sp.edit().putInt("watchPace", v).apply()
var Store.watchMobile: Boolean get() = sp.getBoolean("watchMobile", true); set(v) = sp.edit().putBoolean("watchMobile", v).apply()
/** Shops and pages are big, so they can wait for Wi-Fi. */
var Store.watchHeavy: Boolean get() = sp.getBoolean("watchHeavy", true); set(v) = sp.edit().putBoolean("watchHeavy", v).apply()
var Store.watchSaver: Boolean get() = sp.getBoolean("watchSaver", true); set(v) = sp.edit().putBoolean("watchSaver", v).apply()
var Store.watchQuiet: Boolean get() = sp.getBoolean("watchQuiet", true); set(v) = sp.edit().putBoolean("watchQuiet", v).apply()
var Store.watchQuietFrom: Int get() = sp.getInt("watchQuietFrom", 22 * 60); set(v) = sp.edit().putInt("watchQuietFrom", v).apply()
var Store.watchQuietTo: Int get() = sp.getInt("watchQuietTo", 7 * 60); set(v) = sp.edit().putInt("watchQuietTo", v).apply()
var Store.watchMorning: Int get() = sp.getInt("watchMorning", 8 * 60); set(v) = sp.edit().putInt("watchMorning", v).apply()
var Store.watchEvening: Int get() = sp.getInt("watchEvening", 18 * 60 + 30); set(v) = sp.edit().putInt("watchEvening", v).apply()
/** Days that history is kept. */
var Store.watchKeep: Int get() = sp.getInt("watchKeep", 90); set(v) = sp.edit().putInt("watchKeep", v).apply()
/** The home screen may offer to watch something. */
var Store.watchHints: Boolean get() = sp.getBoolean("watchHints", true); set(v) = sp.edit().putBoolean("watchHints", v).apply()

/** What was seen, on this phone only. It is never part of a backup. */
class WatchBase(ctx: Context) : SQLiteOpenHelper(ctx.applicationContext, "watch.db", null, 2) {
    override fun onConfigure(db: SQLiteDatabase) { db.enableWriteAheadLogging() }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE state(id TEXT PRIMARY KEY, j TEXT NOT NULL)")
        db.execSQL("CREATE TABLE point(id TEXT NOT NULL, at INTEGER NOT NULL, v REAL NOT NULL, PRIMARY KEY(id, at)) WITHOUT ROWID")
        db.execSQL("CREATE TABLE news(watch TEXT NOT NULL, k TEXT NOT NULL, at INTEGER NOT NULL, title TEXT NOT NULL, body TEXT NOT NULL, url TEXT NOT NULL, told INTEGER NOT NULL, seen INTEGER NOT NULL, found INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(watch, k))")
        db.execSQL("CREATE INDEX news_at ON news(watch, at)")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) { if (old < 2) { db.execSQL("ALTER TABLE news ADD COLUMN found INTEGER NOT NULL DEFAULT 0"); db.execSQL("UPDATE news SET found=at") } }
    /** An older version of the launcher over a newer one starts afresh. It only costs history. */
    override fun onDowngrade(db: SQLiteDatabase, old: Int, new: Int) { for (t in listOf("state", "point", "news")) db.execSQL("DROP TABLE IF EXISTS $t"); onCreate(db) }

    fun state(id: String): WatchState = readableDatabase.rawQuery("SELECT j FROM state WHERE id=?", arrayOf(id)).use { WatchState.from(if (it.moveToFirst()) it.getString(0) else null) }

    /** All that one look brought goes in together, or not at all. */
    fun save(id: String, s: WatchState, point: Pair<Long, Double>?, news: List<WatchNews>, keep: Int, now: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.replace("state", null, ContentValues().apply { put("id", id); put("j", s.toJson()) })
            if (point != null) {
                // The same value again only every now and then, so a flat line stays small.
                val last = db.rawQuery("SELECT at, v FROM point WHERE id=? ORDER BY at DESC LIMIT 1", arrayOf(id)).use { if (it.moveToFirst()) it.getLong(0) to it.getDouble(1) else null }
                if (last == null || last.second != point.second || point.first - last.first > 20 * 3_600_000L) db.insertWithOnConflict("point", null, ContentValues().apply { put("id", id); put("at", point.first); put("v", point.second) }, SQLiteDatabase.CONFLICT_IGNORE)
            }
            for (n in news) db.insertWithOnConflict("news", null, ContentValues().apply { put("watch", id); put("k", n.key); put("at", n.at); put("title", n.title); put("body", n.body); put("url", n.url); put("told", 0); put("seen", 0); put("found", now) }, SQLiteDatabase.CONFLICT_IGNORE)
            val old = "${now - keep * 86_400_000L}"
            db.delete("point", "id=? AND at<?", arrayOf(id, old)); db.delete("news", "watch=? AND at<? AND told=1", arrayOf(id, old))
            db.execSQL("DELETE FROM point WHERE id=?1 AND at<=(SELECT at FROM point WHERE id=?1 ORDER BY at DESC LIMIT 1 OFFSET 400)", arrayOf(id))
            db.execSQL("DELETE FROM news WHERE watch=?1 AND at<(SELECT at FROM news WHERE watch=?1 ORDER BY at DESC LIMIT 1 OFFSET 150)", arrayOf(id))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun points(id: String): List<Pair<Long, Double>> = readableDatabase.rawQuery("SELECT at, v FROM point WHERE id=? ORDER BY at", arrayOf(id)).use { c -> ArrayList<Pair<Long, Double>>().also { while (c.moveToNext()) it.add(c.getLong(0) to c.getDouble(1)) } }
    fun news(where: String, vararg a: String, most: Int = 150): List<WatchNews> = readableDatabase.rawQuery("SELECT k, watch, at, title, body, url, told, seen, found FROM news WHERE $where ORDER BY at DESC LIMIT $most", a).use { c ->
        ArrayList<WatchNews>().also { while (c.moveToNext()) it.add(WatchNews(c.getString(0), c.getString(1), c.getLong(2), c.getString(3), c.getString(4), c.getString(5), c.getInt(6) == 1, c.getInt(7) == 1, found = c.getLong(8))) } }
    fun told(l: List<WatchNews>) { val db = writableDatabase; db.beginTransaction(); try { for (n in l) db.execSQL("UPDATE news SET told=1 WHERE watch=? AND k=?", arrayOf(n.watch, n.key)); db.setTransactionSuccessful() } finally { db.endTransaction() } }
    fun read(id: String) = writableDatabase.execSQL("UPDATE news SET seen=1, told=1 WHERE watch=?", arrayOf(id))
    fun drop(id: String, history: Boolean = true, state: Boolean = true) { val db = writableDatabase; if (history) { db.delete("point", "id=?", arrayOf(id)); db.delete("news", "watch=?", arrayOf(id)) }; if (state) db.delete("state", "id=?", arrayOf(id)) }
}

/** All watches: what the user set up is a setting like any other, and what was seen is in [WatchBase]. */
object Watches {
    const val PREF = "watches"
    const val MOST = 100
    /** What a card or a list needs, ready in memory. */
    class Live(val state: WatchState, val points: List<Pair<Long, Double>>, val unread: Int, val latest: WatchNews?)

    private val live = ConcurrentHashMap<String, Live>()
    @Volatile var ready = false; private set
    /** Goes up whenever something about a watch is different, so cards know when to draw. */
    @Volatile var version = 0; private set
    /** Called on the main thread after a change. */
    val ears = LinkedHashSet<() -> Unit>()
    private val ui by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var base: WatchBase? = null
    fun base(ctx: Context): WatchBase = base ?: synchronized(this) { base ?: WatchBase(ctx).also { base = it } }

    private var text: String? = null
    private var list: List<Watch> = emptyList()
    /** Copies are cheap and nobody can change the originals by accident, so [find] hands out one. */
    @Synchronized fun all(store: Store): List<Watch> {
        val s = store.sp.getString(PREF, null)
        if (s != text) { text = s; list = parse(s) }
        return list
    }
    fun parse(s: String?): List<Watch> = try { JSONArray(s ?: "[]").let { a -> (0 until a.length()).mapNotNull { Watch.from(a.optJSONObject(it)) } }.distinctBy { it.id } } catch (_: Exception) { emptyList() }
    fun write(l: List<Watch>): String = JSONArray().also { a -> l.forEach { a.put(it.toJson()) } }.toString()
    fun find(store: Store, id: String): Watch? = all(store).firstOrNull { it.id == id }?.copy()
    fun live(id: String): Live? = live[id]
    fun any(store: Store) = all(store).any { it.live }

    @Synchronized private fun edit(store: Store, f: (MutableList<Watch>) -> Unit) { val l = all(store).toMutableList(); f(l); store.sp.edit().putString(PREF, write(l)).apply() }
    /** Changes one if it is still there. */
    fun change(ctx: Context, id: String, f: (Watch) -> Unit) { edit(Store.get(ctx)) { l -> val i = l.indexOfFirst { it.id == id }; if (i >= 0) l[i] = l[i].copy().also(f) }; changed() }

    fun changed() { version++; ui.post { ears.toList().forEach { it() } } }

    /** Reads what one watch needs into memory. Not on the main thread. */
    fun load(ctx: Context, id: String) { val b = base(ctx); val n = b.news("watch=?", id); live[id] = Live(b.state(id), b.points(id), n.count { !it.read }, n.firstOrNull()) }

    /** After a start of the launcher. Without watches there is nothing to do, not even opening the file. */
    fun start(ctx: Context) {
        val app = ctx.applicationContext; val store = Store.get(app)
        WatchWords.h24 = android.text.format.DateFormat.is24HourFormat(app)
        if (all(store).isEmpty()) { ready = true; return }
        Thread { try { fill(app); WatchRun.plan(app); WatchTell.flush(app) } catch (e: Exception) { android.util.Log.w("AI Watch", "start failed", e) } }.start()
    }
    @Synchronized fun fill(ctx: Context) { if (ready) { val miss = all(Store.get(ctx)).filter { !live.containsKey(it.id) }; if (miss.isEmpty()) return; miss.forEach { load(ctx, it.id) } } else { all(Store.get(ctx)).forEach { load(ctx, it.id) }; ready = true }; changed() }

    // ---- what the user does. These go to the file, so they belong on another thread than the main one

    /** Starts [w], or takes over a change to it. What [seen] says is where it begins, so nothing that is already so is told as new. */
    fun keep(ctx: Context, w: Watch, seen: Seen?) {
        val store = Store.get(ctx); val b = base(ctx); val now = System.currentTimeMillis()
        val was = find(store, w.id)
        w.other = false; w.paused = false; w.over = ""; if (was == null || w.made == 0L) w.made = now
        if (was != null && source(was) != source(w)) b.drop(w.id)
        else if (was != null && rule(was) == rule(w)) {
            // Only how it tells or how often it looks is different, so what is known stays.
            val s = b.state(w.id); s.next = if (w.pace == Watch.BY_HAND) Long.MAX_VALUE else minOf(s.next, WatchJudge.next(w, s, null, now)); b.save(w.id, s, null, emptyList(), store.watchKeep, now)
            edit(store) { l -> val i = l.indexOfFirst { it.id == w.id }; if (i >= 0) l[i] = w.copy() }
            load(ctx, w.id); changed(); WatchRun.plan(ctx); return
        }
        val s = WatchState()
        if (seen != null) { WatchJudge.step(w, s, seen, now); s.next = WatchJudge.next(w, s, seen, now) }
        b.save(w.id, s, point(w, s, seen), emptyList(), store.watchKeep, now)
        edit(store) { l -> val i = l.indexOfFirst { it.id == w.id }; if (i >= 0) l[i] = w.copy() else l.add(0, w.copy()) }
        load(ctx, w.id); changed(); WatchRun.plan(ctx)
        // A page that is different a moment later has parts that always move. Those are left out from the start.
        if (w.kind == WatchKind.PAGE && w.rule == null && w.words.isEmpty() && s.lines.isNotEmpty()) try {
            val a = WatchSource.of(w.kind); val again = a.read(w, s, Web.get(a.address(w, s, now), most = a.most, accept = a.accept), System.currentTimeMillis())
            val (gone, come) = WatchJudge.changes(s.lines, again.lines, emptySet())
            if (gone.isNotEmpty() || come.isNotEmpty()) { s.noise = (gone + come).map { WatchJudge.shape(it) }.distinct().take(200); s.lines = again.lines; b.save(w.id, s, null, emptyList(), store.watchKeep, now) }
        } catch (_: Exception) {}
    }
    private fun source(w: Watch) = listOf(w.kind, w.base, w.quote, w.amount, w.place, w.url, w.repo, w.pick)
    private fun rule(w: Watch) = listOf(w.rule?.toJson()?.toString(), w.words, w.without, w.gone, w.big, w.pre, w.span.day, w.span.from, w.span.to)
    fun point(w: Watch, s: WatchState, seen: Seen?): Pair<Long, Double>? { val f = WatchSource.of(w.kind).chart ?: return null; if (seen == null || seen.same || s.doubt > 0) return null; return seen.values[f]?.let { seen.at to it } }

    fun pause(ctx: Context, ids: Collection<String>, on: Boolean) {
        edit(Store.get(ctx)) { l -> for (i in l.indices) if (l[i].id in ids) l[i] = l[i].copy().also { it.paused = on; if (!on) { it.other = false; it.over = ""; if (it.until in 1..System.currentTimeMillis()) it.until = 0 } } }
        // Going on starts from what is so by then. What happened in between isn't news.
        if (!on) for (id in ids) { val b = base(ctx); val s = b.state(id); s.next = 0; s.fails = 0; s.why = ""; s.trouble = ""; b.save(id, s, null, emptyList(), Store.get(ctx).watchKeep, System.currentTimeMillis()); load(ctx, id) }
        changed(); WatchRun.plan(ctx)
    }
    fun end(ctx: Context, id: String) { change(ctx, id) { it.over = "kept"; it.paused = false }; WatchTell.clear(ctx, id); WatchRun.plan(ctx) }
    fun delete(ctx: Context, id: String) { edit(Store.get(ctx)) { l -> l.removeAll { it.id == id } }; base(ctx).drop(id); live.remove(id); WatchTell.clear(ctx, id); changed(); WatchRun.plan(ctx) }
    fun read(ctx: Context, id: String) { if ((live[id]?.unread ?: 0) == 0) return; base(ctx).read(id); WatchTell.clear(ctx, id); load(ctx, id); changed() }
    fun forget(ctx: Context, id: String? = null) { for (w in all(Store.get(ctx))) if (id == null || w.id == id) { val b = base(ctx); b.drop(w.id, state = false); load(ctx, w.id) }; changed() }

    /** Watches from another phone wait, so two phones don't both tell. One that already runs here goes on. */
    fun arrive(new: String, here: String?): String { val now = parse(here).associateBy { it.id }; return write(parse(new).onEach { w -> w.other = now[w.id]?.other ?: true }) }
}

/** The day's exchange rates, once for everything that needs them. */
object Rates {
    private fun file(ctx: Context) = ctx.getSharedPreferences("rates", Context.MODE_PRIVATE)
    /** The whole answer, while the service has nothing newer. */
    fun kept(ctx: Context, now: Long = System.currentTimeMillis()): String? { val p = file(ctx); val t = p.getLong("until", 0); return if (now < t && t - now < 2 * 86_400_000L) p.getString("body", null) else null }
    fun keep(ctx: Context, body: String) {
        val o = JSONObject(body); if (o.optString("result") != "success") return
        file(ctx).edit().putString("body", body).putLong("until", o.optLong("time_next_update_unix") * 1000).apply()
        Store.get(ctx).saveRates(o.getJSONObject("rates").toString(), System.currentTimeMillis())
    }
}
