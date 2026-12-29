package app.tiffin.launcher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One thing placed on the home screen or in the dock. */
class Item(var id: Long, var type: String, var container: String, var col: Int, var row: Int) {
    var page = 0            // home only: which page it is on
    var spanX = 1           // widgets only: size in grid columns (6 per row)
    var spanY = 1
    var pkg: String? = null
    var cls: String? = null
    var user = 0L
    var sid: String? = null      // pinned shortcut id
    var label: String? = null
    var uri: String? = null      // legacy shortcut intent
    var icon: String? = null     // legacy shortcut icon file
    var widgetId = -1
    var tier = 0                 // home apps: 0 small, 1 medium, 2 big
    var base = 0                 // tier of the starting layout (restored by the morning reset)
    var pinned = false           // pinned tiles skip re-ranking and the morning reset
    var data: String? = null     // cards: what is on it; folders: what is in it
    val kids = ArrayList<Item>() // stacks only: the widgets and cards in it, in order
    var smart = true             // stacks only: may bring up what fits the moment

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("type", type); put("c", container); put("col", col); put("row", row); put("pg", page)
        put("sx", spanX); put("sy", spanY); put("user", user); put("wid", widgetId)
        put("tier", tier); put("base", base); put("pin", pinned)
        pkg?.let { put("pkg", it) }; cls?.let { put("cls", it) }; sid?.let { put("sid", it) }
        data?.let { put("d", it) }
        if (type == "stack") { put("kids", JSONArray().also { a -> kids.forEach { a.put(it.toJson()) } }); put("smart", smart) }
        label?.let { put("label", it) }; uri?.let { put("uri", it) }; icon?.let { put("icon", it) }
    }

    companion object {
        fun from(o: JSONObject): Item = Item(o.getLong("id"), o.getString("type"), o.getString("c"), o.getInt("col"), o.getInt("row")).apply {
            page = o.optInt("pg", 0); spanX = o.optInt("sx", 1); spanY = o.optInt("sy", 1); user = o.optLong("user", 0); widgetId = o.optInt("wid", -1)
            tier = o.optInt("tier", 0); base = o.optInt("base", 0); pinned = o.optBoolean("pin", false)
            data = o.optString("d", "").ifEmpty { null }
            pkg = o.optString("pkg", "").ifEmpty { null }; cls = o.optString("cls", "").ifEmpty { null }
            sid = o.optString("sid", "").ifEmpty { null }; label = o.optString("label", "").ifEmpty { null }
            uri = o.optString("uri", "").ifEmpty { null }; icon = o.optString("icon", "").ifEmpty { null }
            o.optJSONArray("kids")?.let { a -> for (i in 0 until a.length()) kids.add(from(a.getJSONObject(i))) }
            smart = o.optBoolean("smart", true)
        }
    }
}

/** Persistent state: layout, hidden apps, currencies, caches. Singleton so every activity sees the same data. */
class Store private constructor(val ctx: Context) {
    companion object {
        const val COLS = 6
        const val DOCK = 6
        @Volatile private var inst: Store? = null
        fun get(c: Context): Store = inst ?: synchronized(this) { inst ?: Store(c.applicationContext).also { inst = it } }
    }

    val sp = ctx.getSharedPreferences("tiffin", Context.MODE_PRIVATE)
    val items = ArrayList<Item>()
    @Volatile var version = 0

    init { reload(); Tone.set(if (tone.isEmpty()) null else toneSeed) }

    /** Reads the layout again, for example after a backup was put back. */
    @Synchronized fun reload() { Feel.solid = plainGlass;
        items.clear()
        try {
            val arr = JSONArray(sp.getString("items", "[]"))
            for (i in 0 until arr.length()) items.add(Item.from(arr.getJSONObject(i)))
        } catch (_: Exception) {
        }
        seen()
        Icons.read(sp)
        version++; loads++
    }
    /** Goes up when the items were read again, so views that hold on to the old ones are let go. */
    @Volatile var loads = 0
        private set

    @Synchronized fun save() {
        sp.edit().putString("items", itemsJson()).apply()
        version++
    }

    @Synchronized fun itemsJson(): String = JSONArray().also { a -> items.forEach { a.put(it.toJson()) } }.toString()

    /** Never one that was used before, by something in the undo list or something just removed. */
    @Synchronized fun nextId(): Long { seen(); return ++History.lastId }
    private fun seen() { History.lastId = maxOf(History.lastId, all().maxOfOrNull { it.id } ?: 0L) }

    /** Which layout generation was seeded. The redesign is generation 2. */
    var layoutGen: Int
        get() = sp.getInt("layoutGen", 0)
        set(v) = sp.edit().putInt("layoutGen", v).apply()

    var themed: Boolean
        get() = sp.getBoolean("themed", true)
        set(v) = sp.edit().putBoolean("themed", v).apply()

    /** The colour of glass, icons and buttons: "" is AI Launcher's own, "auto" follows the wallpaper, else a colour. */
    var tone: String
        get() = sp.getString("tone", "") ?: ""
        set(v) = sp.edit().putString("tone", v).apply()

    /** How clear the glass on the home screen is: as the wallpaper needs it, always clear, or always dense. */
    var glass: Int
        get() = sp.getInt("glass", Veil.AUTO).coerceIn(0, 2)
        set(v) = sp.edit().putInt("glass", v).apply()

    /** Reduce transparency. */
    var plainGlass: Boolean
        get() = sp.getBoolean("plainGlass", false)
        set(v) { sp.edit().putBoolean("plainGlass", v).apply(); Feel.solid = v }

    /** What [tone] came to last, so pages opened before the home screen have it too. */
    var toneSeed: Int?
        get() = if (sp.contains("toneSeed")) sp.getInt("toneSeed", 0) else null
        set(v) = sp.edit().apply { if (v == null) remove("toneSeed") else putInt("toneSeed", v) }.apply()

    /** The wallpaper AI Launcher set last, the number Android gave it, and whether its dark version is on. */
    var wall: String
        get() = sp.getString("wall", "") ?: ""
        set(v) = sp.edit().putString("wall", v).apply()
    var wallId: Int
        get() = sp.getInt("wallId", -1)
        set(v) = sp.edit().putInt("wallId", v).apply()
    var wallNight: Boolean
        get() = sp.getBoolean("wallNight", false)
        set(v) = sp.edit().putBoolean("wallNight", v).apply()
    /** The same for the lock screen. The number is -1 while it shows the wallpaper of the home screen. */
    var lockWall: String
        get() = sp.getString("lockWall", "") ?: ""
        set(v) = sp.edit().putString("lockWall", v).apply()
    var lockWallId: Int
        get() = sp.getInt("lockWallId", -1)
        set(v) = sp.edit().putInt("lockWallId", v).apply()
    var lockWallNight: Boolean
        get() = sp.getBoolean("lockWallNight", false)
        set(v) = sp.edit().putBoolean("lockWallNight", v).apply()
    /** Whether dark text goes with it. */
    var wallLight: Boolean
        get() = sp.getBoolean("wallLight", false)
        set(v) = sp.edit().putBoolean("wallLight", v).apply()
    /** Its main colour. */
    var wallSeed: Int?
        get() = if (sp.contains("wallSeed")) sp.getInt("wallSeed", 0) else null
        set(v) = sp.edit().apply { if (v == null) remove("wallSeed") else putInt("wallSeed", v) }.apply()
    /** Every wallpaper the user made and set, newest first. */
    var walls: String
        get() = sp.getString("walls", "[]") ?: "[]"
        set(v) = sp.edit().putString("walls", v).apply()
    /** The widest and the tallest screen seen on this phone. */
    var wallCanvas: IntArray
        get() = intArrayOf(sp.getInt("wallW", 0), sp.getInt("wallH", 0))
        set(v) = sp.edit().putInt("wallW", v[0]).putInt("wallH", v[1]).apply()

    var hidden: Set<String>
        get() = sp.getStringSet("hidden", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet("hidden", HashSet(v)).apply()

    var currencies: List<String>
        get() = (sp.getString("currencies", Flavor.CURRENCIES) ?: "").split(",").filter { it.isNotBlank() }
        set(v) = sp.edit().putString("currencies", v.joinToString(",")).apply()

    /** The currency the others are shown against. The old one joins the list, so its rate stays in sight. */
    var baseCurrency: String
        get() = sp.getString("baseCurrency", "USD") ?: "USD"
        set(v) {
            val old = baseCurrency
            if (v == old) return
            if (old !in currencies) currencies = listOf(old) + currencies
            sp.edit().putString("baseCurrency", v).apply()
        }

    /** Small one-time upgrades applied to an existing layout. What each number means is up to the flavor. */
    var migrated: Int
        get() = sp.getInt("migrated", 0)
        set(v) = sp.edit().putInt("migrated", v).apply()

    /** Columns in the app drawer: 4, 5, 6 or 7. */
    var drawerCols: Int
        get() = sp.getInt("drawerCols", 5).coerceIn(4, 7)
        set(v) = sp.edit().putInt("drawerCols", v.coerceIn(4, 7)).apply()

    /** True once tiles were ranked with real screen time (usage access on). */
    var rankedWithAccess: Boolean
        get() = sp.getBoolean("rankedWithAccess", false)
        set(v) = sp.edit().putBoolean("rankedWithAccess", v).apply()

    var ratesJson: String?
        get() = sp.getString("rates", null)
        private set(v) = sp.edit().putString("rates", v).apply()
    var ratesTs: Long
        get() = sp.getLong("ratesTs", 0)
        private set(v) = sp.edit().putLong("ratesTs", v).apply()

    fun saveRates(json: String, ts: Long) { ratesJson = json; ratesTs = ts }

    var weatherJson: String?
        get() = sp.getString("weather", null)
        set(v) = sp.edit().putString("weather", v).apply()

    // ---- ranking state ----
    /** Start of the current counting window (set by the morning reset). */
    var resetTs: Long
        get() = sp.getLong("resetTs", 0)
        set(v) = sp.edit().putLong("resetTs", v).apply()

    /** When tiles were last re-ranked. */
    var rankTs: Long
        get() = sp.getLong("rankTs", 0)
        set(v) = sp.edit().putLong("rankTs", v).apply()

    /** The "day" (it starts at 4 AM) of the last morning reset. */
    var resetDay: String
        get() = sp.getString("resetDay", "") ?: ""
        set(v) = sp.edit().putString("resetDay", v).apply()

    var usageAsked: Boolean
        get() = sp.getBoolean("usageAsked", false)
        set(v) = sp.edit().putBoolean("usageAsked", v).apply()

    private fun counts(): JSONObject = try { JSONObject(sp.getString("counts", "{}") ?: "{}") } catch (_: Exception) { JSONObject() }

    @Synchronized fun bumpLaunch(pkg: String) {
        val o = counts()
        o.put(pkg, o.optInt(pkg, 0) + 1)
        sp.edit().putString("counts", o.toString()).apply()
        saveOpens(opens().toMutableMap().also { it[pkg] = (it[pkg] ?: 0.0) + 1.0 })
    }

    /** How often each app was opened from here lately. Unlike [launchCount] it isn't cleared each morning, only faded a little. */
    @Volatile private var opened: Map<String, Double>? = null
    fun opens(): Map<String, Double> = opened ?: try {
        JSONObject(sp.getString("opens", "{}") ?: "{}").let { o -> o.keys().asSequence().associateWith { o.optDouble(it, 0.0) } }
    } catch (_: Exception) { emptyMap() }.also { opened = it }

    private fun saveOpens(m: Map<String, Double>) { opened = m; sp.edit().putString("opens", JSONObject(m).toString()).apply() }
    @Synchronized fun fadeOpens() = saveOpens(opens().mapValues { Math.round(it.value * 900) / 1000.0 }.filterValues { it > 0.05 })

    /** What the apps on a shelf are sorted by: 0 how often they were opened, 1 how long they were used, 2 the alphabet. */
    var shelfSort: Int
        get() = sp.getInt("shelfSort", 0).coerceIn(0, 2)
        set(v) = sp.edit().putInt("shelfSort", v).apply()

    fun launchCount(pkg: String): Int = counts().optInt(pkg, 0)

    @Synchronized fun clearLaunchCounts() { sp.edit().putString("counts", "{}").apply() }

    // ---- Launcher settings ----
    /** How many big and medium tiles the home screen has. Only the user changes these. */
    var bigCount: Int
        get() = sp.getInt("bigCount", 2).coerceIn(0, 4)
        set(v) = sp.edit().putInt("bigCount", v.coerceIn(0, 4)).apply()
    var medCount: Int
        get() = sp.getInt("medCount", 4).coerceIn(0, 9)
        set(v) = sp.edit().putInt("medCount", v.coerceIn(0, 9)).apply()

    /** Also show the air quality tag from 101, "Unhealthy for sensitive groups". */
    var aqiSensitive: Boolean
        get() = sp.getBoolean("aqiSensitive", false)
        set(v) = sp.edit().putBoolean("aqiSensitive", v).apply()

    /** True once the user has dragged things into place. Tiles then keep their spot and size. */
    var arranged: Boolean
        get() = sp.getBoolean("arranged", false)
        set(v) = sp.edit().putBoolean("arranged", v).apply()

    /** Nothing on the home screen can be moved, resized or removed until this is off again. */
    var locked: Boolean
        get() = sp.getBoolean("locked", false)
        set(v) = sp.edit().putBoolean("locked", v).apply()

    /** Swiping up opens the drawer with the keyboard ready. */
    var swipeTypes: Boolean
        get() = sp.getBoolean("swipeTypes", false)
        set(v) = sp.edit().putBoolean("swipeTypes", v).apply()

    /** The first shortcuts of an app, on its big tile. */
    var tileActions: Boolean
        get() = sp.getBoolean("tileActions", false)
        set(v) = sp.edit().putBoolean("tileActions", v).apply()

    /** Column, row and page of the quick action tile when the user arranges the home screen. */
    var qaCell: IntArray
        get() = intArrayOf(sp.getInt("qaCol", -1), sp.getInt("qaRow", -1), sp.getInt("qaPage", 0))
        set(v) = sp.edit().putInt("qaCol", v[0]).putInt("qaRow", v[1]).putInt("qaPage", v[2]).apply()

    /** How many home pages there are. The first one has the clock, and is the only one that can sort itself by use. */
    var pages: Int
        get() = maxOf(sp.getInt("pages", 1), (homeItems().maxOfOrNull { it.page } ?: 0) + 1)
        set(v) = sp.edit().putInt("pages", v).apply()
    /** True when things on this page stay where the user puts them. */
    fun own(page: Int) = arranged || page > 0

    // ---- App drawer ----
    /** Bumped whenever a drawer setting, shelf or hidden app changes, so the drawer knows to refresh. */
    var drawerVersion: Int
        get() = sp.getInt("drawerVersion", 0)
        private set(v) = sp.edit().putInt("drawerVersion", v).apply()
    fun touchDrawer() { drawerVersion = drawerVersion + 1 }

    /** Drawer style: false shows the shelves, true opens straight into the A to Z list. */
    var drawerByLetter: Boolean
        get() = sp.getBoolean("drawerByLetter", false)
        set(v) = sp.edit().putBoolean("drawerByLetter", v).apply()

    /** Columns on the glass shelves: 4, 5 or 6. */
    var shelfCols: Int
        get() = sp.getInt("shelfCols", 4).coerceIn(4, 6)
        set(v) = sp.edit().putInt("shelfCols", v.coerceIn(4, 6)).apply()

    /** Full rows a folded shelf shows: 1 or 2. Carries over the old choice of four or eight apps. */
    var shelfRows: Int
        get() = sp.getInt("shelfRows", if (sp.getInt("shelfApps", 8) == 4) 1 else 2).coerceIn(1, 2)
        set(v) = sp.edit().putInt("shelfRows", v.coerceIn(1, 2)).apply()

    /** 0 small, 1 medium, 2 large. */
    var iconSize: Int
        get() = sp.getInt("iconSize", 1).coerceIn(0, 2)
        set(v) = sp.edit().putInt("iconSize", v).apply()
    var drawerLabels: Boolean
        get() = sp.getBoolean("drawerLabels", true)
        set(v) = sp.edit().putBoolean("drawerLabels", v).apply()

    /** True for a solid dark drawer, false for frosted glass. */
    var drawerSolid: Boolean
        get() = sp.getBoolean("drawerSolid", false)
        set(v) = sp.edit().putBoolean("drawerSolid", v).apply()

    var workOn: Boolean
        get() = sp.getBoolean("workOn", Flavor.WORK_HOURS)
        set(v) = sp.edit().putBoolean("workOn", v).apply()

    /** Work days as Calendar day numbers (Sunday is 1). */
    var workDays: Set<Int>
        get() = (sp.getString("workDays", "2,3,4,5,6") ?: "").split(",").mapNotNull { it.toIntOrNull() }.toSet()
        set(v) = sp.edit().putString("workDays", v.sorted().joinToString(",")).apply()

    /** Minutes after midnight. */
    var workStart: Int
        get() = sp.getInt("workStart", 9 * 60)
        set(v) = sp.edit().putInt("workStart", v).apply()
    var workEnd: Int
        get() = sp.getInt("workEnd", 17 * 60)
        set(v) = sp.edit().putInt("workEnd", v).apply()

    /** Shelf names, order, hidden shelves and the apps the user moved by hand. */
    var shelvesJson: String?
        get() = sp.getString("shelves", null)
        set(v) = sp.edit().putString("shelves", v).apply()

    /** Where the drawer was left: page, scroll spot and open shelves. */
    var drawerSpot: String?
        get() = sp.getString("drawerSpot", null)
        set(v) = sp.edit().putString("drawerSpot", v).apply()

    var contactsAsked: Boolean
        get() = sp.getBoolean("contactsAsked", false)
        set(v) = sp.edit().putBoolean("contactsAsked", v).apply()

    /** Hides or unhides an app everywhere (drawer and pickers). */
    fun setHidden(key: String, hide: Boolean) {
        hidden = if (hide) hidden + key else hidden - key
        touchDrawer()
    }

    // ---- layout helpers ----
    /** Everything there is, with what is inside stacks. */
    fun all(): List<Item> = items + items.flatMap { it.kids }
    fun homeItems() = items.filter { it.container == "home" }
    /** The apps that are sized by use: the ones on the first page. */
    fun rankedApps() = items.filter { it.container == "home" && it.type == "app" && it.page == 0 }
    fun dockItem(slot: Int) = items.firstOrNull { it.container == "dock" && it.col == slot }

    /** Adds a pinned or legacy shortcut to the home screen as a small tile. */
    fun addShortcutItem(item: Item): Boolean {
        item.container = "home"; item.tier = 0; item.base = 0; item.col = -1; item.row = -1
        items.add(item); save()
        return true
    }
}
