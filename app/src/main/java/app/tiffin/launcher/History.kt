package app.tiffin.launcher

import android.appwidget.AppWidgetHost
import android.content.Context
import org.json.JSONArray

/**
 * What the home screen looked like before each change, so any of them can be taken back. It lasts as long as AI Launcher
 * runs. Both copies of the home screen on an unfolded phone share it.
 */
object History {
    private const val MOST = 25

    /** [options] holds settings that the change touched as well. */
    class Snap(var items: String, val arranged: Boolean, val pages: Int, val qa: IntArray, val qaHidden: Boolean, val options: Map<String, String>, val what: String, val panels: Set<String>) {
        fun same(o: Snap) = items == o.items && arranged == o.arranged && qaHidden == o.qaHidden && qa.contentEquals(o.qa) && panels == o.panels
    }

    private val back = ArrayDeque<Snap>()
    private val forth = ArrayDeque<Snap>()
    private var settled: Snap? = null
    /** Something another page just did to the home screen, still to be told there. */
    var fresh: String? = null
    var lastId = 0L

    val canUndo get() = back.isNotEmpty()
    val canRedo get() = forth.isNotEmpty()

    fun now(store: Store, what: String = "", options: Map<String, String> = emptyMap()) = Snap(store.itemsJson(), store.arranged, store.pages, store.qaCell, store.qaHidden, options, what, store.foldCards)

    /** The home screen is at rest like this. */
    fun settle(store: Store) { settled = now(store) }

    /** Call it after a change by the user and before the screen settles again. Returns false when nothing is different. */
    fun commit(store: Store, what: String): Boolean {
        val was = settled ?: return false
        if (was.same(now(store))) return false
        push(Snap(was.items, was.arranged, was.pages, was.qa, was.qaHidden, was.options, what, was.panels))
        return true
    }

    /** A tick on a list or a day of a habit isn't a step to undo, so every layout kept gets it too. */
    fun amend(old: String?, new: String?) {
        if (old == null || new == null) return
        val a = org.json.JSONObject.quote(old); val b = org.json.JSONObject.quote(new)
        for (s in back + forth) s.items = s.items.replace(a, b)
    }

    fun push(s: Snap) {
        back.addLast(s); forth.clear()
        while (back.size > MOST) back.removeFirst()
        lastId = maxOf(lastId, (ids(s.items) { it.optLong("id") }).maxOrNull() ?: 0L)
    }

    /** Puts the last layout back and says what was undone, or null when there is nothing to undo. */
    fun undo(ctx: Context, store: Store) = step(ctx, store, back, forth)
    fun redo(ctx: Context, store: Store) = step(ctx, store, forth, back)

    private fun step(ctx: Context, store: Store, from: ArrayDeque<Snap>, to: ArrayDeque<Snap>): String? {
        val s = from.removeLastOrNull() ?: return null
        to.addLast(now(store, s.what, Options.read(store, s.options.keys)))
        lastId = maxOf(lastId, store.all().maxOfOrNull { it.id } ?: 0L)
        store.sp.edit().putString("items", s.items).putInt("pages", s.pages).putBoolean("arranged", s.arranged).commit()
        store.qaCell = s.qa; store.qaHidden = s.qaHidden; store.foldCards = s.panels
        for ((k, v) in s.options) Options.find(k)?.set?.invoke(store, v)
        store.reload()
        settled = null
        repin(ctx, store)
        return s.what
    }

    /** Reads something from everything in a kept layout, stacks included. */
    private fun <T> ids(items: String, f: (org.json.JSONObject) -> T?): List<T> = try { JSONArray(items).let { a -> (0 until a.length()).map { a.getJSONObject(it) }.flatMap { o -> listOf(o) + (o.optJSONArray("kids")?.let { k -> List(k.length()) { k.getJSONObject(it) } } ?: emptyList()) }.mapNotNull(f) } } catch (_: Exception) { emptyList() }

    /** Lets go of widgets that are neither on a page nor in a layout that can still come back. */
    fun sweep(store: Store, host: AppWidgetHost, but: Int = -1) {
        val keep = store.all().mapTo(HashSet()) { it.widgetId }
        for (s in back + forth) keep.addAll(ids(s.items) { it.optInt("wid", -1) })
        try { for (id in host.appWidgetIds) if (id !in keep && id != but) host.deleteAppWidgetId(id) } catch (_: Exception) {}
    }

    /**
     * Android forgets a shortcut that no launcher holds on to, and a launcher always hands over its whole list for an
     * app at once. So this names every one that is in use or can still be brought back.
     */
    fun repin(ctx: Context, store: Store, only: Pair<String, Long>? = null) {
        val want = HashMap<Pair<String, Long>, LinkedHashSet<String>>()
        fun add(i: Item) { if (i.type == "shortcut") want.getOrPut((i.pkg ?: return) to i.user) { LinkedHashSet() }.add(i.sid ?: return) }
        store.items.forEach { add(it) }
        for (s in back + forth) ids(s.items) { Item.from(it) }.forEach { add(it) }
        // Quick actions may point at shortcuts too.
        for (k in listOfNotNull(store.qaTarget) + with(QuickAction) { store.qaMore }.map { it.target }) if (k.startsWith("sc:")) {
            val r = k.removePrefix("sc:"); val u = r.substringAfterLast('@').toLongOrNull() ?: continue
            want.getOrPut(r.substringBefore('/') to u) { LinkedHashSet() }.add(r.substringAfter('/').substringBeforeLast('@'))
        }
        if (only != null) want.getOrPut(only) { LinkedHashSet() }
        for ((k, list) in want) if (only == null || k == only) {
            val user = AppRepo.exactUser(ctx, k.second) ?: continue
            try { AppRepo.launcherApps(ctx).pinShortcuts(k.first, list.toList(), user) } catch (_: Exception) {}
        }
    }
}
