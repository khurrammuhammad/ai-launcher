package app.tiffin.launcher

import android.app.Activity
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.util.Consumer
import androidx.window.java.layout.WindowInfoTrackerCallbackAdapter
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo
import kotlin.math.roundToInt

// Everything for phones that fold: how the phone is held, the board that fills the page beside the tiles, and two apps side by side.

/** The home screen of an unfolded phone: two pages next to each other, with the crease between them. */
var Store.foldTwo: Boolean
    get() = sp.getBoolean("foldTwo", true)
    set(v) = sp.edit().putBoolean("foldTwo", v).apply()
/** Half open with the crease lying down: the clock stands on the upper half. */
var Store.foldStand: Boolean
    get() = sp.getBoolean("foldStand", true)
    set(v) = sp.edit().putBoolean("foldStand", v).apply()
/** The unfolded home screen turns along with the phone. */
var Store.foldTurn: Boolean
    get() = sp.getBoolean("foldTurn", true)
    set(v) = sp.edit().putBoolean("foldTurn", v).apply()

/** Honor hides its own dock on the home screen and shows it in apps. With this on, the unfolded home screen is an app. */
var Store.foldDock: Boolean
    get() = sp.getBoolean("honorDock", true)
    set(v) = sp.edit().putBoolean("honorDock", v).remove("dockMisses").apply()

/** Times in a row that AI Launcher didn't come back after waking Honor's dock. At 3 it has given up on that. */
var Store.dockMisses: Int
    get() = sp.getInt("dockMisses", 0)
    set(v) = sp.edit().putInt("dockMisses", v).apply()

/** The screen that Honor's own home screen was last open on, and since which restart. See [Fold.stale]. */
var Store.honorSaw: String
    get() = sp.getString("honorSaw", "") ?: ""
    set(v) = sp.edit().putString("honorSaw", v).apply()
/** Times in a row that AI Launcher didn't come straight back from that. */
var Store.honorMisses: Int
    get() = sp.getInt("honorMisses", 0)
    set(v) = sp.edit().putInt("honorMisses", v).apply()

/** The cards on the board: media, hours, recent and pairs. */
var Store.foldCards: Set<String>
    get() = sp.getString("foldCards", null)?.split(",")?.filterTo(LinkedHashSet()) { it.isNotEmpty() } ?: setOf("media", "hours", "recent", "pairs")
    set(v) = sp.edit().putString("foldCards", v.joinToString(",")).apply()
fun Store.foldLook() = "$foldTwo $foldStand $foldTurn ${foldCards.sorted()}"

/** Apps that were opened side by side, the newest first: the keys of the left and the right one. */
var Store.pairs: List<Pair<String, String>>
    get() = (sp.getString("pairs", "") ?: "").split('\n').mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } }
    set(v) = sp.edit().putString("pairs", v.take(8).joinToString("\n") { "${it.first}\t${it.second}" }).apply()

object Fold {
    /** Only Honor is known to hide its dock this way. */
    fun hidesDock(ctx: Context) = canFold(ctx) && android.os.Build.MANUFACTURER.equals("HONOR", true) && honorHome(ctx) != null

    fun still(act: Activity): android.os.Bundle = android.app.ActivityOptions.makeCustomAnimation(act, 0, 0).toBundle()

    /** Honor's own home screen, which also draws the dock. */
    fun honorHome(ctx: Context): Intent? {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage("com.hihonor.android.launcher")
        val a = ctx.packageManager.resolveActivity(i, 0)?.activityInfo ?: return null
        return Intent(i).setClassName(a.packageName, a.name)
    }

    /**
     * Honor's own launcher draws the recent apps, also with another home app, and lays them out for the screen that its own home
     * screen was last open on. [WakeActivity] opens that unfolded, so once folded the cards would be squeezed together.
     * One that has just started is fine as it is.
     */
    fun stale(ctx: Context, store: Store) = hidesDock(ctx) && store.honorMisses < 2 && !roomy(ctx.resources.configuration) && store.honorSaw == screen(ctx, true)
    fun screen(ctx: Context, open: Boolean = roomy(ctx.resources.configuration)) = "${android.provider.Settings.Global.getInt(ctx.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 0)} ${if (open) "open" else "shut"}"

    fun canFold(ctx: Context) = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE)
    /** Room for two pages next to each other. */
    fun roomy(c: Configuration) = c.screenWidthDp >= 600 && c.screenHeightDp >= 600
    /** The same for the screen itself. An upright page on a tablet lying on its side gets a narrow window, which says nothing about the screen. */
    fun big(act: Activity): Boolean {
        val m = act.display?.mode ?: return roomy(act.resources.configuration)
        return minOf(m.physicalWidth, m.physicalHeight) >= 600 * act.resources.displayMetrics.density
    }
    /** Folded, everything stays upright. Unfolded and on a tablet it may turn. */
    fun turn(act: Activity, store: Store) = if (big(act) && store.foldTurn) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
}

/** Follows how the phone is held, and how far it is open while it moves. */
class FoldWatch(private val act: Activity, private val held: () -> Unit, private val angle: (Float) -> Unit) : SensorEventListener {
    /** Half open, like a small laptop. */
    var standing = false
        private set
    /** The crease, in the window's own coordinates. */
    var crease: Rect? = null
        private set
    private val tracker = try { WindowInfoTrackerCallbackAdapter(WindowInfoTracker.getOrCreate(act)) } catch (_: Throwable) { null }
    private val got = Consumer<WindowLayoutInfo> { info ->
        val f = info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
        val s = f != null && f.state == FoldingFeature.State.HALF_OPENED && f.orientation == FoldingFeature.Orientation.HORIZONTAL
        val c = f?.bounds
        if (s != standing || c != crease) { standing = s; crease = c; held() }
    }
    private val sm = act.getSystemService(SensorManager::class.java)
    private val hinge = sm.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE)

    fun start() {
        tracker?.addWindowLayoutInfoListener(act, act.mainExecutor, got)
        hinge?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    fun stop() {
        tracker?.removeWindowLayoutInfoListener(got)
        sm.unregisterListener(this)
    }

    override fun onSensorChanged(e: SensorEvent) = angle(e.values[0])
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
}

/** Two apps side by side. Android has no direct way for a launcher to ask for that, so a page of our own goes first and makes room. */
object Pairs {
    /** Android can't open apps of the work profile this way. */
    fun fits(e: AppEntry) = !e.work

    fun open(act: Activity, a: AppEntry, b: AppEntry) {
        val s = Store.get(act)
        s.pairs = listOf(a.key to b.key) + s.pairs.filter { it != a.key to b.key }
        for (e in listOf(a, b)) { s.bumpLaunch(e.key); Badges.opened(act.applicationContext, e.pkg, e.serial) }
        act.startActivity(Intent(act, PairActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra("a", a.component).putExtra("b", b.component))
    }

    /** Both icons in one picture, the second a little in front of the first. */
    fun icon(ctx: Context, a: Drawable?, b: Drawable?): Drawable {
        val n = 168
        val bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val s = (n * 0.62f).toInt()
        fun put(d: Drawable?, x: Int, y: Int) { d ?: return; val old = Rect(d.bounds); d.setBounds(x, y, x + s, y + s); d.draw(c); d.bounds = old }
        put(a, 0, 0)
        val cut = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR) }
        val g = n * 0.035f; val o = (n - s).toFloat()
        c.drawRoundRect(o - g, o - g, n + g, n + g, s * 0.36f, s * 0.36f, cut)
        put(b, n - s, n - s)
        return BitmapDrawable(ctx.resources, bmp)
    }
}

/** Empty, and only there for a moment: the second app opens beside it, then the first one takes its place. */
class PairActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private var done = false

    @Suppress("DEPRECATION")
    private fun app(k: String): ComponentName? = intent.getParcelableExtra(k)
    private fun main(c: ComponentName) = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(c)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setContentView(View(this).apply { setBackgroundColor(0xFF0D1119.toInt()) })
        if (b != null) { finish(); return }
        ui.postDelayed({ second() }, 60)
    }

    private fun second() {
        val c = app("b") ?: return finish()
        try { startActivity(main(c).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)) } catch (_: Exception) { return finish() }
        // Without room for two, the first app still opens.
        ui.postDelayed({ first() }, 1500)
    }

    override fun onMultiWindowModeChanged(on: Boolean, c: Configuration) {
        super.onMultiWindowModeChanged(on, c)
        android.util.Log.i("AiLauncher", "pair: split $on")
        if (on) ui.postDelayed({ first() }, 350)
    }

    private fun first() {
        if (done || isFinishing) return
        done = true
        app("a")?.let { try { startActivity(main(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle()) } catch (_: Exception) {} }
        ui.postDelayed({ finishAndRemoveTask() }, 700)
    }

    override fun onDestroy() { super.onDestroy(); ui.removeCallbacksAndMessages(null) }
}

/**
 * The unfolded home screen in a task of its own, which the phone takes for an ordinary app and so leaves its dock on.
 * The real home screen stays under it, empty, and brings it back whenever it is asked for.
 */
class DeskActivity : HomeActivity()

/**
 * After a swipe home Honor's dock takes it that Honor's own home screen is in front, and stays invisible, in apps too,
 * until that screen goes away again. So this brings it to the front and covers it with [DeskActivity] before it is seen.
 * With [BACK] it covers it with the real home screen instead, see [Fold.stale].
 * It has no window. Android lets an app that has just opened a screen open another, which the home screen can't by then.
 */
class WakeActivity : Activity() {
    companion object { const val BACK = "back" }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        val desk = Intent(this, DeskActivity::class.java).putExtras(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        try { startActivity(Fold.honorHome(this)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION), Fold.still(this)) } catch (_: Exception) {}
        // Any later than the next turn of the loop, and Honor's screen flashes up.
        android.os.Handler(mainLooper).post { if (!intent.getBooleanExtra(BACK, false) || !HomeActivity.toFront(this)) startActivity(desk, Fold.still(this)); finish() }
    }
}

/** The left page of an unfolded phone, under the clock: what is playing, the next hours, where you left off and pairs of apps. */
class Board(private val act: HomeActivity) : ScrollView(act) {
    /** What was shown last, so that a new board starts out filled in. */
    companion object { private var last: List<AppEntry> = emptyList() }

    private val store = act.store
    private var look = Look(false)
    private val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val media = card()
    private val hours = card()
    private val recent = card()
    private val pairs = card()
    private var recents = last

    init {
        isVerticalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; isFillViewport = false
        isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(act.dpi(16))
        addView(col, LayoutParams(-1, -2))
        for ((k, c) in listOf("media" to media, "hours" to hours, "recent" to recent, "pairs" to pairs)) {
            col.addView(c, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = act.dpi(8) })
            c.setOnLongClickListener { act.panelMenu(k, c); true }
        }
    }

    /** Where there is nothing to scroll or to hold, a touch belongs to the home screen under it. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN && (col.height <= height || e.y + scrollY > col.bottom)) return false
        return super.onTouchEvent(e)
    }

    private fun card() = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(act.dpi(14), act.dpi(9), act.dpi(14), act.dpi(9)); visibility = GONE }
    private fun on(k: String) = k in store.foldCards

    fun applyLook(l: Look) {
        look = l
        for (c in listOf(media, hours, recent, pairs)) c.background = GlassDrawable(l, act.dp(22f))
        showAll()
    }

    fun showAll() { showHours(Weather.from(store.weatherJson)); showRecent(recents); showPairs(); showMedia() }

    private fun label(s: String) = text(act, s, 12f, look.sub, true).apply { softShadow(look); setPadding(0, 0, 0, act.dpi(6)) }

    // ---- weather

    fun showHours(w: Weather?) {
        val now = System.currentTimeMillis()
        val list = if (on("hours")) w?.ahead(now)?.take(6) ?: emptyList() else emptyList()
        hours.visibility = if (list.size < 3) GONE else VISIBLE
        hours.removeAllViews()
        if (list.size < 3) return
        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        val f = java.text.SimpleDateFormat(if (android.text.format.DateFormat.is24HourFormat(act)) "HH" else "h a", java.util.Locale.getDefault())
        for (h in list) row.addView(LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            fun add(v: TextView) = addView(v.apply { gravity = Gravity.CENTER })
            add(text(act, f.format(java.util.Date(h.at)).lowercase(), 11.5f, look.sub).apply { softShadow(look) })
            add(text(act, h.emoji, 19f, look.text).apply { setPadding(0, act.dpi(5), 0, act.dpi(4)) })
            add(text(act, "${h.temp.roundToInt()}°", 15f, look.text).apply { typeface = Fonts.dot(act); softShadow(look) })
            // A small chance of rain isn't worth a line.
            if (list.any { it.rain >= 20 }) add(text(act, if (h.rain >= 20) "${h.rain}%" else " ", 11f, if (look.light) 0xFF1E62B8.toInt() else ACCENT).apply { setPadding(0, act.dpi(3), 0, 0); softShadow(look) })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        hours.addView(row)
        hours.contentDescription = "Weather for the next hours"
        hours.setOnClickListener { act.openForecast() }
    }

    // ---- where you left off

    fun showRecent(list: List<AppEntry>) {
        recents = list; last = list
        val on = on("recent") && list.size >= 2
        recent.visibility = if (on) VISIBLE else GONE
        recent.removeAllViews()
        if (!on) return
        recent.addView(label("Pick up where you left off"))
        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        for (e in list.take(5)) row.addView(cell(IconCache.forApp(act, e, act.pal, store.themed), e.label).apply {
            setOnClickListener { act.onDrawerApp(e, this, Rect(0, 0, width, height)) }
            setOnLongClickListener { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); act.boardMenu(e, this); true }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        repeat(5 - list.take(5).size) { row.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f)) }
        recent.addView(row)
    }

    private fun cell(d: Drawable?, name: String) = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        contentDescription = name
        addView(ImageView(act).apply { setImageDrawable(d) }, LinearLayout.LayoutParams(act.dpi(39), act.dpi(39)))
        addView(text(act, name, 11f, look.text).apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(act.dpi(2), act.dpi(5), act.dpi(2), 0); softShadow(look) }, LinearLayout.LayoutParams(-1, -2))
        setOnTouchListener { v, e -> if (e.actionMasked == 0) v.pressShrink(true) else if (e.actionMasked != 2) v.pressShrink(false); false }
        isClickable = true
    }

    // ---- two apps side by side

    fun showPairs() {
        pairs.visibility = if (on("pairs")) VISIBLE else GONE
        pairs.removeAllViews()
        if (!on("pairs")) return
        val list = store.pairs.mapNotNull { (a, b) -> val x = AppRepo.findByKey(a); val y = AppRepo.findByKey(b); if (x == null || y == null) null else x to y }.take(4)
        pairs.addView(label("Side by side"))
        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        for ((a, b) in list) row.addView(cell(act.pairIcon(a, b), "${a.label} + ${b.label}").apply {
            setOnClickListener { Pairs.open(act, a, b) }
            setOnLongClickListener { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); act.pairMenu(a, b, AppRepo.rectOf(this)); true }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val plus = android.graphics.drawable.LayerDrawable(arrayOf(rect(withAlpha(look.text, 0x22), act.dp(14f)), android.graphics.drawable.InsetDrawable(Glyph("plus", look.text), 0.28f)))
        row.addView(cell(plus, "New pair").apply { setOnClickListener { act.newPair() }; setOnLongClickListener { act.panelMenu("pairs", pairs); true } }, LinearLayout.LayoutParams(0, -2, 1f))
        repeat(4 - list.size) { row.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f)) }
        pairs.addView(row)
    }

    // ---- what is playing

    private val msm = act.getSystemService(MediaSessionManager::class.java)
    private var player: MediaController? = null
    private var listening = false
    private val heard = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(s: PlaybackState?) = showMedia()
        override fun onMetadataChanged(m: MediaMetadata?) = showMedia()
        override fun onSessionDestroyed() { take(null); showMedia() }
    }
    private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { pick(it) }

    private fun take(c: MediaController?) { player?.unregisterCallback(heard); player = c; c?.registerCallback(heard) }

    private fun pick(list: List<MediaController>?) {
        val c = list?.firstOrNull { it.playbackState?.isActive == true } ?: list?.firstOrNull { it.metadata != null }
        if (c?.sessionToken != player?.sessionToken) take(c)
        showMedia()
    }

    /** Needs the notification access that the dots use. Without it there is no card. Nothing about it is kept. */
    fun listen(on: Boolean) {
        if (on == listening) return
        val me = ComponentName(act, BadgeService::class.java)
        try {
            if (on) { msm.addOnActiveSessionsChangedListener(sessions, me); pick(msm.getActiveSessions(me)) }
            else { msm.removeOnActiveSessionsChangedListener(sessions); take(null) }
            listening = on
        } catch (_: SecurityException) { listening = false }
    }

    private fun showMedia() {
        val m = player?.metadata
        val title = m?.description?.title?.toString()
        val show = on("media") && !title.isNullOrBlank()
        media.visibility = if (show) VISIBLE else GONE
        media.removeAllViews()
        if (!show) return
        val c = player ?: return
        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val art = m!!.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: m.getBitmap(MediaMetadata.METADATA_KEY_ART) ?: m.description.iconBitmap
        row.addView(ImageView(act).apply {
            if (art != null) setImageBitmap(art) else { setImageDrawable(Glyph("music", look.text)); setPadding(act.dpi(12), act.dpi(12), act.dpi(12), act.dpi(12)) }
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rect(withAlpha(look.text, 0x22), act.dp(12f)); clipToOutline = true
        }, LinearLayout.LayoutParams(act.dpi(48), act.dpi(48)).apply { marginEnd = act.dpi(12) })
        val words = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        fun line(s: String, sp: Float, color: Int, bold: Boolean) = words.addView(text(act, s, sp, color, bold).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; softShadow(look); setPadding(0, 0, 0, act.dpi(3)) })
        line(title!!, 14.5f, look.text, true)
        m.description.subtitle?.toString()?.takeIf { it.isNotBlank() }?.let { line(it, 12.5f, look.sub, false) }
        row.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        fun button(glyph: String, name: String, turned: Boolean = false, go: () -> Unit) = row.addView(FrameLayout(act).apply {
            addView(ImageView(act).apply { setImageDrawable(Glyph(glyph, look.text)); if (turned) rotation = 180f }, FrameLayout.LayoutParams(act.dpi(26), act.dpi(26), Gravity.CENTER))
            contentDescription = name; background = ripple(look.press, null, rect(-1, act.dp(21f))); setOnClickListener { go() }; setOnLongClickListener { act.panelMenu("media", media); true }
        }, LinearLayout.LayoutParams(act.dpi(42), act.dpi(42)))
        val playing = c.playbackState?.state == PlaybackState.STATE_PLAYING
        button("next", "Previous", true) { c.transportControls.skipToPrevious() }
        if (playing) button("pause", "Pause") { c.transportControls.pause() } else button("play", "Play") { c.transportControls.play() }
        button("next", "Next") { c.transportControls.skipToNext() }
        media.addView(row)
        media.setOnClickListener { try { c.sessionActivity?.send(ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle()) } catch (_: Exception) {} }
    }
}
