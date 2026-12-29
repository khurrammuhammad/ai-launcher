package app.tiffin.launcher

import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.window.OnBackInvokedDispatcher

/** The first start. Every step can be skipped, and everything here is also in Launcher settings. */
class SetupActivity : GuidePage() {
    private var step = WELCOME
    private var waiting = false
    private var week: Map<String, Long>? = null
    private var dir = 1

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        step = store.setupStep?.takeIf { it in ALL } ?: WELCOME
        waiting = b?.getBoolean("waiting") ?: false
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { back() }
    }
    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putBoolean("waiting", waiting) }

    @Deprecated("Deprecated in Java") override fun onBackPressed() = back()

    override fun onResume() {
        super.onResume()
        if (store.setupDone) { finish(); return }
        val a = asks(step)
        if (waiting && a != null && a.on(this)) next()
        if (step == DONE && waiting && QuickAction.isHome(this)) finishSetup()
    }

    private fun asks(s: String) = when (s) { USAGE -> Ask.USAGE; LOCATION -> Ask.LOCATION; else -> null }

    /** Steps with nothing left to choose are left out. */
    private fun needed(s: String) = when (s) {
        USAGE, LOCATION -> !asks(s)!!.on(this)
        CITY -> !locationWorks(this)
        WORK -> !store.drawerByLetter
        else -> true
    }

    private fun go(to: String) {
        step = to; waiting = false
        store.setupStep = to
        hideKeyboard()
        scroller = null
        build()
        body.alpha = 0f
        body.translationX = dp(28f) * dir
        body.animate().alpha(1f).translationX(0f).setDuration(220).start()
    }

    private fun next() { dir = 1; ALL.drop(ALL.indexOf(step) + 1).firstOrNull { needed(it) }?.let { go(it) } ?: finishSetup() }
    private fun back() { dir = -1; ALL.take(ALL.indexOf(step)).lastOrNull { needed(it) }?.let { go(it) } ?: moveTaskToBack(true) }

    private fun finishSetup() {
        currencies()
        store.setupDone = true
        store.setupStep = null
        store.setupApps = null
        store.save()
        finish()
    }

    override fun fill(col: LinearLayout) {
        val steps = ALL.filter { it == step || needed(it) }
        progress(steps.indexOf(step), steps.size)
        when (step) {
            WELCOME -> welcome(col)
            USAGE, LOCATION -> permission(col, asks(step)!!)
            APPS -> apps(col)
            DRAWER -> drawer(col)
            CITY -> city(col)
            MONEY -> money(col)
            WORK -> work(col)
            ACTION -> {
                hero(col, "bolt", "Your quick action", "The wide tile in the middle of the home screen opens one thing you choose. You can leave it empty and add it later.")
                QuickAction.editor(this, col)
                buttons("Next", { next() })
            }
            DONE -> done(col)
        }
    }

    private fun welcome(col: LinearLayout) {
        hero(col, "home", "Welcome to AI Launcher", "A calm home screen that sizes your apps by how much you use them. Let's set it up. It takes about two minutes, and you can skip any step.")
        col.addView(text(this, "What should AI Launcher call you?", 15f, look.text, true).apply { setPadding(dpi(8), dpi(10), dpi(8), dpi(10)) })
        field(col, "Your name (optional)", store.userName, android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PERSON_NAME or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS) { store.userName = it.trim(); store.save() }
        note(col, "It's only used in the greeting, and stays on this phone.")
        buttons("Next", { next() }, "Skip setup") { dir = 1; go(DONE) }
    }

    private fun permission(col: LinearLayout, a: Ask) {
        hero(col, a.glyph, a.title, a.why)
        for ((g, s) in a.points) point(col, g, s)
        if (a.inSettings) restrictedNote(col)
        buttons(a.button, { waiting = true; a.request(this) }, "Skip") { next() }
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r)
        if (r.isEmpty() || code != Ask.REQUEST + Ask.LOCATION.ordinal) return
        Ask.LOCATION.answered(this)
        // onResume has already moved on after a yes. After a no there is no need to ask again either.
        if (step == LOCATION) next()
    }

    // ---- home screen apps

    private fun apps(col: LinearLayout) {
        hero(col, "grid", "Apps on your home screen", "Pick the ones you want close. AI Launcher gives the most-used ones bigger tiles, and you can change this any time.")
        val usage = Ask.USAGE.on(this)
        if (AppRepo.apps.isEmpty() || (usage && week == null)) {
            note(col, "Looking at your apps…")
            buttons("Next", { next() })
            Thread {
                if (AppRepo.apps.isEmpty()) AppRepo.load(this)
                val w = if (usage) Rank.week(this) else emptyMap()
                runOnUiThread { if (!isDestroyed) { week = w; if (step == APPS) build() } }
            }.start()
            return
        }
        val me = AppRepo.serialOfMe(this)
        val dock = store.items.filter { it.container == "dock" }.mapNotNull { it.pkg }.toSet()
        val top = (week ?: emptyMap()).entries.sortedByDescending { it.value }
            .filter { it.value > 60_000 && it.key !in dock && it.key != packageName }
            .mapNotNull { u -> AppRepo.apps.firstOrNull { it.pkg == u.key && it.serial == me } }.take(12)
        val chosen = LinkedHashSet(store.setupApps ?: top.take(8).map { it.key })
        fun keep() { store.setupApps = chosen.toList() }
        fun rows(title: String?, list: List<AppEntry>) = card(col, title) {
            for (e in list) {
                val r = row(e.label, null, IconCache.forApp(this@SetupActivity, e, pal, store.themed))
                val mark = ImageView(this@SetupActivity)
                fun draw() {
                    val on = e.key in chosen
                    mark.background = rect(if (on) ACCENT else 0x1FFFFFFF, dp(13f))
                    mark.setImageDrawable(if (on) Glyph("check", ON_ACCENT) else null)
                    r.isSelected = on
                    r.contentDescription = "${e.label}, ${if (on) "chosen" else "not chosen"}"
                }
                mark.setPadding(dpi(5), dpi(5), dpi(5), dpi(5))
                r.addView(mark, LinearLayout.LayoutParams(dpi(26), dpi(26)))
                r.background = ripple(look.press, null, rect(-1, dp(22f)))
                r.setOnClickListener { if (!chosen.remove(e.key)) chosen.add(e.key); keep(); draw() }
                draw()
            }
        }
        if (top.isNotEmpty()) rows("Most used this week", top)
        val rest = chosen.mapNotNull { AppRepo.findByKey(it) }.filter { it !in top }
        if (rest.isNotEmpty()) rows(if (top.isEmpty()) "Chosen" else "Also chosen", rest)
        if (usage && top.isEmpty()) note(col, "There isn't enough use on this phone yet to suggest any.")
        col.addView(pill("Choose from all apps") {
            val all = AppRepo.visible(store).filter { it.pkg != packageName }.map { PickRow(it.key, it.label, null, IconCache.forApp(this, it, pal, store.themed)) }
            showPicker(this, pal, "Choose apps", all, true, chosen.toSet()) { keys -> store.setupApps = keys; build() }
        }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dpi(8); bottomMargin = dpi(8) })
        buttons("Next", { keep(); place(chosen.toList()); next() }, "Skip") { next() }
    }

    /** Puts the chosen apps on the home screen in the given order: the first ones get the big and medium tiles. */
    private fun place(keys: List<String>) {
        if (store.layoutGen < 2) Seed.run(store) {}
        store.items.removeAll { it.type == "app" && it.container == "home" }
        keys.mapNotNull { AppRepo.findByKey(it) }.forEachIndexed { n, e ->
            val t = if (n < store.bigCount) TileView.BIG else if (n < store.bigCount + store.medCount) TileView.MEDIUM else TileView.SMALL
            store.items.add(Item(store.nextId(), "app", "home", 0, 0).apply { pkg = e.pkg; cls = e.cls; user = e.serial; tier = t; base = t })
        }
        store.save()
    }

    // ---- drawer

    private fun drawer(col: LinearLayout) {
        hero(col, "list", "How should the app drawer look?", "Swipe up on the home screen to open it. You can switch in Launcher settings.")
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun option(name: String, sub: String, letter: Boolean) {
            val on = store.drawerByLetter == letter
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dpi(12), dpi(16), dpi(12), dpi(16))
                background = ripple(look.press, rect(if (on) 0x2EA9CBFF else 0x14FFFFFF, dp(24f)).apply { setStroke(dpi(2), if (on) ACCENT else 0) })
                isSelected = on
                contentDescription = "$name. $sub"
                setOnClickListener { store.drawerByLetter = letter; store.touchDrawer(); build() }
            }
            c.addView(DrawerSketch(this, letter), LinearLayout.LayoutParams(-1, dpi(150)))
            c.addView(text(this, name, 17f, look.text, true).apply { setPadding(dpi(4), dpi(14), 0, dpi(4)) })
            c.addView(text(this, sub, 13f, look.sub).apply { setPadding(dpi(4), 0, 0, 0) })
            r.addView(c, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = if (letter) dpi(6) else 0; marginEnd = if (letter) 0 else dpi(6) })
        }
        option("Shelves", "Apps grouped by what they're for", false)
        option("Alphabetical", "One list, from A to Z", true)
        col.addView(r)
        buttons("Next", { next() })
    }

    /** A small drawing of the drawer: titled groups, or one even grid. */
    private class DrawerSketch(ctx: Context, private val letter: Boolean) : View(ctx) {
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: android.graphics.Canvas) {
            val u = width / 11f
            fun dots(y: Float, n: Int, strong: Boolean) {
                p.color = if (strong) 0xB3FFFFFF.toInt() else 0x66FFFFFF
                for (i in 0 until n) c.drawRoundRect(u * (1 + i * 2.5f), y, u * (2.6f + i * 2.5f), y + u * 1.6f, u * .5f, u * .5f, p)
            }
            if (letter) for (i in 0 until 5) dots(u * (.5f + i * 2.5f), 4, false)
            else for (i in 0 until 3) {
                val y = u * (.2f + i * 4.3f)
                p.color = 0x1FFFFFFF
                c.drawRoundRect(0f, y, width.toFloat(), y + u * 3.9f, u, u, p)
                p.color = ACCENT
                c.drawRoundRect(u, y + u * .6f, u * (3.5f + i), y + u * 1.1f, u * .3f, u * .3f, p)
                dots(y + u * 1.75f, 4 - i % 2, true)
            }
        }
    }

    // ---- weather, money, work

    private fun city(col: LinearLayout) {
        hero(col, "place", "Weather for which city?", if (Ask.LOCATION.on(this)) "Location is switched off on this phone, so type a city for the weather and air quality." else "Type a city for the weather and air quality, or skip this and leave them out.")
        store.city?.let { c -> card(col, null) { link(c.name ?: "", "Remove", false) { store.city = null; build() } } }
        cityBox(col) { build() }
        if (store.city != null) buttons("Next", { next() }) else buttons("Skip", { next() })
    }

    /** The first list is the dollar and the phone's own currency. */
    private fun currencies(): List<String> {
        if (!store.sp.contains("currencies")) store.currencies = listOf("USD", localCurrency(this)).distinct()
        return store.currencies
    }

    private fun money(col: LinearLayout) {
        hero(col, "chart", "Currencies to follow", "A line under the clock shows what one US dollar is worth. AI Launcher starts with the dollar and your phone's own currency.")
        val list = currencies()
        card(col, null) {
            for (c in list) row(Money.name(c), c)
            link("Change currencies", "Choose", false) { startActivity(SettingsActivity.of(this@SetupActivity, SettingsActivity.CURRENCIES)) }
        }
        if (Flavor.lineCurrencies(store).isEmpty()) note(col, "Add one more currency to compare with the dollar.")
        buttons("Next", { next() })
    }

    private fun work(col: LinearLayout) {
        hero(col, "clock", "Do you have work hours?", "During work hours the drawer puts your work apps first. After hours they step back.")
        card(col, null) {
            toggle("Work hours mode", null, store.workOn) { store.workOn = it; build() }
            if (store.workOn) {
                days()
                link("Start", clock(store.workStart), false) { time(store.workStart) { store.workStart = it; build() } }
                link("End", clock(store.workEnd), false) { time(store.workEnd) { store.workEnd = it; build() } }
            }
        }
        buttons("Next", { next() }, "Skip") { store.workOn = false; next() }
    }

    private fun done(col: LinearLayout) {
        val home = QuickAction.isHome(this)
        hero(col, "check", if (home) "AI Launcher is ready" else "Make AI Launcher your home app", if (home) "Everything you chose is on your home screen." else "Then the Home button brings you to AI Launcher. You can go back to your old home screen in Android's settings at any time.")
        point(col, "plus", "Hold an empty spot to add apps and widgets, or to open Launcher settings.")
        point(col, "list", "Swipe up for all your apps and search.")
        point(col, "moon", "Double-tap an empty spot to turn the screen off. AI Launcher explains how to switch this on the first time.")
        if (home) buttons("Go to my home screen", { finishSetup() })
        else buttons("Set as home app", { waiting = true; startActivityForResult(QuickAction.homeRequest(this), HOME) }, "Not now") { finishSetup() }
    }

    companion object {
        private const val HOME = 1
        const val WELCOME = "welcome"; const val USAGE = "usage"; const val APPS = "apps"; const val DRAWER = "drawer"
        const val LOCATION = "location"; const val CITY = "city"; const val MONEY = "money"; const val WORK = "work"
        const val ACTION = "action"; const val DONE = "done"
        val ALL = listOf(WELCOME, USAGE, APPS, DRAWER, LOCATION, CITY, MONEY, WORK, ACTION, DONE)
    }
}
