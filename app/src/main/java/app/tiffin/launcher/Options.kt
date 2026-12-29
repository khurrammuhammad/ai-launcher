package app.tiffin.launcher

/** One setting AI Launcher can change for the user: what it is called, what it can be, and how to read and write it. */
class Option(
    val key: String, val name: String, val glyph: String, private val words: List<String>, val choices: List<Pair<String, String>>,
    val get: (Store) -> String, val set: (Store, String) -> Unit
) {
    val toggle get() = choices.size == 2 && choices[0].first == "off"
    fun label(v: String) = choices.firstOrNull { it.first == v }?.second ?: v
    /** How well the words name this setting: the length of the longest name in them, or 0. */
    fun named(s: String) = words.filter { Regex("\\b${Regex.escape(it)}\\b").containsMatchIn(s) }.maxOfOrNull { it.length } ?: 0
}

/** The settings that can be changed by saying so. Search, the page that makes things and AI models all go through this list, and nothing else. */
object Options {
    private val onOff = listOf("off" to "Off", "on" to "On")
    private fun toggle(key: String, name: String, glyph: String, vararg words: String, get: (Store) -> Boolean, set: (Store, Boolean) -> Unit) =
        Option(key, name, glyph, words.toList(), onOff, { if (get(it)) "on" else "off" }, { s, v -> set(s, v == "on") })
    private fun pick(key: String, name: String, glyph: String, words: List<String>, labels: List<String>, get: (Store) -> Int, set: (Store, Int) -> Unit, from: Int = 0) =
        Option(key, name, glyph, words, labels.mapIndexed { i, l -> "${i + from}" to l }, { get(it).toString() }, { s, v -> v.toIntOrNull()?.let { set(s, it) } })

    val all = listOf(
        toggle("themed", "Themed icons", "palette", "themed icons", "matching icons", "monochrome icons", "one colour icons", get = { it.themed }, set = { s, v -> s.themed = v; s.touchDrawer() }),
        toggle("tone", "Colours from the wallpaper", "palette", "colours from the wallpaper", "colors from the wallpaper", "match the wallpaper", "matching colours", "matching colors", get = { it.tone.isNotEmpty() }, set = { s, v -> if (v != s.tone.isNotEmpty()) s.tone = if (v) "auto" else "" }),
        toggle("plainGlass", "Reduce transparency", "layers", "reduce transparency", "less transparent", "transparency", get = { it.plainGlass }, set = { s, v -> s.plainGlass = v }),
        pick("search", "Search bar", "search", listOf("search bar", "search box", "search pill"), listOf("At the top", "Under the clock", "Above the dock", "At the bottom", "Hidden"), { it.searchPos }, { s, v -> s.searchPos = v.coerceIn(0, 4) }),
        toggle("swipeTypes", "Swipe up to type", "search", "swipe to type", "swipe up to type", "keyboard", get = { it.swipeTypes }, set = { s, v -> s.swipeTypes = v }),
        toggle("locked", "Lock the layout", "lock", "lock the layout", "lock layout", "layout lock", "layout", get = { it.locked }, set = { s, v -> s.locked = v }),
        toggle("tileActions", "Shortcuts on big tiles", "bolt", "shortcuts on big tiles", "tile shortcuts", get = { it.tileActions }, set = { s, v -> s.tileActions = v }),
        toggle("labels", "Names in the drawer", "list", "labels", "app names", "icon names", get = { it.drawerLabels }, set = { s, v -> s.drawerLabels = v; s.touchDrawer() }),
        pick("drawerStyle", "Drawer style", "grid", listOf("drawer style", "app drawer", "drawer"), listOf("Shelves", "Alphabetical"), { if (it.drawerByLetter) 1 else 0 }, { s, v -> s.drawerByLetter = v == 1; s.touchDrawer() }),
        pick("drawerLook", "Drawer background", "grid", listOf("drawer background"), listOf("Frosted glass", "Solid dark"), { if (it.drawerSolid) 1 else 0 }, { s, v -> s.drawerSolid = v == 1; s.touchDrawer() }),
        pick("iconSize", "Icon size in the drawer", "grid", listOf("icon size", "icons in the drawer", "bigger icons", "smaller icons"), listOf("Small", "Medium", "Large"), { it.iconSize }, { s, v -> s.iconSize = v.coerceIn(0, 2); s.touchDrawer() }),
        pick("columns", "Columns in All apps", "grid", listOf("columns"), listOf("4", "5", "6", "7"), { it.drawerCols }, { s, v -> s.drawerCols = v; s.touchDrawer() }, 4),
        pick("shelfSort", "Order on the shelves", "list", listOf("shelf order", "shelves order", "sort shelves", "sort apps"), listOf("Most opened", "Most time", "A to Z"), { it.shelfSort }, { s, v -> s.shelfSort = v.coerceIn(0, 2); s.touchDrawer() }),
        pick("big", "Big tiles", "widgets", listOf("big tiles"), (0..4).map { "$it" }, { it.bigCount }, { s, v -> s.bigCount = v }),
        pick("medium", "Medium tiles", "widgets", listOf("medium tiles"), (0..9).map { "$it" }, { it.medCount }, { s, v -> s.medCount = v }),
        toggle("workHours", "Work hours mode", "work", "work hours", "work mode", get = { it.workOn }, set = { s, v -> s.workOn = v; s.touchDrawer() }),
        toggle("discover", "Swipe right opens Discover", "web", "google discover", "discover", get = { it.googleDiscover }, set = { s, v -> s.googleDiscover = v }),
        toggle("aiNews", "AI news on the AI page", "book", "ai news", "ai papers", get = { it.aiReading }, set = { s, v -> s.aiReading = v }),
        toggle("quick", "Quick action tile", "bolt", "quick action", "quick action tile", get = { !it.qaHidden }, set = { s, v -> s.qaHidden = !v }),
        toggle("air", "Air quality for sensitive groups", "cloud", "air quality", "sensitive groups", get = { it.aqiSensitive }, set = { s, v -> s.aqiSensitive = v }),
    )

    fun find(key: String) = all.firstOrNull { it.key == key }
    fun read(store: Store, keys: Collection<String>): Map<String, String> = keys.mapNotNull { k -> find(k)?.let { k to it.get(store) } }.toMap()

    private val no = Regex("\\b(hide|off|disable|no|without|remove|stop|unlock|don't|dont)\\b")
    private val yes = Regex("\\b(show|on|enable|use|bring back|start|lock|with|want)\\b")

    /** "hide the search bar" is the search bar set to hidden. Null when no setting is named or it isn't clear what it should be. */
    fun match(text: String): Pair<Option, String>? {
        val s = text.lowercase()
        val o = all.maxBy { it.named(s) }.takeIf { it.named(s) > 0 } ?: if (Regex("^(un)?lock\\b.*\\b(home|tiles|screen)\\b").containsMatchIn(s)) find("locked")!! else return null
        val v = when {
            o.key == "search" -> if (no.containsMatchIn(s)) "4" else if (s.contains("bottom") || s.contains("under the dock") || s.contains("below the dock")) "3" else if (s.contains("clock")) "1" else if (s.contains("top")) "0" else if (s.contains("dock") || s.contains("show")) "2" else null
            o.toggle -> if (no.containsMatchIn(s)) "off" else if (yes.containsMatchIn(s)) "on" else null
            o.key == "iconSize" && s.contains("bigger") -> "2"
            o.key == "iconSize" && s.contains("smaller") -> "0"
            else -> o.choices.firstOrNull { (_, l) -> Regex("\\b${Regex.escape(l.lowercase().substringBefore(' '))}\\b").containsMatchIn(s) }?.first
        }
        return v?.let { o to it }
    }
}
