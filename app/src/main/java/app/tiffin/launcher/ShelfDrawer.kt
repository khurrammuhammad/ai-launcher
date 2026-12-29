package app.tiffin.launcher

import android.animation.TimeAnimator
import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/** The app drawer: search on top, then a scrolling stack of glass shelves, with an A to Z page of every app at the end. */
class ShelfDrawer(private val act: Activity, private val store: Store, private val host: Host) : FrameLayout(act), ShelfView.Callbacks {
    interface Host {
        fun onDrawerApp(e: AppEntry, v: View, at: Rect)
        fun onDrawerAppMenu(e: AppEntry, anchor: Rect)
        fun onShelfMenu(ui: ShelfUi, anchor: Rect)
        fun onNewShelf()
        fun onDrawerSettings()
        fun onSearchTapped()
        fun onHit(h: Hit)
        /** The assistant a search can be handed to, or null when there is none. */
        fun assistant(): String?
        fun onPauseWork(on: Boolean)
        fun onDrawerProgress(p: Float)
        fun onDrawerOpened()
        fun onDrawerClosed()
    }

    private sealed class Row(val key: String) {
        class Shelves(val a: ShelfUi, val b: ShelfUi?) : Row(a.id)
        object All : Row("#all")
        object New : Row("#new")
    }

    private val look = Look(false)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val searcher = Executors.newSingleThreadExecutor()

    var model = ShelfModel(store)
        private set
    var shelves: List<ShelfUi> = emptyList()
        private set
    private var pal = Pal(act)
    private var style = DrawerStyle(act, store, pal)
    private var usage = UsageSnapshot.EMPTY
    private var rows: List<Row> = emptyList()
    private var all: List<AppEntry> = emptyList()
    private var letterAt: Map<Char, Int> = emptyMap()
    private var open = LinkedHashSet<String>()
    private var signature = ""
    private var working = false
    private var seenVersion = store.drawerVersion
    private var stale = false

    // ---- views

    private val scrim = View(act)
    private val sheet = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val workLabel = text(act, "Work hours", 12f, look.sub, true).apply {
        setPadding(act.dpi(20), 0, act.dpi(20), act.dpi(7))
        softShadow(look)
        visibility = GONE
    }
    private val pill = FrameLayout(act).apply { background = GlassDrawable(look, act.dp(25f)) }
    private val field = SearchField(act, pal, "Search, calculate or ask AI").apply {
        background = null
        setTextColor(look.text); setHintTextColor(withAlpha(look.text, 0x99))
        highlightColor = 0x558FC2FF
        setPadding(act.dpi(46), 0, act.dpi(44), 0)
    }
    private val clear = icon(R.drawable.ic_close, "Clear search", 12).apply { visibility = GONE; setOnClickListener { field.setText("") } }
    private val gear = icon(R.drawable.ic_gear, "Drawer settings", 13).apply {
        background = GlassDrawable(look, act.dp(25f))
        setOnClickListener { host.onDrawerSettings() }
    }
    private val header = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val pages = FrameLayout(act)

    private val shelfLayout: LinearLayoutManager = object : LinearLayoutManager(act) {
        override fun onLayoutCompleted(s: RecyclerView.State?) { super.onLayoutCompleted(s); shelfPlace.laidOut(shelfList) }
    }.apply { initialPrefetchItemCount = 4 }
    private val shelfList: RecyclerView = list(shelfLayout)
    private val allLayout: GridLayoutManager = object : GridLayoutManager(act, style.cols) {
        override fun onLayoutCompleted(s: RecyclerView.State?) { super.onLayoutCompleted(s); letterPlace.laidOut(allList) }
    }
    private val allList: RecyclerView = list(allLayout)
    private val allPage = FrameLayout(act)
    private val allTitle = text(act, "All apps", 17f, look.text, true).apply { gravity = Gravity.CENTER_VERTICAL }
    private val toShelves = icon(R.drawable.ic_back, "Back to shelves", 11).apply { setOnClickListener { show(SHELVES) } }
    private val strip = AlphaStrip(act, look)
    private val resultLayout = LinearLayoutManager(act)
    private val resultList = list(resultLayout)

    /** Unfolded: the shelves are on the left half, and all apps on the right one. */
    private var wide = false
    private val split get() = wide && !byLetter
    private fun styleNow() = DrawerStyle(act, store, pal, split, wide)

    fun setSplit(on: Boolean) {
        wide = on
        endSlide()
        style = styleNow()
        allLayout.spanCount = style.cols
        shapePages()
        shelfPlace.read(); letterPlace.read()
        signature = ""
        rebuild()
    }

    /** Gives each list its half, or the whole width. */
    private fun shapePages() {
        val half = if (split) resources.displayMetrics.widthPixels / 2 else -1
        for ((v, side) in listOf(shelfList to Gravity.START, resultList to Gravity.START, allPage to Gravity.END)) v.layoutParams = LayoutParams(half, -1, side)
        // The tabs go next to the search bar, over the half that lists all apps.
        (tabs.parent as? ViewGroup)?.removeView(tabs)
        val m = act.dpi(14)
        if (wide) bar.addView(tabs, 1, LinearLayout.LayoutParams(0, act.dpi(50), 1f).apply { marginStart = m * 2 })
        else header.addView(tabs, LinearLayout.LayoutParams(-1, -2).apply { setMargins(m, act.dpi(10), m, 0) })
        if (split && page == ALL) { basePage = SHELVES; page = SHELVES }
        if (byLetter && page == SHELVES) { basePage = ALL; page = ALL }
        showStyle()
        for (i in SHELVES..RESULTS) viewOf(i).visibility = if (seen(i)) VISIBLE else INVISIBLE
    }

    private fun seen(i: Int) = i == page || (split && i == ALL)
    private val bar = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    private var bottomInset = 0
    private var imeInset = 0

    private fun icon(res: Int, label: String, padDp: Int) = ImageView(act).apply {
        setImageResource(res)
        setColorFilter(look.sub, PorterDuff.Mode.SRC_IN)
        scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = label
        setPadding(act.dpi(padDp), act.dpi(padDp), act.dpi(padDp), act.dpi(padDp))
        isClickable = true
        setOnTouchListener { v, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) v.pressShrink(true) else if (e.actionMasked != MotionEvent.ACTION_MOVE) v.pressShrink(false); false }
    }

    /** A list whose content fades out just under the search bar instead of being cut off. */
    private fun list(lm: RecyclerView.LayoutManager) = object : RecyclerView(act) {
        override fun getBottomFadingEdgeStrength() = 0f
        override fun isPaddingOffsetRequired() = true
        override fun getTopPaddingOffset() = -paddingTop
    }.apply {
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(act.dpi(14))
        layoutManager = lm
        itemAnimator = null
        clipToPadding = false
        setHasFixedSize(true)
        overScrollMode = OVER_SCROLL_NEVER
        setItemViewCacheSize(12)
    }

    fun setInsets(top: Int, bottom: Int, ime: Int) {
        header.setPadding(0, top + act.dpi(8), 0, 0)
        bottomInset = bottom; imeInset = ime
        shelfList.setPadding(act.dpi(ShelfRow.SIDE), act.dpi(2), act.dpi(ShelfRow.SIDE), bottom + act.dpi(24))
        allList.setPadding(act.dpi(8), 0, act.dpi(38), bottom + act.dpi(24))
        strip.setPadding(0, 0, 0, bottom)
        resultList.setPadding(act.dpi(14), act.dpi(2), act.dpi(14), max(bottom, ime) + act.dpi(24))
    }

    // ---- data

    /** Reads usage off the main thread, then rebuilds the shelves. An open drawer is only rebuilt when it closes. */
    fun refresh() {
        worker.execute {
            val u = UsageSnapshot.read(act.applicationContext, store)
            Fresh.load()
            main.post { usage = u; if (isShown0 && signature.isNotEmpty()) stale = true else rebuild() }
        }
    }

    /** Settings may have changed on another screen. */
    fun syncSettings() {
        val now = styleNow()
        if (seenVersion == store.drawerVersion && now.same(style)) return
        shelfPlace.read(); letterPlace.read()
        seenVersion = store.drawerVersion
        model = ShelfModel(store)
        if (byLetter != store.drawerByLetter) {
            byLetter = store.drawerByLetter
            signature = ""
            showStyle()
            basePage = if (byLetter) ALL else SHELVES
            if (page != RESULTS) show(basePage, false)
            style = styleNow(); allLayout.spanCount = style.cols
            shapePages()
        }
        if (!now.same(style)) {
            style = now
            allLayout.spanCount = now.cols
            signature = ""
            IconCache.preload(act, AppRepo.visible(store), pal, now.themed)
        }
        applyBackground()
        rebuild()
    }

    fun setPalette(p: Pal) {
        pal = p
        style = styleNow()
        signature = ""
        rebuild()
    }

    /** Called every few seconds so work hours begin and end on time. */
    fun tick() { if (WorkHours.active(store) != working && !isShown0) rebuild() }

    /** Call after the user changed something on a shelf, or the list of apps changed. */
    fun rebuild() {
        stale = false
        val work = WorkHours.active(store)
        val every = AppRepo.visible(store)
        val hasWork = every.any { it.work }
        if (!hasWork && AppRepo.complete) workTab = false
        val mine = if (hasWork) every.filter { it.work == workTab } else every
        showTabs(hasWork)
        val list = ShelfBuilder.build(store, model, usage, work, mine)
        val apps = mine.map { it to AlphaStrip.of(it.label) }
            .sortedWith(compareBy<Pair<AppEntry, Char>> { it.second == '#' }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.first.label })
        val sig = buildString {
            append(work).append(workTab).append(Fresh.signature())
            for (s in list) { append('|').append(s.id).append(s.shelf.name).append(s.group); for (a in s.apps) append(',').append(System.identityHashCode(a)) }
            append('|').append(apps.size)
            for (a in apps) append(',').append(System.identityHashCode(a.first))
        }
        if (sig == signature) return
        shelfPlace.read(); letterPlace.read()
        signature = sig
        working = work
        workLabel.visibility = if (work && !byLetter) VISIBLE else GONE
        shelves = list
        rows = arrange(list)
        all = apps.map { it.first }
        letterAt = HashMap<Char, Int>().apply { apps.forEachIndexed { i, a -> putIfAbsent(a.second, i) } }
        strip.has = letterAt.keys
        allTitle.text = "All apps  ${all.size}"
        shelfList.adapter?.notifyDataSetChanged()
        allList.adapter?.notifyDataSetChanged()
        shelfPlace.refilled(); letterPlace.refilled()
        if (page == RESULTS) onQuery(field.text.toString())
    }

    /** Redraws one app's icon after it changed. */
    fun iconChanged() {
        signature = ""
        rebuild()
    }

    // ---- personal and work

    private var workTab = false
    private val tabs = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = GONE }
    private val tabNames = listOf("Personal", "Work profile").mapIndexed { i, s ->
        text(act, s, 14f, look.text, true).apply {
            gravity = Gravity.CENTER
            setPadding(act.dpi(18), 0, act.dpi(18), 0)
            setOnClickListener { if ((i == 1) != workTab) { beginSlide(); if (leaving != null) settleSlide(true, 0f) else pickTab(i == 1) } }
        }
    }
    private val pauseWork = text(act, "", 13f, ACCENT, true).apply {
        gravity = Gravity.CENTER
        setPadding(act.dpi(16), 0, act.dpi(16), 0)
        background = ripple(look.press, rect(0x1FFFFFFF, act.dp(18f)))
        setOnClickListener { host.onPauseWork(!Profiles.paused(act)) }
    }

    private fun showTabs(on: Boolean) {
        tabs.visibility = if (on) VISIBLE else GONE
        if (!on) return
        if (leaving == null) markTabs(if (workTab) 1f else 0f)
        pauseWork.visibility = if (workTab) VISIBLE else GONE
        pauseWork.text = if (Profiles.paused(act)) "Turn on" else "Pause"
        pauseWork.contentDescription = if (Profiles.paused(act)) "Turn work apps on" else "Pause work apps"
    }

    /** 0 is personal, 1 is work, and the highlight fades from one to the other in between. */
    private fun markTabs(at: Float) = tabNames.forEachIndexed { i, t ->
        val on = if (i == 1) at else 1f - at
        t.background = if (on > 0.01f) rect(withAlpha(ACCENT, (255 * on).toInt()), act.dp(18f)) else null
        t.setTextColor(androidx.core.graphics.ColorUtils.blendARGB(look.sub or (0xFF shl 24), ON_ACCENT, on))
        t.isSelected = on > 0.5f
    }

    /** A picture of the page that is on its way out, while the other one comes in beside it. */
    private var leaving: ImageView? = null
    private var slide = 0f
    private var sliding: TimeAnimator? = null

    /** Starts going to the other tab: its page is made ready just off the screen. */
    private fun beginSlide() {
        endSlide()
        val shot = pictureOf(pages) ?: return
        leaving = ImageView(act).apply { setImageBitmap(shot); scaleType = ImageView.ScaleType.FIT_XY }.also {
            addView(it, LayoutParams(pages.width, pages.height).apply { topMargin = pages.top })
        }
        pickTab(!workTab)
        setSlide(0f)
    }

    private fun setSlide(v: Float) {
        slide = v
        val old = leaving ?: return
        val dir = if (workTab) 1 else -1
        old.translationX = -dir * v * width
        pages.translationX = dir * (1f - v) * width
        markTabs(if (workTab) v else 1f - v)
    }

    private fun endSlide() {
        sliding?.cancel(); sliding = null
        leaving?.let { removeView(it) }
        leaving = null
        pages.translationX = 0f
        markTabs(if (workTab) 1f else 0f)
    }

    /** Finishes the slide, or takes it back. [speed] is in widths a second, towards the new page. */
    private fun settleSlide(on: Boolean, speed: Float) {
        if (leaving == null) return
        val end = if (on) 1.0 else 0.0
        val w = 18.0
        val a = slide - end
        val b = speed.toDouble().coerceIn(-9.0, 9.0) + w * a
        val an = TimeAnimator()
        an.setTimeListener { _, total, _ ->
            if (sliding !== an) return@setTimeListener
            val t = total / 1000.0
            val x = (a + b * t) * exp(-w * t)
            if (t > 0.8 || (abs(x) < 0.002 && t > 0.05)) { if (!on) pickTab(!workTab); endSlide() } else setSlide((end + x).toFloat().coerceIn(0f, 1f))
        }
        sliding?.cancel()
        sliding = an
        an.start()
    }

    /** Where the work tab was left, for when a swipe is taken back. */
    private var workSpot = JSONObject()

    private fun pickTab(work: Boolean) {
        if (work == workTab) return
        if (!workTab) saveSpot() else { shelfPlace.read(); letterPlace.read(); workSpot = JSONObject().also { shelfPlace.save(it, "shelf"); letterPlace.save(it, "app") } }
        workTab = work
        holdStill()
        rebuild()
        if (work) { shelfPlace.load(workSpot, "shelf"); letterPlace.load(workSpot, "app"); shelfPlace.refilled(); letterPlace.refilled() } else loadPlaces()
    }

    /** Work was paused, woken, added or removed. */
    fun workChanged() { signature = ""; rebuild() }

    /** Redraws the notification dots. */
    fun dotsChanged() {
        for (l in listOf(shelfList, allList)) for (i in 0 until l.childCount) l.getChildAt(i).let { v ->
            if (v is ViewGroup) for (j in 0 until v.childCount) v.getChildAt(j).invalidate() else v.invalidate()
        }
    }

    private fun arrange(list: List<ShelfUi>): List<Row> {
        val out = ArrayList<Row>()
        val left = ArrayList(list)
        fun wide(s: ShelfUi) = s.id == ShelfModel.MOST || s.apps.size > style.halfRoom
        while (left.isNotEmpty()) {
            val a = left.removeAt(0)
            val b = if (wide(a)) null else left.firstOrNull { it.group == a.group && !wide(it) }
            if (b != null) left.remove(b)
            out.add(Row.Shelves(a, b))
        }
        out.add(Row.New)
        if (!split) out.add(Row.All)
        return out
    }

    /** Shelf ids in the order they are on screen, for moving one up or down. */
    fun shownOrder(): List<String> = rows.filterIsInstance<Row.Shelves>().flatMap { listOfNotNull(it.a.id, it.b?.id) }

    // ---- where the user left off

    /**
     * Remembers where the user left a list: the shelf or app at its top edge and how far that one is scrolled past the edge.
     * Only the user's own scrolling changes the place. Filling the list again, a layout that has not run yet or a list that is
     * shorter for a moment does not, so closing and opening the drawer any number of times cannot move it.
     */
    private class Place(private val lm: LinearLayoutManager, private val idsAt: (Int) -> List<String>, private val find: (String) -> Int) {
        /** The top row first, then what follows it, for when the top one is gone. Empty means the very top of the list. */
        var ids: List<String> = emptyList()
            private set
        var offset = 0
            private set
        private var moved = false
        private var ready = false
        private var tries = 0

        fun load(o: JSONObject, key: String) {
            ids = o.optJSONArray(key)?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList()
            offset = o.optInt(key + "At")
        }

        fun save(o: JSONObject, key: String) { o.put(key, JSONArray(ids)).put(key + "At", offset) }

        /** The user scrolled, or opened or closed a shelf. */
        fun touched() { moved = true }

        /** Reads the place off the screen, if the user moved it and the screen shows the list as it is now. */
        fun read() {
            if (!moved || !ready) return
            val i = lm.findFirstVisibleItemPosition()
            val v = lm.findViewByPosition(i) ?: return
            moved = false
            val down = lm.getDecoratedTop(v) - lm.paddingTop
            // At the very top the list stays at the top, even when a shelf appears above the first one.
            val top = i == 0 && down >= -4 * v.resources.displayMetrics.density
            ids = if (top) emptyList() else idsAt(i)
            offset = if (top) 0 else down
        }

        /** Shows a shelf or app at the top of the list. */
        fun goTo(vararg to: String) { ids = to.toList(); offset = 0; moved = false; tries = 0; put() }

        /** Call after the list got new contents. The next layout puts the place back. */
        fun refilled() { ready = false; moved = false; tries = 0; put() }

        private fun row(): Pair<Int, Int>? {
            if (ids.isEmpty()) return 0 to 0
            ids.forEachIndexed { n, id -> val i = find(id); if (i >= 0) return i to (if (n == 0) offset else 0) }
            return null
        }

        private fun put() { row()?.let { lm.scrollToPositionWithOffset(it.first, it.second) } }

        /** Runs after every layout. If the place is not where it should be, for example because the list got its real height only now, it is put back. */
        fun laidOut(list: RecyclerView) {
            if (lm.itemCount == 0) return
            ready = true
            if (moved || tries >= 3) return
            val (i, at) = row() ?: return
            val v = lm.findViewByPosition(i)
            val off = if (v == null) null else lm.getDecoratedTop(v) - lm.paddingTop - at
            // A list that has reached its end cannot scroll further up.
            if (off == 0 || (off != null && off > 0 && !list.canScrollVertically(1)) || (off != null && off < 0 && !list.canScrollVertically(-1))) return
            tries++
            list.post { if (!moved) put() }
        }
    }

    private val shelfPlace = Place(shelfLayout,
        { i -> rows.drop(i).take(4).flatMap { r -> if (r is Row.Shelves) listOfNotNull(r.a.id, r.b?.id) else listOf(r.key) } },
        { id -> rows.indexOfFirst { it.key == id || (it is Row.Shelves && it.b?.id == id) } })

    /** The app at the top, then its letter for when that app is gone. */
    private val letterPlace = Place(allLayout,
        { i -> all.getOrNull(i)?.let { listOf(it.key, AlphaStrip.of(it.label).toString()) } ?: emptyList() },
        { id -> if (id.length == 1) AlphaStrip.closest(id[0], letterAt.keys)?.let { letterAt[it] } ?: -1 else all.indexOfFirst { it.key == id } })

    fun saveSpot() {
        if (rows.isEmpty() || workTab) return
        shelfPlace.read(); letterPlace.read()
        val known = model.shelves.mapTo(HashSet()) { it.id }
        val o = JSONObject().put("page", if (byLetter) SHELVES else basePage).put("open", JSONArray(open.filter { it in known }))
        shelfPlace.save(o, "shelf"); letterPlace.save(o, "app")
        val s = o.toString()
        if (s != store.drawerSpot) store.drawerSpot = s
    }

    private fun loadPlaces() {
        val o = try { JSONObject(store.drawerSpot ?: "{}") } catch (_: Exception) { JSONObject() }
        shelfPlace.load(o, "shelf"); letterPlace.load(o, "app")
        shelfPlace.refilled(); letterPlace.refilled()
    }

    private fun loadSpot() {
        val o = try { JSONObject(store.drawerSpot ?: "{}") } catch (_: Exception) { JSONObject() }
        o.optJSONArray("open")?.let { a -> for (i in 0 until a.length()) open.add(a.getString(i)) }
        shelfPlace.load(o, "shelf"); letterPlace.load(o, "app")
        basePage = if (byLetter) ALL else o.optInt("page").coerceIn(SHELVES, ALL)
        if (split) basePage = SHELVES
        page = basePage
        shelfList.visibility = if (seen(SHELVES)) VISIBLE else INVISIBLE
        allPage.visibility = if (seen(ALL)) VISIBLE else INVISIBLE
    }

    // ---- pages

    private var page = SHELVES
    private var basePage = SHELVES
    private var turn: TimeAnimator? = null

    /** Drawer style: the A to Z list instead of the shelves. */
    private var byLetter = store.drawerByLetter

    private fun showStyle() {
        toShelves.visibility = if (byLetter || wide) GONE else VISIBLE
        allTitle.setPadding(act.dpi(if (byLetter || wide) 12 else 0), 0, 0, 0)
    }

    private fun viewOf(p: Int): View = when (p) { SHELVES -> shelfList; ALL -> allPage; else -> resultList }

    private fun show(where: Int, animate: Boolean = true) {
        val to = if (split && where == ALL) SHELVES else where
        if (to != RESULTS) basePage = to
        if (to == page) return
        if (to != RESULTS) saveSpot()
        val from = viewOf(page)
        val next = viewOf(to)
        val dir = if (to > page) 1 else -1
        page = to
        turn?.cancel(); turn = null
        fun rest() {
            for (i in SHELVES..RESULTS) viewOf(i).let { v ->
                v.visibility = if (seen(i)) VISIBLE else INVISIBLE
                v.alpha = 1f; v.translationY = 0f
                v.setLayerType(LAYER_TYPE_NONE, null)
            }
        }
        rest()
        if (!animate) return
        from.visibility = VISIBLE
        from.setLayerType(LAYER_TYPE_HARDWARE, null)
        next.setLayerType(LAYER_TYPE_HARDWARE, null)
        next.alpha = 0f
        val shift = dir * act.dp(26f)
        turn = glide(270L, { turn = null; rest() }) { x ->
            val ms = x * 270f
            from.alpha = max(0f, 1f - ms / 110f)
            val y = EASE.getInterpolation(((ms - 40f) / 230f).coerceIn(0f, 1f))
            next.alpha = y
            next.translationY = shift * (1f - y)
        }
    }

    override fun onShelfApp(e: AppEntry, v: View, at: Rect) = host.onDrawerApp(e, v, at)
    override fun onShelfAppLong(e: AppEntry, v: View, at: Rect) = host.onDrawerAppMenu(e, onScreen(v, at))
    override fun onShelfNameLong(ui: ShelfUi, v: View, at: Rect) = host.onShelfMenu(ui, onScreen(v, at))
    override fun onShelfName(ui: ShelfUi, v: ShelfView) {
        val now = ui.id !in open
        if (now) open.add(ui.id) else open.remove(ui.id)
        saveSpot()
        // Closing a shelf can pull the list along, so the place is read again once that is over.
        shelfPlace.touched()
        v.animateOpen(now)
    }

    private fun onScreen(v: View, at: Rect): Rect {
        val p = IntArray(2)
        v.getLocationInWindow(p)
        return Rect(at).apply { offset(p[0], p[1]) }
    }

    /** Shows a shelf opened up, for search results and right after it was made. */
    fun goTo(id: String, expand: Boolean) {
        if (expand) open.add(id)
        if (field.text.isNotEmpty()) field.setText("")
        field.reset()
        if (byLetter) { show(ALL); return }
        show(SHELVES)
        val i = rows.indexOfFirst { it is Row.Shelves && (it.a.id == id || it.b?.id == id) }
        if (i < 0) return
        shelfList.adapter?.notifyItemChanged(i)
        shelfPlace.goTo(id)
        saveSpot()
    }

    private inner class ShelfAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(i: Int) = when (rows[i]) { is Row.Shelves -> 0; Row.All -> 1; Row.New -> 2 }
        override fun onCreateViewHolder(p: ViewGroup, type: Int): RecyclerView.ViewHolder {
            val v: View = when (type) {
                0 -> ShelfRow(act, look, this@ShelfDrawer)
                1 -> bar("All apps", R.drawable.ic_next, 16f, act.dpi(58)) { show(ALL) }
                else -> bar("New shelf", R.drawable.ic_add, 13.5f, act.dpi(44)) { host.onNewShelf() }
            }
            v.layoutParams = RecyclerView.LayoutParams(-1, if (type == 0) -2 else act.dpi(if (type == 1) 58 else 44)).apply { bottomMargin = act.dpi(10) }
            return object : RecyclerView.ViewHolder(v) {}
        }
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
            when (val r = rows[i]) {
                is Row.Shelves -> (h.itemView as ShelfRow).bind(r.a, r.b, open, style)
                Row.All -> ((h.itemView as ViewGroup).getChildAt(1) as TextView).text = all.size.toString()
                Row.New -> {}
            }
        }
    }

    private fun bar(name: String, res: Int, sp: Float, h: Int, tap: () -> Unit): View = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = GlassDrawable(look, min(act.dp(24f), h / 2f), false, act.dp(1f))
        setPadding(act.dpi(16), 0, act.dpi(12), 0)
        contentDescription = name
        val soft = res == R.drawable.ic_add
        addView(text(act, name, sp, if (soft) look.sub else look.text, true), LinearLayout.LayoutParams(-2, -2))
        addView(text(act, "", 12f, withAlpha(look.text, 0x99)).apply { typeface = Fonts.dot(act) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = act.dpi(7) })
        addView(ImageView(act).apply { setImageResource(res); setColorFilter(look.sub, PorterDuff.Mode.SRC_IN) }, LinearLayout.LayoutParams(act.dpi(20), act.dpi(20)))
        isClickable = true
        setOnTouchListener { v, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) v.pressShrink(true) else if (e.actionMasked != MotionEvent.ACTION_MOVE) v.pressShrink(false); false }
        setOnClickListener { tap() }
    }

    // ---- all apps

    private var focus: Char? = null

    private inner class AllAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = all.size
        override fun onCreateViewHolder(p: ViewGroup, type: Int): RecyclerView.ViewHolder {
            val v = AppCell(act, look)
            v.layoutParams = RecyclerView.LayoutParams(-1, -2)
            v.setOnClickListener { v.entry?.let { host.onDrawerApp(it, v, v.iconRect()) } }
            v.setOnLongClickListener { v.entry?.let { host.onDrawerAppMenu(it, onScreen(v, v.iconRect())) }; true }
            return object : RecyclerView.ViewHolder(v) {}
        }
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
            (h.itemView as AppCell).bind(all[i], style)
            h.itemView.animate().cancel()
            h.itemView.alpha = alphaOf(all[i])
        }
    }

    private fun alphaOf(e: AppEntry) = if (focus == null || AlphaStrip.of(e.label) == focus) 1f else 0.35f

    private fun dimLetters() {
        for (i in 0 until allList.childCount) {
            val c = allList.getChildAt(i) as? AppCell ?: continue
            val a = c.entry?.let { alphaOf(it) } ?: 1f
            if (c.alpha != a) c.animate().alpha(a).setDuration(120).start()
        }
    }

    private fun markLetter() {
        val i = allLayout.findFirstVisibleItemPosition()
        all.getOrNull(i)?.let { strip.current = AlphaStrip.of(it.label) }
    }

    // ---- search

    private var hits: List<Hit> = emptyList()
    private var hitsFor = ""
    private var token = 0

    private fun onQuery(q: String) {
        clear.visibility = if (q.isEmpty()) GONE else VISIBLE
        val my = ++token
        if (q.isBlank()) { hits = emptyList(); hitsFor = ""; show(basePage); return }
        val m = model; val s = searchable(); val u = usage
        searcher.execute {
            if (my != token) return@execute
            val found = Search.local(store, m, s, u, q)
            if (found.isNotEmpty()) main.post { if (my == token) deliver(q, found) }
            val people = if (Search.canReadContacts(act)) Search.contacts(act, q) else emptyList()
            val ask = host.assistant()?.let { listOf(Hit.Ask(q.trim(), it)) } ?: emptyList()
            val whole = (found + people).ifEmpty { listOf(Hit.Nothing(q.trim())) } + ask
            main.post { if (my == token) deliver(q, whole) }
        }
    }

    /** The A to Z list has no shelf to jump to. */
    private fun searchable() = if (byLetter) emptyList() else shelves

    private fun deliver(q: String, list: List<Hit>) {
        hits = list; hitsFor = q
        resultList.adapter?.notifyDataSetChanged()
        resultLayout.scrollToPositionWithOffset(0, 0)
        show(RESULTS)
    }

    /** Runs the search again, for example once contacts can be read. */
    fun searchAgain() { if (field.text.isNotBlank()) onQuery(field.text.toString()) }

    private fun openTop() {
        val q = field.text.toString()
        if (q.isBlank()) return
        // Enter may arrive before the last letter was searched for.
        val top = if (hitsFor == q) hits.firstOrNull() else Search.local(store, model, searchable(), usage, q).firstOrNull()
            ?: (if (Search.canReadContacts(act)) Search.contacts(act, q).firstOrNull() else null)
        pick(if (top is Hit.Nothing) hits.firstOrNull { it is Hit.Ask } ?: return else top ?: return)
    }

    private fun pick(h: Hit) {
        if (h is Hit.ShelfHit) goTo(h.ui.id, true) else { if (h !is Hit.Answer) hideKeyboard(); host.onHit(h) }
    }

    private inner class ResultAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = hits.size
        override fun getItemViewType(i: Int) = if (hits[i] is Hit.Nothing) 1 else 0
        override fun onCreateViewHolder(p: ViewGroup, type: Int): RecyclerView.ViewHolder {
            val v: View = if (type == 0) ResultRow(act, look) else NothingRow(act, look) { host.onHit(it) }
            v.layoutParams = RecyclerView.LayoutParams(-1, -2).apply { bottomMargin = act.dpi(6) }
            return object : RecyclerView.ViewHolder(v) {}
        }
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
            val hit = hits[i]
            if (hit is Hit.Nothing) { (h.itemView as NothingRow).query = hit.query; return }
            val r = h.itemView as ResultRow
            r.bind(hit, i == 0, style)
            r.setOnClickListener { pick(hit) }
            r.setOnLongClickListener { if (hit is Hit.App) { host.onDrawerAppMenu(hit.e, onScreen(r, r.iconRect())); true } else false }
        }
    }

    // ---- opening and closing

    private var p = 0f
    private var opening = false
    private var anim: TimeAnimator? = null
    private val isShown0 get() = p > 0f
    val isOpen get() = p > 0f && (opening || anim != null)
    private val travel get() = max(1f, height * 0.5f)

    private fun setP(v: Float) {
        p = v.coerceIn(0f, 1f)
        val vis = if (p > 0f) VISIBLE else INVISIBLE
        if (visibility != vis) visibility = vis
        sheet.translationY = (1f - p) * travel * 0.8f
        sheet.alpha = ((p - 0.08f) / 0.62f).coerceIn(0f, 1f)
        scrim.alpha = min(1f, p * 1.25f)
        blur()
        host.onDrawerProgress(p)
    }

    private fun layers(on: Boolean) {
        val t = if (on) LAYER_TYPE_HARDWARE else LAYER_TYPE_NONE
        if (sheet.layerType != t) sheet.setLayerType(t, null)
    }

    fun dragFromHome(dy: Float) {
        anim?.cancel(); anim = null
        opening = true
        layers(true)
        setP(max(0.001f, dy / travel))
    }

    /** Lets go of a drag, or opens or closes from rest. Speed is in pixels a second, positive when opening. */
    fun settle(toOpen: Boolean, speed: Float) {
        anim?.cancel()
        opening = toOpen
        layers(true)
        val end = if (toOpen) 1f else 0f
        val start = p
        val w = 17.0
        val v0 = (speed / travel).toDouble().coerceIn(-9.0, 9.0)
        val a = (start - end).toDouble()
        val b = v0 + w * a
        val an = TimeAnimator()
        an.setTimeListener { _, total, _ ->
            val t = total / 1000.0
            val x = end + (a + b * t) * exp(-w * t)
            if (t > 0.9 || (abs(x - end) < 0.0015 && t > 0.05) || (toOpen && x >= 1.0) || (!toOpen && x <= 0.0)) finish(toOpen, an)
            else setP(if (toOpen) x.toFloat() else max(0.0011f, x.toFloat()))
        }
        anim = an
        an.start()
    }

    private fun finish(toOpen: Boolean, an: TimeAnimator?) {
        if (an != null && anim !== an) return
        anim = null
        an?.cancel()
        layers(false)
        if (toOpen) { setP(1f); host.onDrawerOpened() } else closed()
    }

    private fun closed() {
        opening = false
        setP(0f)
        holdStill()
        saveSpot()
        field.reset()
        show(basePage, false)
        focus = null
        endSlide()
        workSpot = JSONObject()
        if (workTab) pickTab(false)
        host.onDrawerClosed()
        if (stale) rebuild()
        refresh()
    }

    /** The end of the closing spring is too faint to see. A touch then belongs to the home screen, so a quick swipe up opens the drawer again. */
    fun finishClosing() { if (anim != null && !opening && p < 0.25f) finish(false, anim) }

    /** A list that is still gliding stops where it is, so it does not run on while the drawer closes. */
    private fun holdStill() { shelfList.stopScroll(); allList.stopScroll() }

    fun open() { settle(true, 0f) }

    /** Opens with the keyboard up, ready to type. */
    fun openSearch() { open(); field.begin() }
    /** Starts typing in the drawer that has just opened. */
    fun type() { if (field.text.isEmpty()) field.begin() }

    /** Back clears a search first, then closes the drawer. */
    fun back() {
        if (!isShown0) return
        if (field.text.isNotEmpty()) { field.hideKeyboard(); field.reset(); show(basePage) } else close(true)
    }

    /** Apps were added, removed or got a new icon. */
    fun appsChanged() { iconChanged(); refresh() }

    fun close(animated: Boolean) {
        if (!isShown0) return
        field.hideKeyboard()
        holdStill()
        if (animated) settle(false, 0f) else { anim?.cancel(); anim = null; layers(false); closed() }
    }

    private var downX = 0f
    private var downY = 0f
    private var fromTop = false
    private var pulling = false
    private var canSlide = false
    private var slideFrom = 0f
    private var pullStart = 0f
    private var tracker: VelocityTracker? = null
    private val slop = ViewConfiguration.get(act).scaledTouchSlop

    private fun atTop(y: Float): Boolean {
        if (y < sheet.translationY + header.bottom) return true
        val l = if (split && downX > width / 2f) allList else when (page) { SHELVES -> shelfList; ALL -> allList; else -> resultList }
        return !l.canScrollVertically(-1)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tracker?.recycle(); tracker = VelocityTracker.obtain()
                tracker?.addMovement(ev)
                downX = ev.x; downY = ev.y
                pulling = false
                fromTop = atTop(ev.y)
                // Not from the letters at the side: a finger there runs through the alphabet.
                canSlide = tabs.visibility == VISIBLE && page != RESULTS && opening && anim == null && sliding == null && leaving == null &&
                    !(seen(ALL) && ev.x > width - act.dp(44f))
                if (anim != null && !opening) return false
            }
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(ev)
                val dy = ev.y - downY
                val dx = ev.x - downX
                // Left goes to work, right goes back to personal.
                if (canSlide && abs(dx) > slop * 1.5f && abs(dx) > abs(dy) * 1.3f && (dx < 0) == !workTab) {
                    beginSlide()
                    if (leaving != null) { slideFrom = ev.x; field.hideKeyboard(); return true }
                }
                if (fromTop && dy > slop && dy > abs(ev.x - downX) * 1.2f) { beginPull(ev.y); return true }
            }
        }
        return false
    }

    private fun beginPull(y: Float) {
        pulling = true
        pullStart = y - (1f - p) * travel
        anim?.cancel(); anim = null
        field.hideKeyboard()
        layers(true)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        tracker?.addMovement(ev)
        if (leaving != null && sliding == null) {
            val dir = if (workTab) -1 else 1
            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> setSlide((dir * (ev.x - slideFrom) / max(1, width)).coerceIn(0f, 1f))
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    tracker?.computeCurrentVelocity(1000)
                    val v = dir * (tracker?.xVelocity ?: 0f)
                    settleSlide(ev.actionMasked == MotionEvent.ACTION_UP && (if (abs(v) > act.dp(300f)) v > 0 else slide > 0.4f), v / max(1, width))
                }
            }
            return true
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (!pulling && fromTop && ev.y - downY > slop) beginPull(ev.y)
                if (pulling) setP(max(0.0011f, 1f - (ev.y - pullStart) / travel))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (pulling) {
                pulling = false
                tracker?.computeCurrentVelocity(1000)
                val vy = tracker?.yVelocity ?: 0f
                val shut = if (abs(vy) > act.dp(350f)) vy > 0 else p < 0.72f
                settle(!shut, -vy)
            }
        }
        return true
    }

    // ---- frosted or solid background

    private var blurOn = false
    private var blurStep = 0
    private val wm = act.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    fun applyBackground() {
        val plain = store.drawerSolid || Feel.solid
        blurOn = !plain && wm.isCrossWindowBlurEnabled
        scrim.setBackgroundColor(if (plain) 0xFF0D0F14.toInt() else if (blurOn) 0x8F0B0E15.toInt() else 0xD60B0E15.toInt())
        if (!blurOn && blurStep != 0) setBlur(0)
    }

    private fun blur() { if (blurOn) setBlur(when { p <= 0.02f -> 0; p < 0.3f -> 1; p < 0.62f -> 2; else -> 3 }) }

    private fun setBlur(step: Int) {
        if (step == blurStep) return
        blurStep = step
        val w = act.window
        val a = w.attributes
        a.blurBehindRadius = intArrayOf(0, 26, 58, 90)[step]
        a.flags = if (step == 0) a.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv() else a.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        w.attributes = a
    }

    // Runs last, once every field above has its value.
    init {
        visibility = INVISIBLE
        isClickable = true
        addView(scrim, LayoutParams(-1, -1))
        addView(sheet, LayoutParams(-1, -1))
        pill.addView(ImageView(act).apply { setImageResource(R.drawable.ic_search); setColorFilter(look.sub, PorterDuff.Mode.SRC_IN) },
            LayoutParams(act.dpi(20), act.dpi(20), Gravity.CENTER_VERTICAL or Gravity.START).apply { marginStart = act.dpi(16) })
        pill.addView(field, LayoutParams(-1, -1))
        pill.addView(clear, LayoutParams(act.dpi(44), act.dpi(44), Gravity.CENTER_VERTICAL or Gravity.END))
        bar.addView(pill, LinearLayout.LayoutParams(0, act.dpi(50), 1f))
        bar.addView(gear, LinearLayout.LayoutParams(act.dpi(50), act.dpi(50)).apply { marginStart = act.dpi(10) })
        header.addView(workLabel, LinearLayout.LayoutParams(-2, -2))
        header.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { marginStart = act.dpi(14); marginEnd = act.dpi(14) })
        for (t in tabNames) tabs.addView(t, LinearLayout.LayoutParams(-2, act.dpi(36)).apply { marginEnd = act.dpi(4) })
        tabs.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f))
        tabs.addView(pauseWork, LinearLayout.LayoutParams(-2, act.dpi(36)))
        header.addView(tabs, LinearLayout.LayoutParams(-1, -2).apply { setMargins(act.dpi(14), act.dpi(10), act.dpi(14), 0) })
        sheet.addView(header, LinearLayout.LayoutParams(-1, -2))
        sheet.addView(pages, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = act.dpi(10) })

        shelfList.adapter = ShelfAdapter()
        pages.addView(shelfList, LayoutParams(-1, -1))

        val titleBar = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        titleBar.addView(toShelves, LinearLayout.LayoutParams(act.dpi(46), act.dpi(46)))
        showStyle()
        titleBar.addView(allTitle, LinearLayout.LayoutParams(0, act.dpi(46), 1f))
        titleBar.setPadding(act.dpi(8), 0, 0, 0)
        allList.adapter = AllAdapter()
        allPage.addView(allList, LayoutParams(-1, -1).apply { topMargin = act.dpi(46) })
        allPage.addView(titleBar, LayoutParams(-1, act.dpi(46)))
        allPage.addView(strip, LayoutParams(act.dpi(190), -1, Gravity.END))
        allPage.visibility = INVISIBLE
        pages.addView(allPage, LayoutParams(-1, -1))

        resultList.adapter = ResultAdapter()
        resultList.visibility = INVISIBLE
        pages.addView(resultList, LayoutParams(-1, -1))
        allList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) { markLetter(); if (dy != 0) letterPlace.touched() }
        })
        shelfList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) { if (dy != 0) shelfPlace.touched() }
        })
        // Saved as soon as a list settles, so a restart while the drawer is open finds the same spot.
        val settle = object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(rv: RecyclerView, s: Int) { if (s == RecyclerView.SCROLL_STATE_IDLE) saveSpot() }
        }
        shelfList.addOnScrollListener(settle)
        allList.addOnScrollListener(settle)
        strip.onLetter = { c ->
            AlphaStrip.closest(c, letterAt.keys)?.let { l ->
                focus = l
                all.getOrNull(letterAt[l] ?: 0)?.let { letterPlace.goTo(it.key, l.toString()) }
                dimLetters()
            }
        }
        strip.onDrag = { on -> if (!on) { focus = null; dimLetters(); saveSpot() } }

        field.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) = onQuery(s.toString())
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        field.setOnFocusChangeListener { _, has -> if (has) host.onSearchTapped() }
        field.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        field.setOnEditorActionListener { _, _, e ->
            if (e == null || e.action == android.view.KeyEvent.ACTION_DOWN) openTop()
            true
        }
        applyBackground()
        loadSpot()
    }

    companion object { private const val SHELVES = 0; private const val ALL = 1; private const val RESULTS = 2 }
}
