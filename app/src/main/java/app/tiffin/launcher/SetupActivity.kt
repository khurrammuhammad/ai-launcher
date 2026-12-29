package app.tiffin.launcher

import android.Manifest
import android.app.WallpaperManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/**
 * The first start, and the setup guide in the settings. A small home screen at the top shows every choice as it is made.
 * Each step can be skipped, and everything here is also in the settings.
 */
class SetupActivity : PageActivity() {
    private var step = WELCOME
    /** Opened from the settings: nothing on the home screen is replaced. */
    private var again = false
    /** The Android question or page that was opened from here last. */
    private var waiting: String? = null
    private val refused = HashSet<Ask>()

    private lateinit var stage: FrameLayout
    private lateinit var mini: HomePreview
    private lateinit var steps: Steps
    private lateinit var back: TextView
    private lateinit var skip: TextView
    private lateinit var footer: LinearLayout
    private lateinit var backdrop: Backdrop
    private var typing = false
    private var stageRun: android.animation.ValueAnimator? = null
    private var scenes = 0
    /** Room for the small home screen beside the choices. A tablet held upright has more height to spare, so there it stays on top. */
    private val wide get() = resources.configuration.let { it.screenWidthDp >= 620 && it.screenHeightDp < it.screenWidthDp * 1.3f }
    override fun room() = resources.configuration.screenWidthDp.let { if (wide) (it * SIDE).toInt() else it }

    /** The wallpaper picked here, or null for the one the phone has. */
    private var wall: Wall? = null
    private var applied: Wall? = null
    private var lockToo = false
    private var mineSeed: Int? = null
    private var wallSeed: Int? = null
    private var stripAt = 0
    private var centre = true
    private val thumbs = HashMap<String, Bitmap>()

    private var ready = false
    private var week: Map<String, Long> = emptyMap()
    private var best: List<AppEntry> = emptyList()
    private var shelves: List<Pair<String, List<AppEntry>>> = emptyList()
    private val chosen = LinkedHashSet<String>()

    override fun title() = "Setup"

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        again = store.setupDone
        // Matched colours are the better first look. The switch for them is on the wallpaper page.
        if (!again && !store.sp.contains("tone")) store.tone = "auto"
        step = (b?.getString("step") ?: if (again) null else store.setupStep)?.takeIf { it in ALL } ?: WELCOME
        waiting = b?.getString("waiting")
        wall = Wall.parse(b?.getString("wall")); applied = Wall.parse(b?.getString("applied")); lockToo = b?.getBoolean("lock") ?: false
        (b?.getStringArrayList("chosen") ?: store.setupApps)?.let { chosen.addAll(it) }
        b?.getStringArrayList("refused")?.forEach { n -> Ask.entries.find { it.name == n }?.let { refused.add(it) } }
        frame()
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { back() }
        mine()
        load()
        chrome()
        repaint(wall)
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("step", step); out.putString("waiting", waiting); out.putBoolean("lock", lockToo)
        out.putString("wall", wall?.toJson()?.toString()); out.putString("applied", applied?.toJson()?.toString())
        out.putStringArrayList("chosen", ArrayList(chosen)); out.putStringArrayList("refused", ArrayList(refused.map { it.name }))
    }

    @Deprecated("Deprecated in Java") override fun onBackPressed() = back()

    override fun onResume() {
        // A backup was put back, and brought its own finished setup along.
        if (!again && store.setupDone && !isFinishing) { super.onResume(); finish(); return }
        val w = waiting
        // Back from Android's settings: say whether it worked.
        if (w != null) {
            val a = Ask.entries.find { it.name == w }
            if (a != null && a.inSettings) { waiting = null; if (a.on(this)) { refused.remove(a); Buzz.done(root); if (a == Ask.USAGE) load() } else refused.add(a) }
            if (w == HOME && QuickAction.isHome(this)) { waiting = null; super.onResume(); finishSetup(); return }
        }
        super.onResume()
        show()
    }

    // ---- the frame round every page

    private fun frame() {
        root.removeAllViews()
        (body.parent as? ViewGroup)?.removeView(body)
        beside = wide; typing = false
        backdrop = Backdrop(PageBack(getColor(R.color.settings_bg)))
        root.background = backdrop
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(10), dpi(6), dpi(10), 0) }
        fun link(s: String, tap: () -> Unit) = text(this, s, 15f, ACCENT, true).apply {
            gravity = Gravity.CENTER; minHeight = dpi(48); minWidth = dpi(56); setPadding(dpi(12), 0, dpi(12), 0)
            background = ripple(look.press, null, inside(rect(-1, dp(18f)), dpi(4))); setOnClickListener { Buzz.tick(it); tap() }
        }
        back = link("Back") { if (step == WELCOME) startActivity(Intent(this, BackupActivity::class.java)) else back() }; skip = link("Skip setup") { if (again) finish() else go(DONE) }
        steps = Steps(this)
        top.addView(back); top.addView(steps, LinearLayout.LayoutParams(0, dpi(24), 1f).apply { marginStart = dpi(8); marginEnd = dpi(8) }); top.addView(skip)
        root.addView(top, LinearLayout.LayoutParams(-1, -2))
        val mid = LinearLayout(this).apply { orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }
        mini = HomePreview(this)
        stage = FrameLayout(this).apply { addView(mini, FrameLayout.LayoutParams(-1, -1)) }
        footer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(22), dpi(10), dpi(22), dpi(14)) }
        if (wide) {
            // Unfolded, the small home screen stays beside the choices.
            mid.addView(stage, LinearLayout.LayoutParams(0, -1, 1f - SIDE))
            val side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            side.addView(body, LinearLayout.LayoutParams(-1, 0, 1f)); side.addView(footer, foot())
            mid.addView(side, LinearLayout.LayoutParams(0, -1, SIDE))
        } else {
            mid.addView(stage, LinearLayout.LayoutParams(-1, high(step)))
            mid.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        root.addView(mid, LinearLayout.LayoutParams(-1, 0, 1f))
        if (!wide) root.addView(footer, foot())
        root.isFocusableInTouchMode = true
        root.setOnApplyWindowInsetsListener { _, i ->
            val s = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val keys = i.getInsets(WindowInsets.Type.ime()).bottom
            root.setPadding(s.left, s.top, s.right, max(s.bottom, keys))
            val now = keys > s.bottom
            // The keyboard needs the room.
            if (now != typing) { typing = now; if (!wide) stage.visibility = if (now) View.GONE else View.VISIBLE; footer.visibility = if (now) View.GONE else View.VISIBLE }
            WindowInsets.CONSUMED
        }
    }

    /** The buttons are never wider than what is above them. */
    private fun foot() = LinearLayout.LayoutParams(if (room() > 620) dpi(560) else -1, -2).apply { gravity = Gravity.CENTER_HORIZONTAL }

    /** Which of the two layouts is on screen. */
    private var beside = false
    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        stageRun?.cancel()
        if (beside == wide) {
            footer.layoutParams = foot()
            if (!wide) stage.layoutParams = stage.layoutParams.apply { height = high(step) }
            return
        }
        frame(); chrome(); repaint(wall); build(); show()
        root.requestApplyInsets()
    }

    /** How tall the small home screen is on a page. */
    private fun high(s: String): Int {
        val h = resources.configuration.screenHeightDp
        return dpi(when (s) { WELCOME -> if (again) 0 else h * 40 / 100; AI, ACCESS -> 0; DONE -> h * 30 / 100; else -> min(h * 38 / 100, 400) })
    }

    private fun chrome() {
        val i = ALL.indexOf(step)
        steps.set(i, ALL.size - 2)
        steps.visibility = if (step == WELCOME || step == DONE) View.INVISIBLE else View.VISIBLE
        // Nothing lies before the first page, so whoever comes from another phone finds their backup there.
        back.text = if (step == WELCOME) "Restore" else "Back"
        back.contentDescription = if (step == WELCOME) "Restore a backup" else null
        back.visibility = if (step == WELCOME && again) View.INVISIBLE else View.VISIBLE
        skip.text = if (again) "Close" else "Skip setup"
        skip.visibility = if (step == DONE) View.INVISIBLE else View.VISIBLE
        for (v in listOf(back, skip)) v.setTextColor(ACCENT)
    }

    private fun go(to: String) {
        val on = ALL.indexOf(to) >= ALL.indexOf(step)
        if (step == LOOK && on) keepLook()
        if (step == HOME && on && !again) place()
        if (to == DONE && !again && store.homeItems().isEmpty()) place()
        step = to; waiting = null
        if (!again) store.setupStep = to
        hideKeyboard(); root.requestFocus()
        scroller = null
        chrome(); build(); show()
        if (!wide) {
            val from = stage.layoutParams.height; val end = high(to)
            stageRun?.cancel()
            fun set(h: Int) { stage.layoutParams = stage.layoutParams.apply { height = h } }
            if (Feel.calm) set(end) else if (from != end) stageRun = android.animation.ValueAnimator.ofInt(from, end).apply { duration = 420; interpolator = Feel.ENTER; addUpdateListener { set(it.animatedValue as Int) }; start() }
        }
        enter(on)
    }

    private fun next() = go(ALL[min(ALL.size - 1, ALL.indexOf(step) + 1)])
    private fun back() { val i = ALL.indexOf(step); if (i > 0) go(ALL[i - 1]) else if (again) finish() else moveTaskToBack(true) }

    /** What is on the page comes in one after the other. */
    private fun enter(on: Boolean) {
        if (Feel.calm) return
        val col = scroller?.getChildAt(0) as? LinearLayout ?: return
        for (i in 0 until min(col.childCount, 9)) col.getChildAt(i).apply {
            alpha = 0f; translationY = dp(22f); translationX = dp(if (on) 14f else -14f)
            animate().alpha(1f).translationY(0f).translationX(0f).setStartDelay(40L + i * 38L).setDuration(340).setInterpolator(Feel.ENTER).start()
        }
    }

    private fun finishSetup() {
        Buzz.done(root)
        if (again) { finish(); return }
        currencies()
        if (store.homeItems().isEmpty()) place()
        if (store.tone == "auto" && Tone.seed != null) store.toneSeed = Tone.seed
        store.setupDone = true; store.setupStep = null; store.setupApps = null
        store.save(); store.touchDrawer()
        root.postDelayed({ finish() }, 90)
    }

    /** The page ends in empty space of its own, so its soft edge meets the buttons. */
    override fun pad() { scroller?.let { it.setPadding(dpi(16), 0, dpi(16), 0); (it as ViewGroup).getChildAt(0)?.setPadding(0, dpi(2), 0, dpi(22)) } }

    // ---- pieces

    private fun head(col: LinearLayout, title: String, sub: String, mark: Drawable? = null) {
        if (mark != null) {
            // The star shines past its own edge and needs the room.
            val glow = if (mark is Prism) 18 else 0
            col.addView(ImageView(this).apply { setImageDrawable(if (glow > 0) android.graphics.drawable.InsetDrawable(mark, dpi(glow)) else mark) }, LinearLayout.LayoutParams(dpi(72 + glow * 2), dpi(72 + glow * 2)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dpi(max(0, 10 - glow)); bottomMargin = dpi(max(0, 12 - glow)) })
        }
        col.addView(text(this, title, 30f, Color.WHITE, true).apply { gravity = Gravity.CENTER; letterSpacing = -0.015f; setLineSpacing(0f, 1.02f); setPadding(dpi(8), dpi(8), dpi(8), 0); isAccessibilityHeading = true })
        col.addView(text(this, sub, 16f, look.sub).apply { gravity = Gravity.CENTER; setPadding(dpi(12), dpi(10), dpi(12), dpi(14)); setLineSpacing(0f, 1.14f) })
    }

    private fun label(col: LinearLayout, s: String) = col.addView(text(this, s, 14f, look.sub, true).apply { setPadding(dpi(10), dpi(16), dpi(8), dpi(8)); isAccessibilityHeading = true })
    private fun small(col: LinearLayout, s: String): TextView = text(this, s, 13.5f, look.sub).apply { setPadding(dpi(10), dpi(8), dpi(10), dpi(8)); setLineSpacing(0f, 1.12f); col.addView(this, LinearLayout.LayoutParams(-1, -2)) }
    private fun pane() = GlassDrawable(look, dp(24f), false, dp(1f))

    /** One thing on its own piece of glass. */
    private fun line(col: LinearLayout, mark: Drawable, title: String, sub: String?, end: View?, tap: (() -> Unit)?): LinearLayout {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dpi(72); setPadding(dpi(16), dpi(13), dpi(14), dpi(13)) }
        r.addView(ImageView(this).apply { setImageDrawable(mark) }, LinearLayout.LayoutParams(dpi(40), dpi(40)).apply { marginEnd = dpi(14) })
        val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        t.addView(text(this, title, 16.5f, look.text, true))
        if (sub != null) t.addView(text(this, sub, 14f, look.sub).apply { setPadding(0, dpi(3), 0, 0); setLineSpacing(0f, 1.08f) })
        r.addView(t, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dpi(10) })
        if (end != null) r.addView(end)
        r.background = if (tap == null) pane() else ripple(look.press, pane(), rect(-1, dp(24f)))
        if (tap != null) { r.setOnClickListener { tap() }; r.springy() }
        col.addView(r, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(5); bottomMargin = dpi(5) })
        return r
    }

    private fun flip(col: LinearLayout, glyph: String, color: Int, title: String, sub: String?, on: Boolean, set: (Boolean) -> Unit) {
        val s = Switch(this).apply { isChecked = on; isClickable = false; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        lateinit var r: LinearLayout
        r = line(col, BadgeDrawable(this, glyph, color), title, sub, s) { s.toggle(); Buzz.switch(r, s.isChecked); set(s.isChecked) }
        r.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(v: View, i: android.view.accessibility.AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(v, i); i.className = "android.widget.Switch"; i.isCheckable = true; i.isChecked = s.isChecked }
        }
    }

    private fun tick() = ImageView(this).apply { setImageDrawable(Glyph("check", GOOD)); contentDescription = "On"; layoutParams = LinearLayout.LayoutParams(dpi(24), dpi(24)).apply { marginEnd = dpi(6) } }
    private fun chip(s: String) = text(this, s, 14f, ON_ACCENT, true).apply { gravity = Gravity.CENTER; setPadding(dpi(15), dpi(9), dpi(15), dpi(9)); background = rect(ACCENT, dp(18f)) }
    private fun arrow() = ImageView(this).apply { setImageDrawable(Glyph("right", look.sub)); layoutParams = LinearLayout.LayoutParams(dpi(20), dpi(20)) }

    /** Something Android has to allow: a button until it is on, then a tick. */
    private fun need(col: LinearLayout, a: Ask, color: Int, title: String, sub: String, button: String = "Allow") {
        if (!a.built(this)) return
        val on = a.on(this)
        line(col, BadgeDrawable(this, a.glyph, color), title, if (on) "On" else sub, if (on) tick() else chip(button), if (on) null else ({ Buzz.press(root); waiting = a.name; a.request(this) }))
        if (!on && a in refused && a.inSettings) {
            small(col, "Is the switch grey, or does Android say “Restricted setting”? Open App info, tap ⋮ in the corner, choose “Allow restricted settings”, then try again.")
            col.addView(pill("App info") { Ask.appInfo(this) }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dpi(10) })
        }
    }

    /** What you get, and what stays the same without it. */
    private fun compare(col: LinearLayout, on: Boolean, with: String, without: String) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = pane(); setPadding(dpi(18), dpi(16), dpi(18), dpi(16)) }
        fun side(glyph: String, color: Int, name: String, s: String, now: Boolean) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(ImageView(context).apply { setImageDrawable(Glyph(glyph, color)) }, LinearLayout.LayoutParams(dpi(22), dpi(22)).apply { marginEnd = dpi(14) })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(context, if (now) "$name · now" else name, 13.5f, if (now) ACCENT else look.sub, true))
                addView(text(context, s, 15.5f, look.text).apply { setPadding(0, dpi(4), 0, 0); setLineSpacing(0f, 1.1f) })
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        box.addView(side("check", GOOD, "With it on", with, on))
        box.addView(View(this).apply { setBackgroundColor(look.line) }, LinearLayout.LayoutParams(-1, max(1, dpi(1) / 2)).apply { topMargin = dpi(14); bottomMargin = dpi(14) })
        box.addView(side("minus", look.muted, "Without it", without, !on))
        col.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(6); bottomMargin = dpi(8) })
    }

    private fun options(col: LinearLayout, title: String, names: List<String>, at: Int, set: (Int) -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = pane(); setPadding(dpi(14), dpi(14), dpi(14), dpi(10)) }
        box.addView(text(this, title, 16.5f, look.text, true).apply { setPadding(dpi(4), 0, 0, dpi(6)) })
        box.addView(Segments(this, look, names, at, set).apply { contentDescription = title })
        col.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(5); bottomMargin = dpi(5) })
    }

    private fun buttons(main: String, go: () -> Unit, second: String? = null, other: () -> Unit = {}) {
        footer.removeAllViews()
        fun one(s: String, strong: Boolean, tap: () -> Unit) = text(this, s, 16.5f, if (strong) ON_ACCENT else look.text, true).apply {
            gravity = Gravity.CENTER
            background = if (strong) ripple(0x33000000, rect(ACCENT, dp(28f))) else ripple(look.press, GlassDrawable(look, dp(28f), false, dp(1f)), rect(-1, dp(28f)))
            setOnClickListener { Buzz.press(it); tap() }; springy()
        }
        footer.addView(one(main, true, go), LinearLayout.LayoutParams(-1, dpi(56)))
        if (second != null) footer.addView(one(second, false, other), LinearLayout.LayoutParams(-1, dpi(56)).apply { topMargin = dpi(8) })
    }

    // ---- pages

    override fun fill(col: LinearLayout) {
        when (step) {
            WELCOME -> if (again) guide(col) else welcome(col)
            LOOK -> looks(col)
            HOME -> home(col)
            DRAWER -> drawer(col)
            GLANCE -> glance(col)
            AI -> ai(col)
            ACCESS -> access(col)
            else -> done(col)
        }
    }

    private fun welcome(col: LinearLayout) {
        head(col, "A home screen that\nknows what you need", "Your top apps first and AI one tap away, in your wallpaper's colours.")
        small(col, "The recommended setup keeps your wallpaper, picks your apps, and asks for rough location and contacts.").gravity = Gravity.CENTER
        buttons("Use the recommended setup", { recommended() }, "Choose step by step") { next() }
    }

    /** Good choices all round. The wallpaper stays. */
    private fun recommended() {
        store.tone = "auto"; mineSeed?.let { store.toneSeed = it; Tone.set(it) }
        store.themed = true; store.drawerByLetter = false; store.googleDiscover = false; store.searchPos = 2
        suggest(); store.setupApps = chosen.toList()
        val want = listOf(Ask.LOCATION, Ask.CONTACTS).filter { !it.on(this) }
        if (want.isEmpty()) { go(DONE); return }
        waiting = ALL_OF
        requestPermissions(want.map { if (it == Ask.LOCATION) Manifest.permission.ACCESS_COARSE_LOCATION else Manifest.permission.READ_CONTACTS }.toTypedArray(), BOTH)
    }

    private class Feature(val glyph: String, val color: Int, val name: String, val without: String, val on: Boolean, val step: String)
    private fun features(): List<Feature> = listOfNotNull(
        Feature("home", BLUE, "Your home app", "The Home button still opens the old one", QuickAction.isHome(this), DONE),
        Feature("chart", TEAL, "Most-used apps first", "Tiles only follow what you open from here", Ask.USAGE.on(this), HOME),
        Feature("cloud", SKY, "Weather and air quality", "No place to show them for", locationWorks(this) || store.city != null, GLANCE),
        Feature("spark", VIOLET, "Answers on the Ask AI page", "Questions open in an assistant's own app or page", Models.connected(store).isNotEmpty(), AI),
        Feature("person", GREEN, "People in search", "Search only shows apps", Ask.CONTACTS.on(this), ACCESS),
        if (Ask.BADGES.built(this)) Feature("bell", RED, "Notification dots", "Apps don't show what is waiting", Ask.BADGES.on(this), ACCESS) else null,
        if (Ask.SLEEP.built(this)) Feature("moon", ORANGE, "Double tap to sleep", "The power button turns the screen off", Ask.SLEEP.on(this), ACCESS) else null,
    )

    private fun guide(col: LinearLayout) {
        head(col, "Setup guide", "See what each part does, and turn on what you want.", BadgeDrawable(this, "spark", VIOLET))
        label(col, "Your features")
        for (f in features()) line(col, BadgeDrawable(this, f.glyph, f.color), f.name, if (f.on) "On" else f.without, if (f.on) tick() else arrow()) { Buzz.tick(root); go(f.step) }
        buttons("Go through every step", { next() })
    }

    // ---- wallpaper and colour

    private fun looks(col: LinearLayout) {
        head(col, "Set the mood", "Pick a wallpaper. The glass, icons and buttons can take on its colour.")
        val strip = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; clipToPadding = false; isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(dpi(20)) }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dpi(2), dpi(4), dpi(2), dpi(4)) }
        fun cell(name: String, on: Boolean, face: Drawable?, k: Wall?, tap: () -> Unit) {
            val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; contentDescription = "$name wallpaper"; isSelected = on; setOnClickListener { Buzz.tick(it); tap() }; springy() }
            val f = FrameLayout(this).apply { background = rect(0, dp(20f)).apply { setStroke(dpi(2), if (on) ACCENT else 0) }; setPadding(dpi(5), dpi(5), dpi(5), dpi(5)) }
            val v = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = rect(0x24FFFFFF, dp(15f)); clipToOutline = true; if (face != null) setImageDrawable(face) }
            f.addView(v, FrameLayout.LayoutParams(-1, -1))
            if (k != null) thumb(k) { v.setImageBitmap(it) }
            if (on) f.addView(ImageView(this).apply { setImageDrawable(Glyph("check", ON_ACCENT)); background = rect(ACCENT, dp(12f)); setPadding(dpi(4), dpi(4), dpi(4), dpi(4)) }, FrameLayout.LayoutParams(dpi(24), dpi(24), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dpi(4), dpi(4)) })
            c.addView(f, LinearLayout.LayoutParams(dpi(76), dpi(124)))
            c.addView(text(this, name, 13f, if (on) look.text else look.sub, on).apply { gravity = Gravity.CENTER; setPadding(0, dpi(5), 0, 0) })
            row.addView(c, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dpi(6) })
        }
        val w = wall
        cell("Yours", w == null, android.graphics.drawable.BitmapDrawable(resources, mineBitmap), null) { pick(null) }
        cell("Photo", w?.style == WallStyle.PHOTO, if (w?.style == WallStyle.PHOTO) null else android.graphics.drawable.InsetDrawable(Glyph("image", look.text), dpi(20), dpi(44), dpi(20), dpi(44)), w?.takeIf { it.style == WallStyle.PHOTO }) {
            try { startActivityForResult(Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*"), PHOTO) } catch (_: Exception) { Toast.makeText(this, "This phone has no photo picker", Toast.LENGTH_SHORT).show() }
        }
        for ((name, k) in WALLS) {
            val mineNow = w != null && w.style == k.style && w.colours == k.colours
            cell(name, mineNow, null, if (mineNow) w else k) { if (!mineNow) pick(k.copy()) }
        }
        strip.addView(row); col.addView(strip, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dpi(4) })
        strip.setOnScrollChangeListener { _, x, _, _, _ -> stripAt = x }
        strip.post {
            strip.scrollTo(stripAt, 0)
            val on = (0 until row.childCount).map { row.getChildAt(it) }.firstOrNull { it.isSelected }
            if (centre && on != null) { centre = false; strip.smoothScrollTo(max(0, on.left - (strip.width - on.width) / 2), 0) }
        }
        if (w != null && w.style != WallStyle.PHOTO) col.addView(pill("Draw it differently") { Buzz.press(root); pick(w.copy().apply { seed = kotlin.random.Random.nextInt(1, 9999) }) }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL })
        flip(col, "palette", VIOLET, "Match the wallpaper", "Glass and buttons take on its main colour", store.tone.isNotEmpty()) { store.tone = if (it) "auto" else ""; tint(); build(); show() }
        flip(col, "apps", BLUE, "Icons in one style", "Themed icons, for a calmer screen", store.themed) { store.themed = it; store.touchDrawer(); load() }
        if (w != null) {
            flip(col, "lock", TEAL, "On the lock screen too", null, lockToo) { lockToo = it; applied = null }
            small(col, "This takes the place of your wallpaper when you continue. Android can't give the old one back to AI Launcher, so keep a copy if you want it again.")
        }
        small(col, "There is a whole wallpaper studio in the settings, where AI can draw one from your words.")
        buttons("Continue", { next() })
    }

    private fun pick(k: Wall?) { wall = k; centre = true; repaint(k) }

    /** Shows [k] everywhere on this page, with its colour. */
    private fun repaint(k: Wall?) {
        if (k == null) { wallSeed = null; mineBitmap?.let { mini.paper(it, mineLight, Veil.of(store, mineColours, mineLight)) }; backdrop.show(null); tint(); if (!isFinishing) { chrome(); build() }; return }
        val app = applicationContext
        painter.execute {
            val b = try { Walls.render(app, k, 420, 866) } catch (_: Throwable) { null }
            val far = try { Walls.render(app, k.copy().apply { soft = 100 }, 120, 240) } catch (_: Throwable) { null }
            val light = b != null && Walls.wantsDark(b)
            val colours = b?.let { try { android.app.WallpaperColors.fromBitmap(it) } catch (_: Exception) { null } }
            val seed = colours?.let { Tone.main(it) }
            runOnUiThread {
                if (isDestroyed || wall != k) return@runOnUiThread
                if (b == null) { wall = null; repaint(null); return@runOnUiThread }
                wallSeed = seed
                mini.paper(b, light, Veil.of(store, colours, light)); backdrop.show(far); tint(); chrome(); build()
            }
        }
    }

    /** The colour of the buttons here follows what is picked. */
    private fun tint() {
        val s = if (store.tone.isEmpty()) null else if (wall != null) wallSeed else if (store.tone == "auto") mineSeed else Wall.colour(store.tone)
        if (Tone.set(s)) { chrome(); mini.glass() }
    }

    private fun thumb(k: Wall, done: (Bitmap) -> Unit) {
        val key = k.toJson().toString()
        thumbs[key]?.let { done(it); return }
        val app = applicationContext
        painter.execute {
            val b = try { Walls.render(app, k, 150, 260) } catch (_: Throwable) { null } ?: return@execute
            runOnUiThread { if (!isDestroyed) { thumbs[key] = b; done(b) } }
        }
    }

    private var mineBitmap: Bitmap? = null
    private var mineLight = false
    private var mineColours: android.app.WallpaperColors? = null
    /** Android doesn't show an app the wallpaper itself, only its main colours, so those stand in for it. */
    private fun mine() {
        if (Walls.ours(this, store)) Wall.parse(store.wall)?.let { k ->
            val b = try { Walls.render(this, if (store.wallNight && k.pair) k.nightly() else k, 210, 433) } catch (_: Throwable) { null }
            if (b != null) { mineBitmap = b; mineLight = store.wallLight; mineSeed = store.wallSeed; mineColours = try { android.app.WallpaperColors.fromBitmap(b) } catch (_: Exception) { null }; return }
        }
        val wc = try { WallpaperManager.getInstance(this).getWallpaperColors(WallpaperManager.FLAG_SYSTEM) } catch (_: Exception) { null }
        mineSeed = wc?.let { Tone.main(it) }; mineColours = wc
        val all = listOfNotNull(wc?.primaryColor, wc?.secondaryColor, wc?.tertiaryColor).map { it.toArgb() }.ifEmpty { listOf(0xFF26407A.toInt(), 0xFF070B1D.toInt()) }
        val b = Bitmap.createBitmap(105, 216, Bitmap.Config.ARGB_8888)
        val cs = if (all.size == 1) listOf(all[0], all[0]) else all
        Canvas(b).drawRect(0f, 0f, 105f, 216f, Paint().apply { isDither = true; shader = LinearGradient(0f, 0f, 60f, 216f, cs.toIntArray(), null, Shader.TileMode.CLAMP) })
        mineBitmap = b
        mineLight = wc != null && wc.colorHints and android.app.WallpaperColors.HINT_SUPPORTS_DARK_TEXT != 0
    }

    /** Hands the wallpaper to Android while the next page is already there. */
    private fun keepLook() {
        store.toneSeed = Tone.seed
        val k = wall ?: return
        if (k == applied) return
        applied = k
        val app = applicationContext; val s = store
        val which = WallpaperManager.FLAG_SYSTEM or if (lockToo) WallpaperManager.FLAG_LOCK else 0
        val night = resources.configuration.isNightModeActive
        Thread { Walls.put(app, s, k, which, night)?.let { why -> android.os.Handler(app.mainLooper).post { Toast.makeText(app, why, Toast.LENGTH_LONG).show() } } }.start()
    }

    // ---- apps

    /** Reads the apps, how much each was used, and draws their icons, away from the main thread. */
    private fun load() {
        val app = applicationContext; val s = store; val p = pal
        Thread {
            try {
                if (!AppRepo.complete) AppRepo.load(app)
                val w = Rank.week(app)
                val me = AppRepo.serialOfMe(app)
                val own = AppRepo.visible(s).filter { it.serial == me && it.pkg != app.packageName }
                val used = w.entries.filter { it.value > 60_000 }.sortedByDescending { it.value }.mapNotNull { u -> own.firstOrNull { it.pkg == u.key } }
                val known = COMMON.mapNotNull { k -> own.firstOrNull { it.pkg == k } }
                val order = (used + known + own.sortedBy { it.label.lowercase() }).distinctBy { it.key }
                val model = ShelfModel(s)
                val by = own.groupBy { model.shelfOf(it) }
                val groups = model.shelves.filter { !it.hidden && it.id != ShelfModel.MOST }.mapNotNull { sh -> by[sh.id]?.takeIf { it.size >= 2 }?.let { l -> sh.name to l.sortedBy { order.indexOf(it) }.take(5) } }.sortedByDescending { it.second.size }.take(5)
                for (e in order.take(44) + groups.flatMap { it.second }) IconCache.forApp(app, e, p, s.themed)
                runOnUiThread { if (!isDestroyed) { week = w; best = order; shelves = groups; ready = true; if (store.layoutGen < 2) Seed.run(store) {}; build(); show() } }
            } catch (e: Exception) { android.util.Log.w("AiLauncher", "setup couldn't read the apps", e) }
        }.start()
    }

    private fun dock() = store.items.filter { it.container == "dock" }.mapNotNull { it.pkg }.toSet()
    private fun candidates(): List<AppEntry> { val d = dock(); return best.filter { it.pkg !in d } }
    private fun suggest() { if (chosen.isEmpty()) chosen.addAll(candidates().take(9).map { it.key }) }
    private fun tier(n: Int) = if (store.arranged) TileView.SMALL else if (n < store.bigCount) TileView.BIG else if (n < store.bigCount + store.medCount) TileView.MEDIUM else TileView.SMALL

    /** Puts the chosen apps on the home screen. The first ones get the big and medium tiles. Only during the first setup. */
    private fun place() {
        if (!ready) return
        suggest()
        store.items.removeAll { it.type == "app" && it.container == "home" }
        chosen.mapNotNull { AppRepo.findByKey(it) }.forEachIndexed { n, e ->
            val t = tier(n)
            store.items.add(Item(store.nextId(), "app", "home", if (store.arranged) -1 else 0, if (store.arranged) -1 else 0).apply { pkg = e.pkg; cls = e.cls; user = e.serial; tier = t; base = t })
        }
        if (store.arranged) store.qaCell = intArrayOf(-1, -1, 0)
        store.setupApps = chosen.toList()
        store.save()
    }

    private fun home(col: LinearLayout) {
        head(col, "Your apps, your order", if (again) "How the home screen is laid out." else "Tap the ones you want close. They land above as you pick them.")
        if (!again) {
            if (!ready) small(col, "Looking at your apps…")
            else {
                suggest()
                val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = pane(); setPadding(dpi(8), dpi(12), dpi(8), dpi(4)) }
                val n = 5
                val list = (chosen.mapNotNull { AppRepo.findByKey(it) } + candidates()).distinctBy { it.key }.sortedBy { e -> candidates().indexOf(e).let { if (it < 0) 999 else it } }.let { l -> l.filterIndexed { i, e -> i < 15 || e.key in chosen } }
                val grid = GridLayout(this).apply { columnCount = n }
                for (e in list) {
                    val c = FrameLayout(this)
                    val ic = ImageView(this).apply { setImageDrawable(IconCache.forApp(this@SetupActivity, e, pal, store.themed)) }
                    c.addView(ic, FrameLayout.LayoutParams(dpi(46), dpi(46), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dpi(6) })
                    val mark = ImageView(this).apply { setImageDrawable(Glyph("check", ON_ACCENT)); background = rect(ACCENT, dp(10f)); setPadding(dpi(3), dpi(3), dpi(3), dpi(3)) }
                    c.addView(mark, FrameLayout.LayoutParams(dpi(20), dpi(20), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dpi(1); leftMargin = dpi(21) })
                    c.addView(text(this, e.label, 12f, look.text).apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, FrameLayout.LayoutParams(-1, -2).apply { topMargin = dpi(57); marginStart = dpi(2); marginEnd = dpi(2) })
                    fun draw(move: Boolean) {
                        val on = e.key in chosen
                        c.isSelected = on; c.contentDescription = "${e.label}, ${if (on) "chosen" else "not chosen"}"
                        val a = if (on) 1f else 0.5f; val z = if (on) 1f else 0f
                        if (!move || Feel.calm) { ic.alpha = a; mark.scaleX = z; mark.scaleY = z; mark.alpha = z }
                        else { ic.animate().alpha(a).setDuration(160).start(); mark.animate().scaleX(z).scaleY(z).alpha(z).setDuration(240).setInterpolator(if (on) android.view.animation.OvershootInterpolator(2.2f) else Feel.ENTER).start() }
                    }
                    c.setOnClickListener { val on = chosen.add(e.key); if (!on) chosen.remove(e.key); Buzz.switch(it, on); store.setupApps = chosen.toList(); draw(true); show() }
                    c.springy(); draw(false)
                    grid.addView(c, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply { width = 0; height = dpi(80) })
                }
                box.addView(grid)
                box.addView(pill("Choose from all apps") {
                    val all = AppRepo.visible(store).filter { it.pkg != packageName }.map { PickRow(it.key, it.label, null, IconCache.forApp(this, it, pal, store.themed)) }
                    showPicker(this, pal, "Choose apps", all, true, chosen.toSet()) { keys -> chosen.clear(); chosen.addAll(keys); store.setupApps = keys; build(); show() }
                }.apply { background = ripple(look.press, null, rect(-1, dp(20f))) }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL })
                col.addView(box, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dpi(5) })
            }
        }
        need(col, Ask.USAGE, TEAL, "Know my favourites", "With Usage access the most-used apps get the big tiles. It stays on this phone")
        if (!again) options(col, "Who arranges the tiles?", listOf("By use", "I do"), if (store.arranged) 1 else 0) { store.arranged = it == 1; show() }
        options(col, "Search bar", listOf("Top", "Clock", "Dock", "Bottom", "Off"), store.searchPos) { store.searchPos = it; show() }
        if (again) line(col, BadgeDrawable(this, "grid", BLUE), "Home screen settings", "Tile sizes, pages and who arranges them", arrow()) { startActivity(SettingsActivity.of(this, SettingsActivity.HOME)) }
        buttons("Continue", { next() })
    }

    private fun drawer(col: LinearLayout) {
        head(col, "One swipe away", "Swipe up for all your apps, and to the right for the news.")
        options(col, "All apps", listOf("Shelves", "A to Z"), if (store.drawerByLetter) 1 else 0) { store.drawerByLetter = it == 1; store.touchDrawer(); build(); show() }
        options(col, "Icon size", listOf("Small", "Medium", "Large"), store.iconSize) { store.iconSize = it; store.touchDrawer() }
        flip(col, "search", SKY, "Start typing at once", "A swipe up opens the keyboard too", store.swipeTypes) { store.swipeTypes = it }
        if (!store.drawerByLetter) {
            flip(col, "work", ORANGE, "Work hours", "Work apps come first while you work. Social apps and games step back", store.workOn) { store.workOn = it; store.touchDrawer(); build() }
            if (store.workOn) card(col, null) {
                days()
                link("Start", clock(store.workStart), false) { time(store.workStart) { store.workStart = it; build() } }
                link("End", clock(store.workEnd), false) { time(store.workEnd) { store.workEnd = it; build() } }
            }
        }
        options(col, "A swipe to the right opens", listOf("AI Launcher's news", "Google Discover"), if (store.googleDiscover) 1 else 0) { store.googleDiscover = it == 1; build() }
        if (!store.googleDiscover) line(col, BadgeDrawable(this, "news", RED), "Topics", store.newsTopics.joinToString(", ") { News.name(it) }, arrow()) { News.pickTopics(this, store) { build() } }
        buttons("Continue", { next() })
    }

    /** The first list is the dollar and the phone's own currency. */
    private fun currencies(): List<String> {
        if (!store.sp.contains("currencies")) store.currencies = listOf("USD", localCurrency(this)).distinct()
        return store.currencies
    }

    private fun glance(col: LinearLayout) {
        head(col, "Your day at a glance", "A greeting, the weather and your exchange rates, under the clock.")
        field(col, "What should it call you?", store.userName, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME or InputType.TYPE_TEXT_FLAG_CAP_WORDS) { store.userName = it.trim(); store.save(); show() }.contentDescription = "Your name"
        need(col, Ask.LOCATION, SKY, "Local weather", "Uses your rough location, only while the home screen is open")
        if (!locationWorks(this)) {
            label(col, if (Ask.LOCATION.on(this)) "Location is switched off, so choose a city" else "Or choose a city")
            store.city?.let { c -> line(col, BadgeDrawable(this, "place", SKY), c.name?.substringBefore(',') ?: "Your city", "Tap to remove", tick()) { store.city = null; build(); show() } }
            cityBox(col) { Buzz.done(root); build(); show() }
        }
        val list = currencies()
        line(col, BadgeDrawable(this, "chart", GREEN), "Exchange rates", "${store.baseCurrency} against ${list.filter { it != store.baseCurrency }.joinToString(", ").ifEmpty { "nothing yet" }}", arrow()) { startActivity(SettingsActivity.of(this, SettingsActivity.CURRENCIES)) }
        buttons("Continue", { next() })
    }

    // ---- Ask AI

    private fun ai(col: LinearLayout) {
        val on = Models.connected(store)
        head(col, "AI, one tap away", "Ask anything from the home screen, with the assistant you already use.", Prism())
        compare(col, on.isNotEmpty(), "Answers appear inside the launcher, from one model or several at once.", "Ask AI still works. Your question opens in the assistant's own app or page.")
        label(col, "Connect a service")
        val shown = (on + listOf(Service.CLAUDE, Service.OPENAI, Service.GEMINI)).distinct()
        for (s in shown) line(col, MarkDrawable(s), s.app, if (s in on) "Connected" else if (s == Service.OPENAI) "Sign in with your plan, or add an API key" else "Add your own API key", if (s in on) tick() else arrow()) { startActivity(Intent(this, AnswersActivity::class.java).putExtra("service", s.id)) }
        line(col, BadgeDrawable(this, "more", GREY), "More services", "Copilot, Grok, Perplexity, OpenRouter, your own server and others", arrow()) { startActivity(Intent(this, AnswersActivity::class.java)) }
        small(col, "Keys stay on this phone. With a key you pay the service for what you use. A plan you sign in with has its own limits.")
        label(col, "The tile in the middle of your home screen")
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = pane(); setPadding(dpi(8), dpi(12), dpi(8), dpi(6)) }
        val grid = GridLayout(this).apply { columnCount = 4 }
        for ((target, name, glyph) in QuickAction.BUILT_IN) {
            val sel = store.qaTarget == target && !store.qaHidden
            grid.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; isSelected = sel; contentDescription = name
                addView(ImageView(context).apply { setImageDrawable(Glyph(glyph, if (sel) ON_ACCENT else look.text)); background = rect(if (sel) ACCENT else look.plate, dp(18f)); setPadding(dpi(14), dpi(14), dpi(14), dpi(14)) }, LinearLayout.LayoutParams(dpi(52), dpi(52)))
                addView(text(context, name, 12.5f, if (sel) look.text else look.sub, sel).apply { gravity = Gravity.CENTER; setPadding(0, dpi(6), 0, dpi(8)); maxLines = 1 })
                setOnClickListener { Buzz.tick(it); store.qaTarget = target; store.qaName = name; store.qaLabel = ""; store.qaIcon = ""; store.qaHidden = false; store.save(); build(); show() }
                springy()
            }, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply { width = 0 })
        }
        // The last cell leads to everything else the tile can open.
        grid.addView(LinearLayout(this).apply {
            val other = QuickAction.BUILT_IN.none { it.first == store.qaTarget }
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; isSelected = other; contentDescription = "An app or a link"
            addView(ImageView(context).apply { setImageDrawable(Glyph("plus", if (other) ON_ACCENT else look.text)); background = rect(if (other) ACCENT else look.plate, dp(18f)); setPadding(dpi(14), dpi(14), dpi(14), dpi(14)) }, LinearLayout.LayoutParams(dpi(52), dpi(52)))
            addView(text(context, "App or link", 12.5f, look.sub).apply { gravity = Gravity.CENTER; setPadding(0, dpi(6), 0, dpi(8)); maxLines = 1 })
            setOnClickListener { Buzz.tick(it); startActivity(Intent(this@SetupActivity, QuickActionActivity::class.java)) }; springy()
        }, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply { width = 0 })
        box.addView(grid); col.addView(box)
        buttons(if (on.isEmpty()) "Continue without a service" else "Continue", { next() })
    }

    private fun access(col: LinearLayout) {
        head(col, "A few things to allow", "Each one is up to you, and you can change your mind in the settings.", BadgeDrawable(this, "shield", GREEN))
        val asks = Ask.offered(this).filter { it == Ask.CONTACTS || it == Ask.USAGE || it == Ask.BADGES || it == Ask.SLEEP }
        val on = asks.all { it.on(this) }
        compare(col, on, "Search finds people as well as apps" + (if (Ask.BADGES.built(this)) ", and dots mark what is waiting." else ", and your favourites come first."), "Everything else works the same.")
        need(col, Ask.CONTACTS, GREEN, "People in search", "Names are read while you search, and stay on this phone")
        need(col, Ask.USAGE, TEAL, "Most-used apps first", "Reads app names and how long each was open, nothing inside them")
        need(col, Ask.BADGES, RED, "Notification dots", "Only looks at which app a notification is from, never the text")
        need(col, Ask.SLEEP, ORANGE, "Double tap to sleep", "A small accessibility service that turns the screen off. It can't read your screen", "Turn on")
        buttons("Continue", { next() })
    }

    private fun done(col: LinearLayout) {
        val home = QuickAction.isHome(this)
        val all = features(); val miss = all.filter { !it.on && it.name != "Your home app" }
        head(col, if (again) "All set" else if (home) "It's ready" else "One last thing", if (again || home) "${all.count { it.on }} of ${all.size} features are on." + (if (miss.isEmpty()) "" else " You can add the rest at any time.")
            else "Make AI Launcher your home app and the Home button brings you here. You can always change it back.")
        label(col, "Good to know")
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = pane(); setPadding(dpi(18), dpi(10), dpi(18), dpi(10)) }
        for ((g, s) in listOf("up" to "Swipe up for all your apps and search", "right" to "Swipe right for the news", "plus" to "Hold an empty spot to add apps, widgets and pages", "spark" to "Hold an app for its shortcuts and sizes")) box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dpi(9), 0, dpi(9))
            addView(ImageView(context).apply { setImageDrawable(Glyph(g, ACCENT)) }, LinearLayout.LayoutParams(dpi(22), dpi(22)).apply { marginEnd = dpi(14) })
            addView(text(context, s, 15.5f, look.text), LinearLayout.LayoutParams(0, -2, 1f))
        })
        col.addView(box, LinearLayout.LayoutParams(-1, -2))
        if (miss.isNotEmpty()) {
            label(col, "Still to turn on")
            for (f in miss) line(col, BadgeDrawable(this, f.glyph, f.color), f.name, f.without, arrow()) { Buzz.tick(root); go(f.step) }
            small(col, "The setup guide stays in the settings, under System.")
        }
        if (again || home) buttons(if (again) "Done" else "Go to my home screen", { finishSetup() })
        else buttons("Make it my home app", { waiting = HOME; startActivityForResult(QuickAction.homeRequest(this), ROLE) }, "Not now") { finishSetup() }
    }

    // ---- the small home screen

    private fun show() {
        if (!::mini.isInitialized) return
        fun draw(e: AppEntry): Drawable = IconCache.forApp(this, e, pal, store.themed)
        val placed = if (again) store.homeItems().filter { it.type == "app" && it.page == 0 } else emptyList()
        val list = if (again) placed.mapNotNull { i -> AppRepo.find(i.pkg, i.cls, i.user)?.let { it to i.tier } }
            else { if (ready) suggest(); chosen.mapNotNull { AppRepo.findByKey(it) }.mapIndexed { n, e -> e to tier(n) } }
        val dock = store.items.filter { it.container == "dock" }.sortedBy { it.col }.mapNotNull { AppRepo.find(it.pkg, it.cls, it.user) }.map { draw(it) }
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val hello = when (hour) { in 5..11 -> "Good morning"; in 12..16 -> "Good afternoon"; in 17..21 -> "Good evening"; else -> "Good night" }
        val codes = Flavor.lineCurrencies(store).ifEmpty { listOf(localCurrency(this)).filter { it != store.baseCurrency } }
        val grand = scenes == 0 && list.isNotEmpty()
        if (list.isNotEmpty()) scenes++
        mini.show(HomePreview.Scene(
            list.map { (e, _) -> HomePreview.Mini(e.key, e.label, draw(e)) }, list.map { it.second }, dock,
            QuickAction.label(store), QuickAction.icon(this, pal, Color.WHITE), store.searchPos,
            if (store.userName.isEmpty()) hello else "$hello, ${store.userName}",
            if (locationWorks(this)) "Weather where you are" else store.city?.name?.substringBefore(',')?.let { "Weather in $it" } ?: "",
            if (codes.isEmpty()) "" else "1 ${store.baseCurrency} → " + codes.take(3).joinToString(", "),
            if (step != DRAWER) HomePreview.CLOSED else if (store.drawerByLetter) HomePreview.LETTERS else HomePreview.SHELVES,
            if (step == DRAWER) shelves.map { (n, l) -> n to l.map { draw(it) } } else emptyList(),
            if (step == DRAWER) best.sortedBy { it.label.lowercase() }.filter { it in best.take(44) }.take(40).map { draw(it) } else emptyList(),
        ), grand)
    }

    // ---- answers from Android

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r)
        if (r.isEmpty()) return
        waiting = null
        if (code == BOTH) {
            for (a in listOf(Ask.LOCATION, Ask.CONTACTS)) { store.sp.edit().putBoolean("asked_${a.name}", true).apply(); a.answered(this) }
            store.weatherJson = null; go(DONE); return
        }
        val a = Ask.entries.firstOrNull { Ask.REQUEST + it.ordinal == code } ?: return
        a.answered(this)
        if (a.on(this)) { Buzz.done(root); if (a == Ask.LOCATION) store.weatherJson = null } else Buzz.no(root)
        build(); show()
    }

    @Deprecated("Deprecated in Java") override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(code, result, data)
        if (code == ROLE && !QuickAction.isHome(this)) waiting = null
        val uri = data?.data
        if (code != PHOTO || result != RESULT_OK || uri == null) return
        val app = applicationContext
        painter.execute {
            val name = Walls.take(app, uri)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (name == null) Toast.makeText(this, "Couldn't read that photo", Toast.LENGTH_SHORT).show()
                else pick(Wall(WallStyle.PHOTO).apply { photo = name; calm = 25 })
            }
        }
    }

    override fun onDestroy() { super.onDestroy(); painter.shutdown(); if (isFinishing) Tone.set(if (store.tone.isEmpty()) null else store.toneSeed) }
    private val painter = Executors.newSingleThreadExecutor()

    companion object {
        private const val ROLE = 1; private const val PHOTO = 2; private const val BOTH = 41
        private const val SIDE = 0.58f
        private const val ALL_OF = "all"
        const val WELCOME = "welcome"; const val LOOK = "look"; const val HOME = "home"; const val DRAWER = "drawer"
        const val GLANCE = "glance"; const val AI = "ai"; const val ACCESS = "access"; const val DONE = "done"
        val ALL = listOf(WELCOME, LOOK, HOME, DRAWER, GLANCE, AI, ACCESS, DONE)

        private val GOOD = 0xFF7FE0AE.toInt()
        private val BLUE = 0xFF2675ED.toInt(); private val TEAL = 0xFF159C96.toInt(); private val SKY = 0xFF269FD8.toInt(); private val VIOLET = 0xFF605BEA.toInt()
        private val GREEN = 0xFF219360.toInt(); private val RED = 0xFFE94660.toInt(); private val ORANGE = 0xFFEE8B21.toInt(); private val GREY = 0xFF64758F.toInt()

        /** The sun over the dunes stands right behind the tiles, so those are a little darker. */
        private fun drawn(s: WallStyle, colours: String, n: Int) = Wall(s).apply { this.colours = Walls.PALETTES.first { it.first == colours }.second; seed = n; if (s == WallStyle.DUNES) dim = 22 }
        private val WALLS = listOf(
            "Aurora" to drawn(WallStyle.AURORA, "Midnight", 7), "Dusk" to drawn(WallStyle.DUNES, "Dusk", 3), "Ocean" to drawn(WallStyle.WAVES, "Ocean", 5),
            "Lilac" to drawn(WallStyle.AURORA, "Lilac", 11), "Ember" to drawn(WallStyle.HALO, "Ember", 2), "Forest" to drawn(WallStyle.DUNES, "Forest", 8),
            "Night" to drawn(WallStyle.NIGHT, "Midnight", 4), "Sand" to drawn(WallStyle.DUNES, "Sand", 6), "Blossom" to drawn(WallStyle.WAVES, "Blossom", 9), "Neon" to drawn(WallStyle.AURORA, "Neon", 5),
        )

        /** Apps many people have, for a phone whose use can't be read yet. */
        private val COMMON = ("com.whatsapp com.google.android.gm com.google.android.apps.maps com.google.android.youtube com.google.android.apps.photos com.google.android.calendar " +
            "com.spotify.music com.instagram.android com.microsoft.office.outlook org.telegram.messenger com.google.android.apps.youtube.music com.netflix.mediaclient " +
            "com.anthropic.claude com.openai.chatgpt com.facebook.katana com.android.chrome com.google.android.deskclock com.android.vending com.android.settings").split(' ')
    }
}
