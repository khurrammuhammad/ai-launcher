package app.tiffin.launcher

import android.graphics.PorterDuff
import android.text.TextUtils
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.Collections

/** Settings: a list of places to go with a search over everything in them, and the pages under it. */
class SettingsActivity : PageActivity() {
    /** Set for a moment while the pages are read for search. */
    private var reading: String? = null
    private val page get() = reading ?: intent.getStringExtra("page") ?: MAIN

    override fun title() = if (page == MAIN) "" else nameOf(page)

    private fun nameOf(p: String) = when (p) {
        HOME -> "Home screen"; LOOK -> "Wallpaper & icons"; GLANCE -> "At a glance"; NEWS -> "News"; COPIES -> "Sync & backup"
        DRAWER -> "App drawer"; CURRENCIES -> "Currencies"; HIDDEN -> "Hidden apps"; SHELVES -> "Hidden shelves"; else -> "Settings"
    }

    /** The list of settings and the currencies keep their own state, so coming back leaves them alone. */
    override fun stale(): Boolean {
        if (body.childCount == 0) return true
        if (page == MAIN) { found = null; list(); return false }
        return page != CURRENCIES
    }
    override fun fillBody(): Boolean { if (page == CURRENCIES) currencies() else if (page == MAIN) directory() else return false; return true }
    override fun fill(col: LinearLayout) = when (page) {
        DRAWER -> drawer(col); HIDDEN -> hiddenApps(col); SHELVES -> hiddenShelves(col)
        HOME -> home(col); LOOK -> looks(col); GLANCE -> glance(col); NEWS -> news(col); COPIES -> copies(col); else -> Unit
    }

    // ---- the list of places

    private class Door(val name: String, val glyph: String, val color: Int, val value: () -> String, val go: () -> Intent)

    private fun act(c: Class<*>) = { Intent(this, c) }
    private fun doors(): List<Pair<String, List<Door>>> = listOf(
        "Launcher" to listOf(
            Door("Home screen", "grid", 0xFF2675ED.toInt(), { if (store.locked) "Locked" else if (store.arranged) "My own" else "By use" }, { of(this, HOME) }),
            Door("Wallpaper & icons", "image", 0xFF7751D8.toInt(), { if (store.tone.isNotEmpty()) "Matched" else if (store.themed) "Themed" else "Original" }, { of(this, LOOK) }),
            Door("App drawer", "apps", 0xFF159C96.toInt(), { if (store.drawerByLetter) "A to Z" else "Shelves" }, { of(this, DRAWER) }),
            Door("Search bar", "search", 0xFF64758F.toInt(), { listOf("At the top", "Under clock", "Above dock", "Below dock", "Hidden")[store.searchPos] }, act(SearchBarActivity::class.java)),
            Door("Quick action", "bolt", 0xFFEE8B21.toInt(), { if (store.qaHidden) "Hidden" else QuickAction.label(store).take(18) }, act(QuickActionActivity::class.java))),
        "Intelligence & feeds" to listOf(
            Door("Ask AI", "spark", 0xFF605BEA.toInt(), { Models.connected(store).size.let { if (it == 0) "Set up" else if (it == 1) "1 service" else "$it services" } }, act(AnswersActivity::class.java)),
            Door("AI Watch", "watch", 0xFF8A5BE8.toInt(), { Watches.all(store).count { it.live }.let { if (it == 0) "" else "$it running" } }, act(WatchSettingsActivity::class.java)),
            Door("At a glance", "calendar", 0xFF269FD8.toInt(), { if (locationWorks(this)) "Your location" else store.city?.name?.substringBefore(',')?.take(18) ?: "No city" }, { of(this, GLANCE) }),
            Door("News", "news", 0xFFE94660.toInt(), { if (store.googleDiscover) "Discover" else store.newsTopics.size.let { if (it == 1) "1 topic" else "$it topics" } }, { of(this, NEWS) })),
        "System" to listOf(
            Door("Setup guide", "star", 0xFF7751D8.toInt(), { "Step by step" }, act(SetupActivity::class.java)),
            Door("Permissions", "shield", 0xFF3680EA.toInt(), { Ask.offered(this).let { a -> "${a.count { it.on(this) }} of ${a.size} on" } }, act(PermissionsActivity::class.java)),
            Door("Sync & backup", "cloud", 0xFF219360.toInt(), { if (Sync.uri(this) == null) "Off" else if (Sync.error(this) != null) "Not saved" else "Sync on" }, { of(this, COPIES) }),
            Door("Check for updates", "refresh", 0xFF159C96.toInt(), { Updates.newer(this).firstOrNull()?.let { "${it.version} is ready" } ?: if (Updates.last(this) == 0L) "" else "Up to date" }, act(UpdateActivity::class.java)),
            Door("Problems", "bolt", 0xFFC4553B.toInt(), { "" }, act(SlipsActivity::class.java)),
            Door("About", "info", 0xFF66758D.toInt(), { versionOf(this) }, act(AboutActivity::class.java))))

    private lateinit var places: LinearLayout
    private var asked = ""
    private var shownFor: String? = null

    private fun directory() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(this, "Settings", 34f, look.text, true).apply { setPadding(dpi(4), 0, 0, dpi(14)); isAccessibilityHeading = true })
        val box = FrameLayout(this)
        val find = SearchField(this, pal, "Search settings").apply {
            background = GlassDrawable(look, dp(24f), false, dp(1f)); setTextColor(look.text); setHintTextColor(look.muted); setText(asked)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setOnEditorActionListener { v, _, _ -> getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(v.windowToken, 0); true }
        }
        box.addView(find, FrameLayout.LayoutParams(-1, -1))
        box.addView(ImageView(this).apply { setImageDrawable(Glyph("search", look.muted)) }, FrameLayout.LayoutParams(dpi(20), dpi(20), Gravity.CENTER_VERTICAL).apply { marginStart = dpi(16) })
        val clear = ImageView(this).apply {
            setImageDrawable(Glyph("close", look.muted)); setPadding(dpi(16), dpi(16), dpi(16), dpi(16)); contentDescription = "Clear the search"
            background = ripple(look.press, null, rect(-1, dp(24f))); setOnClickListener { find.setText("") }; visibility = if (asked.isEmpty()) View.GONE else View.VISIBLE
        }
        box.addView(clear, FrameLayout.LayoutParams(dpi(48), dpi(48), Gravity.END))
        col.addView(box, LinearLayout.LayoutParams(-1, dpi(48)).apply { bottomMargin = dpi(4) })
        places = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(places, LinearLayout.LayoutParams(-1, -2))
        val sv = ScrollView(this).apply { clipToPadding = false; isVerticalScrollBarEnabled = false; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dpi(18)); overScrollMode = View.OVER_SCROLL_NEVER; setPadding(dpi(16), dpi(2), dpi(16), 0); addView(col) }
        scroller = sv
        body.addView(sv, column())
        // The keyboard waits until the field is tapped.
        root.isFocusableInTouchMode = true
        shownFor = null
        list()
        find.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) { asked = s.toString(); clear.visibility = if (asked.isEmpty()) View.GONE else View.VISIBLE; list() }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
    }

    private fun list() {
        val q = asked.trim()
        places.removeAllViews()
        if (q.isEmpty()) {
            Updates.newer(this).firstOrNull()?.let { r -> places.addView(View(this), LinearLayout.LayoutParams(-1, dpi(10))); card(places, null) { link("AI Launcher ${r.version} is ready", "See what's new", icon = BadgeDrawable(this@SettingsActivity, "refresh", 0xFF159C96.toInt())) { startActivity(Intent(this@SettingsActivity, UpdateActivity::class.java)) } } }
            for ((name, all) in doors()) card(places, name) { for (d in all) link(d.name, d.value(), icon = BadgeDrawable(this@SettingsActivity, d.glyph, d.color)) { startActivity(d.go()) } }
        } else {
            val hits = search(q)
            if (hits.isEmpty()) note(places, "Nothing in the settings matches “$q”.")
            else card(places, if (hits.size == 1) "1 setting" else "${hits.size} settings") { for (h in hits) {
                val r = row(h.name, h.under, BadgeDrawable(this@SettingsActivity, h.door.glyph, h.door.color), 31)
                r.addView(ImageView(this@SettingsActivity).apply { setImageDrawable(Glyph("right", withAlpha(look.muted, 0xB0))) }, LinearLayout.LayoutParams(dpi(18), dpi(18)))
                r.background = ripple(look.press, null, rect(-1, 0f))
                r.setOnClickListener { startActivity(h.go()) }
            } }
        }
        if (q != shownFor) { if (shownFor != null) scroller?.scrollTo(0, 0); shownFor = q }
    }

    // ---- searching

    private class Found(val name: String, val under: String, val door: Door, val go: () -> Intent)
    private var found: List<Found>? = null

    /** Everything there is to set right now. The pages here are read as they are, so a setting that isn't on offer isn't found either. */
    private fun every(): List<Found> = found ?: ArrayList<Found>().also { out ->
        val doors = doors().flatMap { it.second }
        for (d in doors) out.add(Found(d.name, "Settings", d, d.go))
        fun door(n: String) = doors.first { it.name == n }
        val kept = LinkedHashMap(rows)
        for (p in listOf(HOME, LOOK, DRAWER, GLANCE, NEWS, COPIES)) {
            val d = door(nameOf(p))
            rows.clear(); reading = p
            try { fill(LinearLayout(this)) } finally { reading = null }
            for (n in rows.keys) out.add(Found(n, d.name, d) { of(this, p).putExtra(SHOW, n) })
        }
        rows.clear(); rows.putAll(kept)
        fun more(d: String, vararg names: String) = names.forEach { n -> out.add(Found(n, d, door(d)) { door(d).go().putExtra(SHOW, n) }) }
        more("Search bar", "On the home screen", "Background", "Corners", "Width", "Height", "Text", "A tap opens", "Ask AI button", "Google Lens button", "Voice search button")
        more("Quick action", "Show on the home screen", "Add another")
        more("Ask AI", "Usage and cost", "Search the web", "AI papers and news", "Share app names when creating", "Who listens", "Tidy up what I say", "Words to know", "Save chats", "Delete all chats")
        for (s in Service.entries) out.add(Found(s.title, "Ask AI", door("Ask AI")) { Intent(this, AnswersActivity::class.java).putExtra("service", s.id) })
        more("Permissions", *Ask.offered(this).map { it.short }.toTypedArray())
        more("Check for updates", "Look for updates every week", "All versions")
        more("Problems", "Tell me when the home app changes")
        more("About", "AI Launcher source code", "No account, no ads, no tracking")
        val looks = door("Wallpaper & icons")
        for (n in listOf("Style", "Change an app")) out.add(Found(if (n == "Style") "Icon style" else n, "Icons and names", looks) { Intent(this, IconsActivity::class.java).putExtra(SHOW, n) })
        found = out
    }

    private fun search(q: String): List<Found> {
        val words = Search.fold(q).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        fun score(f: Found): Int {
            val name = Search.fold(f.name); val names = name.split(' ', '-'); val under = Search.fold(f.under); val also = ALSO[f.name].orEmpty().split(' ')
            var n = if (name.startsWith(words.joinToString(" "))) 5 else 0
            for (w in words) n += when {
                names.any { it.startsWith(w) } -> 6
                also.any { it.startsWith(w) } -> 4
                w.length > 2 && name.contains(w) -> 2
                under.split(' ').any { it.startsWith(w) } -> 1
                else -> return 0
            }
            return n
        }
        return every().map { it to score(it) }.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }.distinctBy { it.name + it.under }.take(30)
    }

    // ---- pages

    private fun home(col: LinearLayout) {
        if (Recents.empty(this)) card(col, "Recent apps") { link("Recent apps look empty", "Honor's Stacked style only works with its own home screen") { Recents.explain(this@SettingsActivity) } }
        card(col, "Arrangement") {
            choice("Tiles", listOf("By use", "My own"), if (store.arranged) 1 else 0) { i -> arrange(i == 1) }
            if (store.arranged) row("Drag to arrange", "Hold a tile to move it, or hold it still for its menu. Its sides pull out to resize it.")
            else {
                stepper("Big tiles", "Your most used apps", store.bigCount, 0..4) { store.bigCount = it }
                stepper("Medium tiles", "The next most used", store.medCount, 0..9) { store.medCount = it }
            }
            toggle("Lock layout", "Nothing can be moved, resized or removed by accident.", store.locked) { store.locked = it }
            toggle("Shortcuts on big tiles", null, store.tileActions) { store.tileActions = it; store.save() }
        }
        card(col, "Make your own") { link("Create with AI", "Describe a card, folder or change") { startActivity(MakerActivity.of(this@SettingsActivity)) } }
        val folds = Fold.canFold(this)
        if (folds || Fold.big(this)) card(col, if (folds) "Unfolded" else "Big screen") {
            toggle("Two pages side by side", null, store.foldTwo) { store.foldTwo = it; build() }
            if (store.foldTwo) {
                if (folds) toggle("Clock stand", "Half open on a table, the clock fills the upper half.", store.foldStand) { store.foldStand = it }
                for ((k, name, sub) in listOf(Triple("media", "Now playing", "Needs notification access."), Triple("hours", "Weather for the next hours", null), Triple("recent", "Where you left off", "Needs usage access."), Triple("pairs", "Side by side", "Pairs of apps that open together.")))
                    if (k != "media" || Ask.BADGES.built(this@SettingsActivity)) toggle(name, sub, k in store.foldCards) { on -> store.foldCards = if (on) store.foldCards + k else store.foldCards - k }
            }
            if (Fold.hidesDock(this@SettingsActivity)) toggle("Show Honor's dock", "Under AI Launcher's own dock, and in your apps.", store.foldDock) { store.foldDock = it }
            toggle(if (folds) "Turn with the phone" else "Turn with the tablet", "Only while auto-rotate is on.", store.foldTurn) { store.foldTurn = it; requestedOrientation = Fold.turn(this@SettingsActivity, store) }
        }
    }

    /** Says what happens to the tiles that are there before anything moves. Undo on the home screen brings the old arrangement back. */
    private fun arrange(own: Boolean) {
        if (own == store.arranged) return
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this).setTitle(if (own) "Arrange tiles yourself?" else "Arrange tiles by use?")
            .setMessage(if (own) "The tiles on your first page stay as they are now, and move only when you move them. Their sizes no longer follow what you open."
                else "The tiles on your first page are sorted and sized by what you open most. The places you gave them there are lost. Your other pages stay as they are.")
            .setPositiveButton(if (own) "My own" else "By use") { _, _ ->
                History.push(History.now(store, "Tiles arranged"))
                if (own) { store.homeItems().forEach { if (it.page == 0) { it.col = -1; it.row = -1 } }; store.qaCell = intArrayOf(-1, -1, 0) }
                store.arranged = own
                store.save(); History.fresh = if (own) "Tiles stay where you put them" else "Tiles arranged by use"
                build()
            }.setNegativeButton("Cancel") { _, _ -> build() }.setOnCancelListener { build() }.show()
    }

    private fun looks(col: LinearLayout) {
        card(col, "Wallpaper") {
            link("Wallpaper studio", "Make one, or use a photo") { HomeActivity.wantsStudio = true; startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); finish() }
            toggle("Match the wallpaper's colour", "Glass, icons and buttons take on its main colour.", store.tone.isNotEmpty()) { store.tone = if (it) "auto" else "" }
        }
        card(col, "Icons") {
            toggle("Themed icons", null, store.themed) { store.themed = it; store.touchDrawer() }
            link("Icons and names", Icons.packs(this@SettingsActivity).firstOrNull { it.first == Icons.chosen }?.second ?: "Packs and single apps") { startActivity(Intent(this@SettingsActivity, IconsActivity::class.java)) }
        }
        card(col, "Glass") {
            if (!store.plainGlass) choice("Tiles on the wallpaper", listOf("Automatic", "Clear", "Dense"), store.glass) { store.glass = it }
            toggle("Reduce transparency", "Glass turns solid and nothing is blurred. Easier to read, and lighter on the battery.", store.plainGlass) { store.plainGlass = it; window.decorView.post { recreate() } }
        }
    }

    private fun glance(col: LinearLayout) {
        card(col, "Greeting") { link("Name in the greeting", store.userName.ifEmpty { "None" }, false) { Flavor.nameDialog(this@SettingsActivity) } }
        card(col, "Weather") {
            link("City for weather", if (locationWorks(this@SettingsActivity)) "Your location" else store.city?.name?.substringBefore(',') ?: "Not set") { startActivity(Intent(this@SettingsActivity, CityActivity::class.java)) }
            toggle("Air quality for sensitive groups", "Shown from 101. When this is off, from 151.", store.aqiSensitive) { store.aqiSensitive = it; build() }
            airPreview()
        }
        card(col, "Exchange rates") {
            link("Base currency", store.baseCurrency) { pickBase() }
            link("Currencies", store.currencies.joinToString(", ").ifEmpty { "None" }) { open(CURRENCIES) }
        }
    }

    private fun news(col: LinearLayout) {
        card(col, "A swipe to the right") {
            toggle("Open Google's Discover instead", "Your own feed, in the Google app. Android's Back brings you home.", store.googleDiscover) { store.googleDiscover = it; build() }
            if (!store.googleDiscover) link("Topics", store.newsTopics.joinToString(", ") { News.name(it) }) { News.pickTopics(this@SettingsActivity, store) { build() } }
        }
    }

    private fun copies(col: LinearLayout) {
        card(col, null) {
            link("Sync with Google Drive", if (Sync.uri(this@SettingsActivity) == null) "Off" else if (Sync.error(this@SettingsActivity) != null) "Not saved" else "On") { startActivity(Intent(this@SettingsActivity, SyncActivity::class.java)) }
            link("Backup", "Save or restore a file") { startActivity(Intent(this@SettingsActivity, BackupActivity::class.java)) }
        }
        note(col, "Sync keeps your layout and settings in a file in your own Drive, for your other phones. A backup is a copy you save yourself.")
    }

    private fun drawer(col: LinearLayout) {
        fun changed(f: () -> Unit) { f(); store.touchDrawer() }
        // The settings that only change the shelves are left out while the drawer has none.
        val shelves = !store.drawerByLetter
        card(col, "Style") {
            choice("Drawer style", listOf("Shelves", "Alphabetical"), if (shelves) 0 else 1) { changed { store.drawerByLetter = it == 1 }; build() }
            toggle("Swipe up to type", null, store.swipeTypes) { store.swipeTypes = it }
        }
        if (shelves) card(col, "Shelves") {
            choice("Apps on a shelf come in order of", listOf("Most opened", "Most time", "A to Z"), store.shelfSort) { changed { store.shelfSort = it } }
            choice("Rows when folded", listOf("One", "Two"), store.shelfRows - 1) { changed { store.shelfRows = it + 1 } }
            val off = ShelfModel(store).shelves.count { it.hidden }
            link("Hidden shelves", if (off == 0) "None" else "$off hidden") { open(SHELVES) }
        }
        card(col, "Look") {
            if (shelves) choice("Columns in shelves", listOf("4", "5", "6"), store.shelfCols - 4) { changed { store.shelfCols = it + 4 } }
            choice("Columns in All apps", listOf("4", "5", "6", "7"), store.drawerCols - 4) { changed { store.drawerCols = it + 4 } }
            choice("Icon size", listOf("Small", "Medium", "Large"), store.iconSize) { changed { store.iconSize = it } }
            toggle("Labels", null, store.drawerLabels) { changed { store.drawerLabels = it } }
            choice("Background", listOf("Frosted glass", "Solid dark"), if (store.drawerSolid) 1 else 0) { changed { store.drawerSolid = it == 1 } }
        }
        if (shelves) card(col, "Work hours") {
            toggle("Work hours mode", "Work comes first. Social, Media and Games move down and fade.", store.workOn) { changed { store.workOn = it }; build() }
            if (store.workOn) {
                days()
                link("Start", clock(store.workStart), false) { time(store.workStart) { changed { store.workStart = it }; build() } }
                link("End", clock(store.workEnd), false) { time(store.workEnd) { changed { store.workEnd = it }; build() } }
            }
        }
        card(col, "Apps") {
            val n = store.hidden.size
            link("Hidden apps", if (n == 0) "None" else "$n hidden") { open(HIDDEN) }
        }
    }

    private fun hiddenApps(col: LinearLayout) {
        if (!AppRepo.complete) AppRepo.load(this)
        val list = store.hidden.map { it to AppRepo.findByKey(it) }.sortedBy { it.second?.label?.lowercase() ?: "~" }
        if (list.isEmpty()) { note(col, "Nothing is hidden. To hide an app, long-press it and choose Hide."); return }
        card(col, null) {
            for ((key, e) in list) {
                val r = row(e?.label ?: key.substringBefore('/'), if (e == null) "No longer installed" else null, icon = e?.let { IconCache.forApp(this@SettingsActivity, it, pal, false) })
                r.addView(pill("Unhide") { store.setHidden(key, false); build() })
            }
        }
        note(col, "Unhidden apps go back on their shelf in the drawer.")
    }

    private fun hiddenShelves(col: LinearLayout) {
        val model = ShelfModel(store)
        val list = model.shelves.filter { it.hidden }
        if (list.isEmpty()) { note(col, "No shelves are hidden. To hide one, long-press its name in the drawer."); return }
        card(col, null) {
            for (s in list) row(s.name, null).addView(pill("Unhide") { model.setHidden(s.id, false); store.touchDrawer(); build() })
        }
    }

    private fun pickBase() {
        val every = Money.codes(store).ifEmpty { (store.currencies + store.baseCurrency + "USD" + localCurrency(this)).distinct() }
        // The ones already in use come first.
        val first = (listOf(store.baseCurrency, localCurrency(this)) + store.currencies).distinct().filter { it in every }
        showPicker(this, pal, "Base currency", (first + every.filter { it !in first }).map { PickRow(it, Money.name(it), it) }, false, setOf(store.baseCurrency)) { k ->
            k.firstOrNull()?.let { store.baseCurrency = it; body.removeAllViews(); build() }
        }
    }

    // ---- currencies

    private val chosen = ArrayList<String>()
    private var query = ""
    private var shown: List<Any> = emptyList()

    private fun currencies() {
        chosen.clear(); chosen.addAll(store.currencies)
        val every = Money.codes(store)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val find = SearchField(this, pal, "Search currencies").apply {
            background = GlassDrawable(look, dp(24f), false, dp(1f))
            setTextColor(look.text); setHintTextColor(withAlpha(look.text, 0x99))
        }
        val box = FrameLayout(this)
        box.addView(find, FrameLayout.LayoutParams(-1, -1))
        box.addView(ImageView(this).apply { setImageResource(R.drawable.ic_search); setColorFilter(look.sub, PorterDuff.Mode.SRC_IN) },
            FrameLayout.LayoutParams(dpi(20), dpi(20), Gravity.CENTER_VERTICAL).apply { marginStart = dpi(16) })
        val base = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card(base, null) { link("Base currency", store.baseCurrency + ", " + Money.name(store.baseCurrency)) { pickBase() } }
        col.addView(base, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dpi(14), 0, dpi(14), 0) })
        col.addView(box, LinearLayout.LayoutParams(-1, dpi(48)).apply { setMargins(dpi(14), dpi(4), dpi(14), dpi(10)) })
        val rv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@SettingsActivity)
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
            setPadding(dpi(14), 0, dpi(14), 0)
        }
        scroller = rv
        col.addView(rv, LinearLayout.LayoutParams(-1, 0, 1f))
        body.addView(col, column())

        val ad = CurrencyAdapter()
        fun list() {
            val q = Search.fold(query)
            fun hit(c: String) = q.isEmpty() || Search.fold(c).startsWith(q) || Search.fold(Money.name(c)).contains(q)
            val rest = every.filter { it !in chosen }
            shown = if (q.isNotEmpty()) (chosen + rest).filter { hit(it) }.ifEmpty { listOf(Head("No currency matches")) }
            else listOf(Head(if (chosen.isEmpty()) "None chosen, so home shows no rates" else "On your home screen, drag to reorder")) + chosen +
                (if (every.isEmpty()) listOf(Head("Connect to the internet to load every currency")) else listOf(Head("All currencies")) + rest)
        }
        ad.toggle = { code, on ->
            if (on) { if (code !in chosen) chosen.add(code) } else chosen.remove(code)
            store.currencies = ArrayList(chosen)
            // Let the switch finish sliding before its row moves.
            rv.postDelayed({ list(); ad.notifyDataSetChanged() }, 220)
        }
        val drag = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun isLongPressDragEnabled() = false
            override fun onSwiped(h: RecyclerView.ViewHolder, d: Int) {}
            override fun onMove(r: RecyclerView, a: RecyclerView.ViewHolder, b: RecyclerView.ViewHolder): Boolean {
                val i = a.bindingAdapterPosition - 1; val j = b.bindingAdapterPosition - 1
                if (i !in chosen.indices || j !in chosen.indices) return false
                Collections.swap(chosen, i, j)
                shown = shown.toMutableList().also { Collections.swap(it, i + 1, j + 1) }
                ad.notifyItemMoved(i + 1, j + 1)
                a.itemView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                return true
            }
            override fun onSelectedChanged(h: RecyclerView.ViewHolder?, s: Int) { super.onSelectedChanged(h, s); h?.itemView?.animate()?.scaleX(1.03f)?.scaleY(1.03f)?.setDuration(120)?.start() }
            override fun clearView(r: RecyclerView, h: RecyclerView.ViewHolder) {
                super.clearView(r, h)
                h.itemView.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                store.currencies = ArrayList(chosen)
            }
        })
        ad.grab = { drag.startDrag(it) }
        drag.attachToRecyclerView(rv)
        list()
        rv.adapter = ad
        find.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) { query = s.toString(); list(); ad.notifyDataSetChanged(); rv.scrollToPosition(0) }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
    }

    private class Head(val s: String)

    private inner class CurrencyAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var toggle: (String, Boolean) -> Unit = { _, _ -> }
        var grab: (RecyclerView.ViewHolder) -> Unit = {}
        override fun getItemCount() = shown.size
        override fun getItemViewType(i: Int) = if (shown[i] is Head) 0 else 1

        @SuppressLint("ClickableViewAccessibility")
        override fun onCreateViewHolder(p: ViewGroup, type: Int): RecyclerView.ViewHolder {
            if (type == 0) return object : RecyclerView.ViewHolder(text(p.context, "", 13f, withAlpha(look.text, 0xA0), true).apply {
                layoutParams = RecyclerView.LayoutParams(-1, -2); setPadding(dpi(8), dpi(14), dpi(8), dpi(8))
            }) {}
            val r = CurrencyRow(this@SettingsActivity, look)
            r.layoutParams = RecyclerView.LayoutParams(-1, dpi(60)).apply { bottomMargin = dpi(6) }
            val h = object : RecyclerView.ViewHolder(r) {}
            r.handle.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) grab(h); false }
            return h
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
            val o = shown[i]
            if (o is Head) { (h.itemView as TextView).text = o.s; return }
            val code = o as String
            (h.itemView as CurrencyRow).bind(code, code in chosen, query.isEmpty() && code in chosen) { on -> toggle(code, on) }
        }
    }

    private class CurrencyRow(ctx: Context, look: Look) : LinearLayout(ctx) {
        val handle = ImageView(ctx).apply { setImageResource(R.drawable.ic_drag); setColorFilter(look.sub, PorterDuff.Mode.SRC_IN); setPadding(ctx.dpi(12), ctx.dpi(12), ctx.dpi(8), ctx.dpi(12)); contentDescription = "Drag to reorder" }
        private val symbol = text(ctx, "", 16f, look.text, true).apply { gravity = Gravity.CENTER; background = rect(0x1FFFFFFF, ctx.dp(19f)) }
        private val name = text(ctx, "", 15.5f, look.text).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        private val sub = text(ctx, "", 12f, withAlpha(look.text, 0xA0))
        private val switch = Switch(ctx)
        init {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = GlassDrawable(look, ctx.dp(20f), false, ctx.dp(1f))
            setPadding(ctx.dpi(6), 0, ctx.dpi(14), 0)
            addView(handle, LayoutParams(ctx.dpi(44), ctx.dpi(48)))
            addView(symbol, LayoutParams(ctx.dpi(38), ctx.dpi(38)).apply { marginStart = ctx.dpi(4) })
            addView(LinearLayout(ctx).apply { orientation = VERTICAL; addView(name); addView(sub) }, LayoutParams(0, -2, 1f).apply { marginStart = ctx.dpi(12) })
            addView(switch)
            setOnClickListener { switch.toggle() }
        }
        fun bind(code: String, on: Boolean, drag: Boolean, done: (Boolean) -> Unit) {
            handle.visibility = if (drag) VISIBLE else GONE
            symbol.text = Money.symbols[code]?.take(3) ?: code.take(1)
            name.text = Money.name(code); sub.text = code
            switch.setOnCheckedChangeListener(null)
            switch.isChecked = on
            switch.jumpDrawablesToCurrentState()
            switch.contentDescription = Money.name(code)
            switch.setOnCheckedChangeListener { _, c -> done(c) }
        }
    }

    private fun open(p: String) = startActivity(of(this, p))

    companion object {
        const val MAIN = "main"; const val DRAWER = "drawer"; const val CURRENCIES = "currencies"; const val HIDDEN = "hidden"; const val SHELVES = "shelves"
        const val HOME = "home"; const val LOOK = "look"; const val GLANCE = "glance"; const val NEWS = "news"; const val COPIES = "copies"

        /** Other words people use for a setting. */
        private val ALSO = mapOf(
            "Home screen" to "layout tiles arrange desktop fold", "Wallpaper & icons" to "theme colours colors look background appearance", "App drawer" to "apps list shelves categories folders",
            "Search bar" to "google pill", "Quick action" to "button tile torch timer", "Ask AI" to "answers claude openai chatgpt gemini grok api key models subscription assistant", "AI Watch" to "watches monitor alert track price stock notify quiet hours summary digest", "At a glance" to "weather clock rates money greeting",
            "News" to "feed discover", "Permissions" to "access allow privacy", "Sync & backup" to "drive cloud restore export", "About" to "version licence license", "Problems" to "crash stopped error bug report anr freeze home default switched", "Tell me when the home app changes" to "default launcher notification switched", "Check for updates" to "upgrade new version release changelog download install latest", "Look for updates every week" to "automatic upgrade notify", "All versions" to "releases github history changelog",
            "Lock layout" to "freeze fixed move unlock edit", "Tiles" to "arrange order sort automatic manual", "Big tiles" to "size count number", "Medium tiles" to "size count number", "Drag to arrange" to "move resize",
            "Create with AI" to "card widget countdown list habit describe", "Two pages side by side" to "unfolded split screen beside dual fold tablet", "Side by side" to "beside split screen pair two multitask", "Clock stand" to "table dock flex fold",
            "Turn with the phone" to "rotate rotation landscape", "Turn with the tablet" to "rotate rotation landscape", "Now playing" to "music media", "Where you left off" to "recent apps", "Wallpaper studio" to "background photo generate",
            "Tiles on the wallpaper" to "glass readable contrast darker dim see through transparency legible", "Match the wallpaper's colour" to "color accent tint dynamic material", "Themed icons" to "monochrome material", "Icons and names" to "icon pack rename label", "Reduce transparency" to "blur glass solid opaque accessibility contrast battery",
            "Swipe up to type" to "keyboard search", "Labels" to "names text", "Hidden apps" to "unhide show", "Hidden shelves" to "unhide show", "Work hours mode" to "focus schedule", "Background" to "solid frosted blur",
            "Name in the greeting" to "user hello", "City for weather" to "location place temperature", "Air quality for sensitive groups" to "aqi pollution smoke", "Base currency" to "money exchange rate dollar", "Currencies" to "money exchange rates",
            "Topics" to "sources interests", "Open Google's Discover instead" to "feed google", "Sync with Google Drive" to "cloud", "Backup" to "restore export import file", "Usage and cost" to "spending tokens price bill money",
            "Search the web" to "online browse sources", "AI papers and news" to "hugging face hacker reading", "Who listens" to "dictation voice microphone speech gemini", "Tidy up what I say" to "dictation voice speech", "Words to know" to "dictation vocabulary names spelling",
            "Save chats" to "history conversations", "Delete all chats" to "history clear erase", "Icon style" to "themed original pack")
        fun of(c: Context, page: String): Intent = Intent(c, SettingsActivity::class.java).putExtra("page", page)
    }
}
