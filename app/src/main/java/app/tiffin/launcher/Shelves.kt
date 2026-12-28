package app.tiffin.launcher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/** A named shelf in the app drawer. */
class Shelf(val id: String, var name: String, var hidden: Boolean = false, val custom: Boolean = false)

/** A shelf ready to show: its apps by use, and how it is placed. */
class ShelfUi(val shelf: Shelf, val apps: List<AppEntry>, val group: Int, val faded: Boolean) {
    val id get() = shelf.id
}

/** What the user did to the shelves: names, order, hidden and deleted shelves, and apps moved by hand. */
class ShelfModel(private val store: Store) {
    val shelves = ArrayList<Shelf>()
    /** App key to shelf, for every app the user moved. These win over [Categories] whatever a later version says. */
    private val moved = HashMap<String, String>()
    private val deleted = HashSet<String>()
    /** Built-in shelves whose place is taken by one the user had already made with that name. */
    private val twins = HashMap<String, String>()
    private var next = 1

    init { load() }

    private fun load() {
        val o = try { JSONObject(store.shelvesJson ?: "{}") } catch (_: Exception) { JSONObject() }
        o.optJSONArray("list")?.let { a ->
            for (i in 0 until a.length()) a.getJSONObject(i).let {
                shelves.add(Shelf(it.getString("id"), it.getString("name"), it.optBoolean("hidden"), it.optBoolean("custom")))
            }
        }
        o.optJSONArray("deleted")?.let { a -> for (i in 0 until a.length()) deleted.add(a.getString(i)) }
        o.optJSONObject("moved")?.let { m -> for (k in m.keys()) moved[k] = m.getString(k) }
        o.optJSONObject("twins")?.let { m -> for (k in m.keys()) twins[k] = m.getString(k) }
        next = o.optInt("next", 1)
        val old = shelves.isNotEmpty() && o.optInt("v", 1) < VERSION
        val tidy = old && dropOldSet()
        addBuiltIns()
        if (tidy) shelves.sortBy { rank(it) }
        if (old) store.shelvesJson = json()
    }

    /**
     * The first set had a Google and an Other shelf and fewer purposes. Names the user gave, hidden and deleted shelves
     * and their own shelves stay. Returns true when the shelves were still in the order they came in.
     */
    private fun dropOldSet(): Boolean {
        val asCame = shelves.filter { !it.custom }.map { it.id }.let { now -> now == FIRST_SET.keys.filter { it in now } }
        for (s in shelves) if (!s.custom && s.name == FIRST_SET[s.id]) Categories.SHELVES.firstOrNull { it.first == s.id }?.let { s.name = it.second }
        shelves.removeAll { it.id == "google" || it.id == "other" }
        deleted.removeAll(setOf("google", "other", UTILITIES))
        // An app put with the Google ones by hand goes by what it does; one put on Other goes to the new last shelf.
        moved.entries.removeAll { it.value == "google" }
        for (e in moved) if (e.value == "other") e.setValue(UTILITIES)
        return asCame
    }

    /** Built-in shelves the user has not seen yet go after the one they follow in the built-in order. */
    private fun addBuiltIns() {
        Categories.SHELVES.forEachIndexed { n, (id, name) ->
            if (id in deleted || id in twins || shelves.any { it.id == id }) return@forEachIndexed
            val own = shelves.firstOrNull { it.custom && it.name.trim().equals(name, true) }
            if (own != null) { twins[id] = own.id; return@forEachIndexed }
            val at = if (id == UTILITIES) shelves.size else (n - 1 downTo 0).firstNotNullOfOrNull { p ->
                val before = home(Categories.SHELVES[p].first)
                shelves.indexOfFirst { it.id == before }.takeIf { it >= 0 }
            }?.plus(1) ?: 0
            shelves.add(at, Shelf(id, name))
        }
    }

    private fun rank(s: Shelf): Int {
        val id = twins.entries.firstOrNull { it.value == s.id }?.key ?: s.id
        val at = Categories.SHELVES.indexOfFirst { it.first == id }
        // The user's own shelves come last, in front of Utilities.
        return if (at >= 0) at * 2 else Categories.SHELVES.size * 2 - 3
    }

    private fun home(id: String) = twins[id] ?: id

    private fun json() = JSONObject().apply {
        put("v", VERSION)
        put("list", JSONArray().also { a ->
            shelves.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("hidden", it.hidden).put("custom", it.custom)) }
        })
        put("deleted", JSONArray(deleted.toList()))
        put("moved", JSONObject().also { m -> moved.forEach { (k, v) -> m.put(k, v) } })
        put("twins", JSONObject().also { m -> twins.forEach { (k, v) -> m.put(k, v) } })
        put("next", next)
    }.toString()

    private fun save() {
        store.shelvesJson = json()
        store.touchDrawer()
    }

    fun shelf(id: String) = shelves.firstOrNull { it.id == id }

    fun shelfOf(e: AppEntry): String {
        byHand(e)?.let { if (shelf(it) != null) return it }
        val id = home(Categories.of(e))
        return if (shelf(id) != null) id else UTILITIES
    }

    private fun byHand(e: AppEntry): String? {
        moved[e.key]?.let { return it }
        // An update can rename the activity behind an app's icon. The choice was about the app, so it carries over.
        val old = moved.keys.firstOrNull { it.startsWith("${e.pkg}/") && it.endsWith("@${e.serial}") && AppRepo.findByKey(it) == null }
        return old?.let { moved[it] }
    }

    fun rename(id: String, name: String) { shelf(id)?.name = name; save() }

    fun setHidden(id: String, hide: Boolean) { shelf(id)?.hidden = hide; save() }

    /** Moves a shelf past the next one that is on screen. [shown] is the order the user sees. */
    fun move(id: String, up: Boolean, shown: List<String>) {
        val at = shown.indexOf(id)
        val other = shown.getOrNull(if (up) at - 1 else at + 1) ?: return
        val s = shelf(id) ?: return
        shelves.remove(s)
        val o = shelves.indexOfFirst { it.id == other }
        shelves.add(if (up) o else o + 1, s)
        save()
    }

    /** Apps moved to a deleted shelf go back to where they started; the ones that started there go to Utilities. */
    fun delete(id: String) {
        val s = shelf(id) ?: return
        shelves.remove(s)
        if (!s.custom) deleted.add(id)
        for (t in twins.filterValues { it == id }.keys.toList()) { twins.remove(t); deleted.add(t) }
        moved.entries.removeAll { it.value == id }
        save()
    }

    fun add(name: String): Shelf {
        val s = Shelf("c${next++}", name, custom = true)
        val at = shelves.indexOfFirst { it.id == UTILITIES }
        shelves.add(if (at < 0) shelves.size else at, s)
        save()
        return s
    }

    fun moveApp(e: AppEntry, id: String) {
        moved[e.key] = id
        save()
    }

    companion object {
        const val MOST = "most"
        const val WORK = "work"
        /** The last resort, so it can't be deleted. The id is from when this shelf was called Tools. */
        const val UTILITIES = "tools"
        val QUIET = setOf(Categories.SOCIAL, Categories.MEDIA, Categories.GAMES)
        private const val VERSION = 2
        /** The shelves of version 1, to tell names and an order the user chose from the ones they were given. */
        private val FIRST_SET = linkedMapOf(MOST to "Most used", WORK to "Work", "money" to "Money", "social" to "Social", "google" to "Google",
            "tools" to "Tools", "media" to "Media", "games" to "Games", "shopping" to "Shopping & food", "travel" to "Travel",
            "faith" to "Faith", "learning" to "Learning", "reading" to "Reading", "health" to "Health", "other" to "Other")
    }
}

/** Usage read off the main thread; everything the shelves are sorted by. */
class UsageSnapshot(val today: Map<String, Long>, val week: Map<String, Long>, private val opens: Map<String, Double> = emptyMap()) {
    fun rank(pkg: String) = (week[pkg] ?: 0L)
    fun opens(e: AppEntry) = opens[e.useKey] ?: 0.0

    companion object {
        val EMPTY = UsageSnapshot(emptyMap(), emptyMap())

        fun read(ctx: Context, store: Store): UsageSnapshot {
            // Android counts the opens of the owner's apps. For work apps there is only what was opened from here.
            if (Rank.hasUsageAccess(ctx)) return UsageSnapshot(Rank.usage(ctx, Rank.windowStart(store)), Rank.week(ctx), store.opens() + Rank.weekOpens(ctx).mapValues { it.value.toDouble() })
            val opens = AppRepo.apps.map { it.pkg }.distinct().associateWith { store.launchCount(it).toLong() }
            return UsageSnapshot(opens, opens, store.opens())
        }
    }
}

object WorkHours {
    fun active(store: Store, now: Calendar = Calendar.getInstance()): Boolean {
        if (!store.workOn) return false
        val m = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val day = now.get(Calendar.DAY_OF_WEEK)
        val a = store.workStart
        val b = store.workEnd
        if (a == b) return day in store.workDays
        if (a < b) return day in store.workDays && m in a until b
        // Hours past midnight belong to the day they started on.
        val yesterday = if (day == 1) 7 else day - 1
        return (day in store.workDays && m >= a) || (yesterday in store.workDays && m < b)
    }
}

object ShelfBuilder {
    /** Puts every app on its shelf, sorted by use, in the order the drawer shows them. */
    fun build(store: Store, model: ShelfModel, usage: UsageSnapshot, work: Boolean, apps: List<AppEntry>): List<ShelfUi> {
        // Android only tells an app how long the apps of its own profile were used.
        val workApps = apps.isNotEmpty() && apps.all { it.work }
        val name = compareBy<AppEntry, String>(String.CASE_INSENSITIVE_ORDER) { it.label }
        val often = compareByDescending<AppEntry> { usage.opens(it) }
        val long = compareByDescending<AppEntry> { if (it.work) 0L else usage.rank(it.pkg) }
        val byUse = when (store.shelfSort) { 0 -> often.then(long).then(name); 1 -> long.then(often).then(name); else -> name }
        val on = apps.groupBy { model.shelfOf(it) }
        fun ui(s: Shelf): ShelfUi {
            val list = if (s.id == ShelfModel.MOST) if (workApps) emptyList() else mostUsed(apps, usage, store.shelfCols * 2) else (on[s.id] ?: emptyList()).sortedWith(byUse)
            val group = when {
                !work -> 1
                s.id == ShelfModel.WORK -> 0
                s.id in ShelfModel.QUIET -> 2
                else -> 1
            }
            return ShelfUi(s, list, group, group == 2)
        }
        return model.shelves.filter { !it.hidden }.map { ui(it) }
            .filter { it.apps.isNotEmpty() || it.shelf.custom && !workApps }
            .sortedBy { it.group }
    }

    /** Two full rows, whatever the column count. */
    private fun mostUsed(apps: List<AppEntry>, usage: UsageSnapshot, count: Int): List<AppEntry> {
        // Two icons of one app share their screen time, so only the first one counts.
        val one = apps.sortedBy { it.serial }.distinctBy { it.pkg to it.serial }.distinctBy { it.pkg }
        val today = one.filter { (usage.today[it.pkg] ?: 0L) > 0 }.sortedByDescending { usage.today[it.pkg] ?: 0L }
        val rest = one.filter { it !in today && usage.rank(it.pkg) > 0 }.sortedByDescending { usage.rank(it.pkg) }
        return (today + rest).take(count)
    }
}
