package app.tiffin.launcher

import android.graphics.PorterDuff
import android.text.TextUtils
import com.google.android.material.materialswitch.MaterialSwitch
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
import android.widget.TextView
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.Collections

/** Launcher settings, and the pages under it. */
class SettingsActivity : PageActivity() {
    private val page get() = intent.getStringExtra("page") ?: MAIN

    override fun title() = when (page) {
        DRAWER -> "Drawer settings"; CURRENCIES -> "Currencies"; HIDDEN -> "Hidden apps"; SHELVES -> "Hidden shelves"; else -> "Launcher settings"
    }

    /** The currency list keeps its own state, so coming back to it leaves it alone. */
    override fun stale() = page != CURRENCIES || body.childCount == 0
    override fun fillBody(): Boolean { if (page == CURRENCIES) currencies(); return page == CURRENCIES }
    override fun fill(col: LinearLayout) = when (page) { DRAWER -> drawer(col); HIDDEN -> hiddenApps(col); SHELVES -> hiddenShelves(col); else -> main(col) }

    // ---- pages

    private fun main(col: LinearLayout) {
        card(col, "Home screen tiles") {
            choice("Layout", listOf("By use", "My own"), if (store.arranged) 1 else 0) { i ->
                if (i == 1 && !store.arranged) { store.homeItems().forEach { if (it.page == 0) { it.col = -1; it.row = -1 } }; store.qaCell = intArrayOf(-1, -1, 0) }
                store.arranged = i == 1
                store.save(); build()
            }
            if (store.arranged) row("Drag to arrange", "Hold a tile on the home screen and move it. Hold it still for its menu, and pull its sides to resize it")
            else {
                stepper("Big tiles", "Your most used apps", store.bigCount, 0..4) { store.bigCount = it }
                stepper("Medium tiles", "The next most used", store.medCount, 0..9) { store.medCount = it }
            }
            link("Wallpaper studio", "Make a wallpaper and match AI Launcher's colours to it") { HomeActivity.wantsStudio = true; startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); finish() }
            toggle("Colours from the wallpaper", "Glass, icons and buttons take on its main colour", store.tone.isNotEmpty()) { store.tone = if (it) "auto" else "" }
            toggle("Themed icons", "One colour glyphs that match your wallpaper", store.themed) { store.themed = it; store.touchDrawer() }
            link("Icons and names", Icons.packs(this@SettingsActivity).firstOrNull { it.first == Icons.chosen }?.second ?: "Icon packs, and single apps your own way") { startActivity(Intent(this@SettingsActivity, IconsActivity::class.java)) }
            toggle("Shortcuts on big tiles", "What an app offers, such as a new message, right on its tile", store.tileActions) { store.tileActions = it; store.save() }
            toggle("Lock the layout", "Nothing can be moved, resized or removed by accident", store.locked) { store.locked = it }
        }
        card(col, "Make your own") { link("Create with AI", "Cards, folders and changes, just by describing them") { startActivity(MakerActivity.of(this@SettingsActivity)) } }
        if (Fold.canFold(this)) card(col, "Unfolded") {
            toggle("Two pages side by side", "The clock and a board on the left, your tiles on the right", store.foldTwo) { store.foldTwo = it; build() }
            if (store.foldTwo) {
                toggle("Clock stand", "Turned sideways and half open on a table, the clock fills the upper half", store.foldStand) { store.foldStand = it }
                for ((k, name, sub) in listOf(Triple("media", "Now playing", "Needs notification access"), Triple("hours", "Weather for the next hours", null), Triple("recent", "Where you left off", "Needs usage access"), Triple("pairs", "Side by side", "Pairs of apps that open together")))
                    toggle(name, sub, k in store.foldCards) { on -> store.foldCards = if (on) store.foldCards + k else store.foldCards - k }
            }
            if (Fold.hidesDock(this@SettingsActivity)) toggle("Show Honor's dock", "Under AI Launcher's own dock, and in your apps", store.foldDock) { store.foldDock = it }
            toggle("Turn with the phone", "Only while it is unfolded and auto-rotate is on", store.foldTurn) { store.foldTurn = it }
        }
        card(col, "News, a swipe to the right") {
            toggle("Open Google's Discover instead", "Your own feed, in the Google app. Go back with Android's Back", store.googleDiscover) { store.googleDiscover = it; build() }
            if (!store.googleDiscover) link("Topics", store.newsTopics.joinToString(", ") { News.name(it) }) { News.pickTopics(this@SettingsActivity, store) { build() } }
        }
        card(col, "Weather") {
            toggle("Unhealthy for sensitive groups", "Show air quality under the weather from 101. When this is off, it shows from 151", store.aqiSensitive) { store.aqiSensitive = it; build() }
            airPreview()
        }
        card(col, "More") {
            link("Search bar", "Its place, look, buttons and what a tap opens") { startActivity(Intent(this@SettingsActivity, SearchBarActivity::class.java)) }
            link("Base currency", store.baseCurrency + ", " + Money.name(store.baseCurrency)) { pickBase() }
            link("Currencies", store.currencies.joinToString(", ").ifEmpty { "None" }) { open(CURRENCIES) }
            link("App drawer", "Shelves, layout, work hours and hidden apps") { open(DRAWER) }
        }
        Flavor.settings(this, col)
    }

    private fun drawer(col: LinearLayout) {
        fun changed(f: () -> Unit) { f(); store.touchDrawer() }
        // The settings that only change the shelves are left out while the drawer has none.
        val shelves = !store.drawerByLetter
        card(col, "Style") {
            choice("Drawer style", listOf("Shelves", "Alphabetical"), if (shelves) 0 else 1) { changed { store.drawerByLetter = it == 1 }; build() }
            toggle("Swipe up to type", "The keyboard opens with the drawer, so you can search at once", store.swipeTypes) { store.swipeTypes = it }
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
            toggle("Labels", "App names under the icons", store.drawerLabels) { changed { store.drawerLabels = it } }
            choice("Background", listOf("Frosted glass", "Solid dark"), if (store.drawerSolid) 1 else 0) { changed { store.drawerSolid = it == 1 } }
        }
        if (shelves) card(col, "Work hours") {
            toggle("Work hours mode", "Work comes first. Social, Media and Games move down and fade", store.workOn) { changed { store.workOn = it }; build() }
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
        body.addView(col, FrameLayout.LayoutParams(-1, -1))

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
        private val switch = MaterialSwitch(ctx)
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
        fun of(c: Context, page: String): Intent = Intent(c, SettingsActivity::class.java).putExtra("page", page)
    }
}
