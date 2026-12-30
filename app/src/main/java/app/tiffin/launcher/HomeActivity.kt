package app.tiffin.launcher

import android.Manifest
import android.app.Activity
import android.app.WallpaperManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.AlarmClock
import android.provider.Settings
import android.speech.RecognizerIntent
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.RelativeSizeSpan
import android.text.style.TypefaceSpan
import android.util.Log
import android.util.SizeF
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Widget host view that reports its own long-press, even when the widget's content is clickable. */
class WidgetHostView(ctx: Context) : AppWidgetHostView(ctx) {
    var onLong: (() -> Unit)? = null
    private var fired = false
    private var dx = 0f
    private var dy = 0f
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val lp = Runnable { fired = true; onLong?.invoke() }
    var lastW = -1
    var lastH = -1

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { fired = false; dx = ev.x; dy = ev.y; postDelayed(lp, ViewConfiguration.getLongPressTimeout().toLong()) }
            MotionEvent.ACTION_MOVE -> if (abs(ev.x - dx) > slop || abs(ev.y - dy) > slop) removeCallbacks(lp)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(lp)
        }
        return fired || super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean = if (fired) true else super.onTouchEvent(ev)
}

class LauncherWidgetHost(ctx: Context) : AppWidgetHost(ctx, 1024) {
    override fun onCreateView(context: Context, appWidgetId: Int, appWidget: AppWidgetProviderInfo?): AppWidgetHostView =
        WidgetHostView(context)
}

/** A row that shrinks a little while it is pressed. */
class ShrinkRow(ctx: Context) : LinearLayout(ctx) {
    override fun setPressed(pressed: Boolean) {
        val was = isPressed
        super.setPressed(pressed)
        if (was != pressed) pressShrink(pressed)
    }
}

class ShrinkFrame(ctx: Context) : FrameLayout(ctx) {
    override fun setPressed(pressed: Boolean) {
        val was = isPressed
        super.setPressed(pressed)
        if (was != pressed) pressShrink(pressed)
    }
}

open class HomeActivity : Activity(), HomeRoot.Listener, ShelfDrawer.Host {
    companion object {
        const val REQ_BIND = 11
        const val REQ_CONFIG = 12
        const val REQ_PERM = 13
        const val REQ_WALL = 14
        const val REQ_CONTACTS = 15
        const val REQ_SPEAK = 16
        const val REQ_AGAIN = 17
        const val REQ_PHOTO = 18
        const val REQ_ATTACH = 19
        const val REQ_SHOT = 20
        /** Another page asked for the wallpaper studio, which only the home screen can show. */
        var wantsStudio = false
        fun refreshWallpaper() { active?.wallpaperBack() }
        /** What to say once the home screen has been drawn again in new colours, and how to take it back. */
        private var afterwards: Pair<String, (() -> Unit)?>? = null
        private var redrawn = 0L
        const val GSA = "com.google.android.googlequicksearchbox"
        const val LENS = "com.google.ar.lens"
        const val CHROME = "com.android.chrome"
        const val TAG = "AiLauncher"
        private const val AIR_RETRY = 3 * 60_000L
        private const val TO_HOME = "toHome"
        /** A question from another page of AI Launcher. It never comes with an intent, so no other app can ask in the user's name. */
        private var question: String? = null
        fun ask(c: Context, q: String): Intent { question = q; return Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(c.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        /** The copy of the home screen that receives widget updates and dots. There are two with [DeskActivity]. */
        private var active: HomeActivity? = null
        /** What the two copies share, so that nothing moves when one takes over from the other. */
        private var deskBottom = 0
        private var deskPage = 0
        /** Lets the screen settle after it was unfolded or turned. */
        private const val SETTLE = 450L
        /** When the phone was last folded or unfolded. Honor's launcher needs longer than this one to take that in. */
        private var folded = 0L
        private const val HONOR_SETTLE = 1000L

        /** The task that the phone opened as its home screen. */
        private var homeTask = -1
        private fun task(ctx: Context, id: Int) = ctx.getSystemService(android.app.ActivityManager::class.java).appTasks.find { try { it.taskInfo.taskId == id } catch (_: Exception) { false } }

        /**
         * Brings the real home screen to the front. Only the phone itself can start it as one: when the app does, Android makes
         * an ordinary copy, which then stays among the recent apps.
         */
        fun toFront(ctx: Context): Boolean {
            if (homeTask < 0) return false
            return try { val t = task(ctx, homeTask) ?: return false; t.moveToFront(); true } catch (_: Exception) { false }
        }
    }

    lateinit var store: Store
    lateinit var pal: Pal
    private lateinit var look: Look
    private lateinit var root: HomeRoot
    private lateinit var content: LinearLayout
    private lateinit var pager: HomePager
    private lateinit var first: LinearLayout
    private lateinit var dots: PageDots
    private val bentos = ArrayList<BentoView>()
    /** The grid of the page the user is on. */
    private val bento get() = bentos[shownPages().first()]
    /** Unfolded, with two pages next to each other: the board and the first page, then the other pages. */
    private var wide = false
    /** Half open on a table: the clock is on the upper half. */
    private var stand = false
    private var shownFold = ""
    private lateinit var head: LinearLayout
    private lateinit var left: LinearLayout
    private lateinit var board: Board
    private lateinit var bottomRow: LinearLayout
    private lateinit var fold: FoldWatch
    private var opening: android.animation.ValueAnimator? = null
    private var pagesView: PagesView? = null
    private var studio: Studio? = null
    private var stageBack: View? = null
    private var stageWall: ImageView? = null
    /** The colours of the wallpaper being made, while the studio is open. */
    private var trial: android.app.WallpaperColors? = null
    private var trialLight: Boolean? = null
    private var haze = 0f
    private var shownTone: Int? = null
    private var shownChip: Pair<Int?, Int?>? = null
    private val wallColours = WallpaperManager.OnColorsChangedListener { _, which -> if (which and WallpaperManager.FLAG_SYSTEM != 0 && studio == null && resumed) freshColours() }
    private lateinit var dock: LinearLayout
    private lateinit var drawer: ShelfDrawer
    private lateinit var overlay: FrameLayout
    private lateinit var greeting: TextView
    private lateinit var dateText: TextView
    private lateinit var clock: TextView
    private lateinit var feed: GoogleFeed
    private lateinit var weatherLine: TextView
    private lateinit var notes: NoteBox
    private var notesKey: String? = null
    private var shownAir: Notice? = null
    private var airTried = -AIR_RETRY
    private lateinit var dayBar: DayBar
    private lateinit var dayPct: TextView
    private lateinit var ratesLine: TextView
    private lateinit var searchPill: SearchPill
    private var shownSearch = ""
    private lateinit var curtain: FeedCurtain
    private lateinit var news: NewsPanel
    private lateinit var ai: AiPanel
    private lateinit var centre: CentreTile
    private lateinit var awm: AppWidgetManager
    private lateinit var host: LauncherWidgetHost

    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val widgetViews = HashMap<Int, WidgetHostView>()
    private val stacks = HashMap<Long, StackView>()
    /** The stack, or what becomes one, that the next widget goes into. */
    private var pendingStack = -1L
    private val tiles = HashMap<Long, TileView>()
    private val cards = HashMap<Long, CardView>()
    private var shownLoads = 0
    private var shownIcons = 0
    private var builtVersion = -1
    private var bentoBuilt = false
    private var sysTop = 0
    private var sysBottom = 0
    private var lightWallpaper = false
    private var wasNight = false
    private var menuCard: View? = null
    private var menuScrim: View? = null
    private var pendingId = -1
    private var pendingProvider: AppWidgetProviderInfo? = null
    private var pendingSx = 2
    private var pendingSy = 1
    private var resumed = false
    private var keepDrawer = false
    private var hadUsageAccess = false
    private var shownThemed = false
    private var shownCurrencies: List<String> = emptyList()
    private var shownSensitive = false
    @Volatile private var weatherBusy = false
    /** The weather line is asking for a city, so it needs replacing as soon as there is one. */
    private var askedForPlace = false
    @Volatile private var ratesBusy = false
    private val touched = LinkedHashSet<Pair<String, UserHandle>>()

    private val isNight get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    /** The next refresh: at most 20 seconds away, and never later than the start of the next minute. */
    private fun untilTick() = minOf(20_000L, 60_020L - System.currentTimeMillis() % 60_000L)

    private val tick = object : Runnable {
        override fun run() {
            updateTime()
            refreshUsageText()
            drawer.tick()
            cards.values.forEach { it.tick() }
            if (airDue(Weather.from(store.weatherJson))) refreshWeather(false)
            ui.postDelayed(this, untilTick())
        }
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        wasRoomy = Fold.roomy(resources.configuration)
        if (!desk && intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_HOME) && !intent.hasExtra(TO_HOME)) homeTask = taskId
        window.setDecorFitsSystemWindows(false)
        if (App.locked(this)) { early = true; setContentView(View(this)); App.whenUnlocked(this) { if (!isDestroyed) recreate() }; return }
        store = Store.get(this)
        pal = Pal(this)
        wasNight = isNight
        awm = AppWidgetManager.getInstance(this)
        host = LauncherWidgetHost(this)
        val quick = !AppRepo.complete && store.layoutGen >= 2 && store.migrated >= 1
        val late = quick || AppRepo.complete
        if (quick) AppRepo.loadFirst(this, homeApps()) else if (!late) AppRepo.load(this)
        if (store.layoutGen < 2) Seed.run(store) { id -> try { host.deleteAppWidgetId(id) } catch (_: Exception) {} }
        Seed.migrate(store)
        History.sweep(store, host)
        feed = GoogleFeed(this)
        computeWallpaperColors()
        chipColours()
        buildStatic()
        setContentView(root)
        root.requestApplyInsets()
        onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { handleBack() }
        if (AppRepo.apps.isNotEmpty()) dropUninstalled()
        Rank.trimPins(store)
        Rank.fillCounts(this, store)
        shownThemed = store.themed
        shownCurrencies = store.currencies + store.baseCurrency
        shownSensitive = store.aqiSensitive
        reshape(resources.configuration, false)
        populate(false)
        applyLook()
        updateTime()
        renderRates()
        showCachedWeather()
        if (Flavor.ASK_ON_START) askLocationOnce()
        hadUsageAccess = Rank.hasUsageAccess(this)
        AppRepo.launcherApps(this).registerCallback(packages, ui)
        registerReceiver(profiles, android.content.IntentFilter().apply {
            addAction(Intent.ACTION_MANAGED_PROFILE_AVAILABLE); addAction(Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE)
            addAction(Intent.ACTION_MANAGED_PROFILE_ADDED); addAction(Intent.ACTION_MANAGED_PROFILE_REMOVED); addAction(Intent.ACTION_MANAGED_PROFILE_UNLOCKED)
        }, RECEIVER_EXPORTED)
        registerReceiver(recents, android.content.IntentFilter(Intent.ACTION_CLOSE_SYSTEM_DIALOGS), RECEIVER_EXPORTED)
        takeOver()
        try { WallpaperManager.getInstance(this).addOnColorsChangedListener(wallColours, ui) } catch (_: Exception) {}
        afterwards?.let { (s, back) -> afterwards = null; root.post { say(s, back) } }
        if (late) worker.execute {
            AppRepo.load(applicationContext)
            ui.post { if (!isDestroyed) { if (dropUninstalled()) populate(false); drawer.refresh(); refreshBoard(); if (ai.isOpen) ai.showExtras() } }
        } else drawer.refresh()
    }

    /** The apps the home screen, the dock and the centre tile need. */
    private fun homeApps(): Set<Pair<String, Long>> {
        val out = HashSet<Pair<String, Long>>()
        for (i in store.items) i.pkg?.let { out.add(it to i.user) }
        for (i in store.items) if (i.type == "folder") for (k in Folders.keys(i)) out.add(k.substringBefore('/') to (k.substringAfterLast('@').toLongOrNull() ?: 0L))
        CentreTile.app(store)?.let { k ->
            out.add(k.substringBefore('/') to (k.substringAfterLast('@').toLongOrNull() ?: 0L))
        }
        return out
    }

    /**
     * Android reports every package that changes, including helpers with no icon that update in the background.
     * Each report is checked off the main thread, and only the tiles of apps that really look different are touched.
     */
    private val packages = object : LauncherApps.Callback() {
        override fun onPackageRemoved(p: String, u: UserHandle) = packageTouched(p, u)
        override fun onPackageAdded(p: String, u: UserHandle) = packageTouched(p, u)
        override fun onPackageChanged(p: String, u: UserHandle) = packageTouched(p, u)
        override fun onPackagesAvailable(p: Array<out String>?, u: UserHandle?, r: Boolean) { if (u != null) p?.forEach { packageTouched(it, u) } }
        override fun onPackagesUnavailable(p: Array<out String>?, u: UserHandle?, r: Boolean) { if (u != null) p?.forEach { packageTouched(it, u) } }
    }

    /** Work was paused, woken, set up or removed. */
    private val profiles = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            worker.execute {
                AppRepo.load(applicationContext)
                ui.post { if (!isDestroyed) { populate(false); drawer.workChanged() } }
            }
        }
    }

    private val flushPackages = Runnable {
        val list = touched.toList()
        touched.clear()
        Hold.check(this)
        SleepService.instance?.listen()
        refreshLens()
        val themed = store.themed
        val palette = pal
        worker.execute {
            val pkgs = HashSet<String>()
            if (list.map { it.first }.distinct().any { Icons.touched(it) }) { IconCache.clear(); ui.post { if (!isDestroyed) { for (s in 0 until Store.DOCK) dock.getChildAt(s).tag = null; populate(false); drawer.appsChanged() } } }
            for ((p, u) in list) {
                val keys = AppRepo.refreshPackage(applicationContext, p, u, palette, themed)
                Log.i(TAG, "package $p: ${if (keys == null) "nothing to redraw" else "${keys.size} icon(s) changed"}")
                if (keys != null) pkgs.add(p)
            }
            if (pkgs.isNotEmpty()) ui.post { if (!isDestroyed) appsChanged(pkgs) }
        }
    }

    private fun packageTouched(p: String, u: UserHandle) {
        touched.add(p to u)
        ui.removeCallbacks(flushPackages)
        ui.postDelayed(flushPackages, 500)
    }

    private fun appsChanged(pkgs: Set<String>) {
        dropUninstalled()
        val here = store.items.any { it.pkg in pkgs || it.type == "folder" }
        if (here || store.version != builtVersion) {
            refreshIcons(pkgs)
            populate(resumed && drawer.visibility != View.VISIBLE)
        }
        drawer.appsChanged()
    }

    /**
     * The phone has restarted and nobody has unlocked it yet, so nothing that was saved can be read. Being there already matters:
     * a phone that finds no home app at this point goes on using its own, and its recent apps button then stops working.
     */
    private var early = false

    override fun onStart() {
        super.onStart()
        if (early) return
        takeOver()
        try { host.startListening() } catch (_: Exception) {}
        fold.start()
    }

    private fun takeOver() {
        active = this
        Badges.onChange = { ui.post { if (!isDestroyed) showBadges() } }
    }

    /**
     * The phone's own recent apps screen slides in over this one, which would show through its cards until the end.
     * So everything but the wallpaper leaves as soon as the phone says that recent apps are on their way.
     */
    private val recents = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.getStringExtra("reason") != "recentapps" || wasStopped) return
            root.animate().cancel()
            root.animate().alpha(0f).setDuration(90).start()
            ui.removeCallbacks(stayed)
            ui.postDelayed(stayed, 700)
        }
    }
    /** Recent apps never came, so this screen is still the one in front. */
    private val stayed = Runnable { if (resumed) comeBack(true) }

    private fun comeBack(softly: Boolean) {
        ui.removeCallbacks(stayed)
        if (root.alpha == 1f) return
        root.animate().cancel()
        if (softly) root.animate().alpha(1f).setDuration(160).start() else root.alpha = 1f
    }

    private val desk get() = this is DeskActivity
    private fun wantsDesk() = store.foldDock && Fold.hidesDock(this) && Fold.roomy(resources.configuration)
    private fun yields() = !desk && wantsDesk()
    /** Home was pressed, as opposed to coming back some other way. */
    private var asked = false
    private var stoppedAt = 0L

    private val handLater = Runnable { if (resumed && gesturesEnabled()) handOver() }

    /** Hands over between the real home screen and [DeskActivity]. True when the other one takes it from here. */
    private fun handOver(): Boolean {
        if (if (desk) wantsDesk() else !yields()) return false
        val i = if (desk) Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setClass(this, HomeActivity::class.java)
            else Intent(this, DeskActivity::class.java).putExtra(TO_HOME, asked)
        asked = false
        if (desk && toFront(this)) return true
        if (desk) i.putExtra(TO_HOME, true)
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        // Back to 0 once the other copy is in front. After two misses in a row Honor's screen is left alone.
        if (!desk) { if (store.dockMisses < 2) { store.dockMisses++; store.honorSaw = Fold.screen(this); i.setClass(this, WakeActivity::class.java) } else store.dockMisses = 3 }
        startActivity(i, Fold.still(this))
        return true
    }

    /** Copies of the home screen in a task of their own, from the app's icon for one, are a card of their own among the recent apps. */
    private fun dropCopies() {
        try {
            for (t in getSystemService(android.app.ActivityManager::class.java).appTasks) {
                val i = t.taskInfo
                if (i.taskId != homeTask && i.baseIntent.component?.className == HomeActivity::class.java.name) t.finishAndRemoveTask()
            }
        } catch (_: Exception) {}
    }

    private var measured = 0L
    private var wasRoomy = false
    private val measure = Runnable {
        if (!resumed || desk || yields() || taskId != homeTask || !gesturesEnabled() || root.dragging || !Fold.stale(this, store)) return@Runnable
        store.honorSaw = Fold.screen(this); store.honorMisses++
        measured = android.os.SystemClock.uptimeMillis()
        startActivity(Intent(this, WakeActivity::class.java).putExtra(WakeActivity.BACK, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION), Fold.still(this))
    }

    /** Honor's launcher gets to measure the screen for the recent apps, behind this one. */
    private fun measureLater() {
        ui.removeCallbacks(measure)
        if (!desk) ui.postDelayed(measure, maxOf(0L, folded + HONOR_SETTLE - android.os.SystemClock.uptimeMillis()))
    }

    /** A watch has something new, so its card is drawn again. While nobody sees it, coming back does that. */
    private val eye: () -> Unit = { if (resumed) cards.values.forEach { if (it.spec.kind == CardKind.WATCH) it.tick() } }

    override fun onDestroy() {
        super.onDestroy()
        if (early) return
        Watches.ears.remove(eye)
        try { AppRepo.launcherApps(this).unregisterCallback(packages) } catch (_: Exception) {}
        try { unregisterReceiver(profiles) } catch (_: Exception) {}
        try { unregisterReceiver(recents) } catch (_: Exception) {}
        try { WallpaperManager.getInstance(this).removeOnColorsChangedListener(wallColours) } catch (_: Exception) {}
        studio?.close(); studio = null; ai.leave()
        if (active === this) { active = null; Badges.onChange = null }
        ui.removeCallbacksAndMessages(null)
        worker.shutdown()
    }

    override fun onStop() {
        super.onStop()
        if (early) return
        Hold.left(this)
        comeBack(false)
        if (active === this) try { host.stopListening() } catch (_: Exception) {}
        fold.stop()
        board.listen(false)
        root.cancelDrag()
        // coming back from Drawer settings lands in the drawer again; from an app, on the home screen
        if (drawer.isOpen && !keepDrawer) drawer.close(false)
        dismissMenu(); closeFolder()
        History.sweep(store, host, pendingId)
        Sync.flush()
        wasStopped = true
        stoppedAt = android.os.SystemClock.uptimeMillis()
    }

    /** Tells pressing Home on the home screen from coming back out of an app. A fresh start counts as coming back. */
    private var wasStopped = true

    override fun onResume() {
        super.onResume()
        if (early) return
        if (desk && handOver()) return
        if (desk && store.dockMisses < 3) store.dockMisses = 0
        if (yields()) {
            pager.goTo(deskPage, false)
            root.requestApplyInsets()
            ui.removeCallbacks(handLater)
            // At once, while the app is still on its way out, which hides the switch. A little later and Honor's own screen flashes up.
            ui.post(handLater)
        }
        if (taskId == homeTask) ui.post { dropCopies() }
        if (measured > 0 && android.os.SystemClock.uptimeMillis() - measured < 2000) store.honorMisses = 0
        measured = 0
        measureLater()
        val away = wasStopped
        wasStopped = false
        resumed = true
        comeBack(true)
        keepDrawer = false
        assistantName = null
        // Back from Discover: the page it opened on slides away again.
        if (curtain.isOpen) root.post { curtain.settle(false, 0f) }
        App.onReset = { ui.post { if (resumed) rebuildForChange() } }
        freshColours()
        applyBars()
        applySettings()
        followNight()
        if (question != null && !yields()) root.post { question?.let { question = null; askAi(it) } }
        if (wantsStudio && !yields()) { wantsStudio = false; root.post { openStudio() } }
        // New sizes are applied only now, before the first frame, as the user comes back to the home screen.
        // Usage access is checked on every return home; the moment it is on, today's screen time is read and tiles re-rank.
        Rank.invalidate()
        val access = Rank.hasUsageAccess(this)
        Rank.morningReset(store)
        val justGranted = access && !store.rankedWithAccess
        if (justGranted || System.currentTimeMillis() - store.rankTs >= Rank.HOUR) {
            Rank.rerank(this, store)
            store.rankedWithAccess = access
        } else if (!access && store.rankedWithAccess) store.rankedWithAccess = false
        hadUsageAccess = access
        if (Icons.version != shownIcons) {
            shownIcons = Icons.version
            for (s in 0 until Store.DOCK) dock.getChildAt(s).tag = null
            for (i in store.homeItems()) if (i.type != "folder") tiles[i.id]?.icon = iconFor(i)
            populate(false)
        } else if (store.version != builtVersion) populate(false) else refreshUsageText()
        placeNew()
        turnStacks(away)
        History.fresh?.let { History.fresh = null; undoSnack(it) }
        cards.values.forEach { it.tick() }
        updateTime()
        ui.removeCallbacks(tick)
        ui.postDelayed(tick, untilTick())
        worker.execute { Badges.catchUp(applicationContext) }
        refreshRates(false)
        refreshWeather(false)
        drawer.syncSettings()
        drawer.refresh()
        refreshBoard()
        if (Flavor.ASK_ON_START) ui.post { askUsageOnce() }
        Flavor.resumed(this)
        Updates.onNews = { tellLater() }
        Updates.weekly(this)
        tellLater()
    }

    /** A new version is only mentioned once the home screen is at rest and nothing else is on it. Otherwise it waits for the next time. */
    private val tell = Runnable {
        if (!resumed || isDestroyed || yields() || studio != null || drawer.isOpen || menuCard != null || curtain.isOpen || snack?.parent != null) return@Runnable
        // Above the search bar when that is down there, not on top of it.
        val low = IntArray(2).also { searchPill.getLocationInWindow(it) }[1] > root.height / 2
        val over = if (searchPill.isShown && low) searchPill else null
        Hold.news(this)?.let { (what, button, go) -> snack(what, button, over, 10_000, go); return@Runnable }
        if (Recents.news(this, store)) {
            Recents.told(store)
            snack("Recent apps look empty?", "Fix", over, 10_000) { Recents.explain(this) }
            return@Runnable
        }
        val (what, button) = Updates.news(this) ?: return@Runnable
        Updates.told(this)
        snack(what, button, over, 10_000) { startActivity(Intent(this, UpdateActivity::class.java)) }
    }
    private fun tellLater() { ui.removeCallbacks(tell); ui.postDelayed(tell, 1200) }

    /** Picks up what was changed in Launcher settings, touching only what depends on it. */
    private var shownSolid: Boolean? = null
    private fun applySettings() {
        // Every piece of glass is made for the one or the other.
        val solid = shownSolid
        shownSolid = store.plainGlass
        if (solid != null && solid != store.plainGlass) { root.post { recreate() }; return }
        if (store.tone.isEmpty() != (shownTone == null)) freshColours()
        Rank.trimPins(store)
        Rank.fillCounts(this, store)
        if (store.themed != shownThemed) {
            shownThemed = store.themed
            IconCache.clear()
            refreshIcons(null)
            drawer.iconChanged()
        }
        if (store.currencies + store.baseCurrency != shownCurrencies) {
            shownCurrencies = store.currencies + store.baseCurrency
            renderRates()
        }
        if (store.foldLook() != shownFold) { reshape(resources.configuration, false); board.showAll() }
        if (store.searchLook() != shownSearch) { searchPill.style(store, look); placeSearch() }
        if (store.aqiSensitive != shownSensitive) {
            shownSensitive = store.aqiSensitive
            showCachedWeather()
        }
    }

    override fun onPause() {
        super.onPause()
        if (early) return
        resumed = false
        App.onReset = null
        Updates.onNews = null; ui.removeCallbacks(tell)
        ui.removeCallbacks(tick)
        ui.removeCallbacks(handLater); ui.removeCallbacks(measure)
        if (desk) deskPage = pager.page
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (early) return
        val home = intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_HOME)
        if (home && yields()) asked = true
        if (home || intent.getBooleanExtra(TO_HOME, false)) {
            // The real home screen was in front for a moment, which doesn't count as having been in an app.
            val away = wasStopped && !(desk && android.os.SystemClock.uptimeMillis() - stoppedAt < 1500)
            val plain = !away && menuCard == null && frame == null && folderView == null && !drawer.isOpen && !ai.isOpen && !news.isOpen && pagesView == null && studio == null
            dismissMenu(); closeFolder()
            closePages(); closeStudio()
            if (drawer.isOpen) drawer.close(true)
            if (ai.isOpen) { ai.hideKeyboard(); ai.settle(false, 0f) }
            if (news.isOpen) news.settle(false, 0f)
            if (plain && pager.page != 0) pager.goTo(0, true)
        }
    }

    /** Dark mode and similar changes restyle what is on screen; the activity is never rebuilt for them. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (Fold.roomy(newConfig) != wasRoomy) { wasRoomy = !wasRoomy; folded = android.os.SystemClock.uptimeMillis() }
        if (early) return
        reshape(newConfig, true)
        if (resumed) { if (desk) handOver() else { measureLater(); ui.removeCallbacks(handLater); ui.postDelayed(handLater, SETTLE) } }
        if (isNight == wasNight) return
        wasNight = isNight
        pal = Pal(this)
        followNight()
        if (news.isOpen) news.refresh()
        drawer.setPalette(pal)
        if (store.themed && IconCache.bgOverride == null) {
            IconCache.clear()
            refreshIcons(null)
            drawer.iconChanged()
        }
        applyBars()
    }

    /** Some phones still send Back the old way, and that would close the home screen and start it again. */
    @Deprecated("Deprecated in Java")
    @android.annotation.SuppressLint("GestureBackNavigation", "MissingSuperCall")
    override fun onBackPressed() { if (!early) handleBack() }

    private fun handleBack() {
        if (menuCard != null || frame != null) { if ((menuCard as? GlassMenu)?.back() != true) dismissMenu() }
        else if (folderView != null) closeFolder()
        else if (pagesView != null) closePages()
        else if (studio != null) { if (studio?.back() == false) closeStudio() }
        else if (ai.isOpen) { if (!ai.back()) { ai.hideKeyboard(); ai.settle(false, 0f) } }
        else if (news.isOpen) news.settle(false, 0f)
        else if (drawer.isOpen || pager.page == 0) drawer.back()
        else pager.goTo(0, true)
    }

    private fun rebuildForChange() { if (store.version != builtVersion) populate(true) }

    fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ colours

    private fun computeWallpaperColors() {
        lightWallpaper = try {
            val wc = trial ?: WallpaperManager.getInstance(this).getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
            // Right after a change there may be no colours for a moment. The old ones stay until then.
            val ours = trial == null && Walls.ours(this, store)
            val mine = if (ours && store.tone == "auto") store.wallSeed else null
            if (mine != null || wc != null || store.tone != "auto") { if (Tone.set(mine ?: Tone.want(store, wc)) && trial == null) store.toneSeed = Tone.seed }
            val light = trialLight ?: if (ours) store.wallLight else wc != null && (wc.colorHints and android.app.WallpaperColors.HINT_SUPPORTS_DARK_TEXT) != 0
            if (wc != null || store.glass != Veil.AUTO) haze = Veil.of(store, wc, light)
            light
        } catch (_: Exception) {
            !isNight
        }
    }

    /** Looks at the wallpaper again and takes over what is different. */
    private fun freshColours() {
        if (Walls.setting) return
        computeWallpaperColors()
        if (Tone.seed != shownTone && trial == null) {
            // Every page takes its colours when it is made, so all of them are made again. Never twice in a row.
            val now = android.os.SystemClock.uptimeMillis()
            if (now - redrawn > 3000) { redrawn = now; root.post { recreate() }; return }
        }
        if (look.light != lightWallpaper || look.veil != haze || Tone.seed != shownTone) { applyLook(); applyBars() }
    }

    /** The dark or light version of a wallpaper that has both. */
    private fun followNight() {
        if (studio != null || listOf(store.wall, store.lockWall).none { it.contains("\"pair\":true") }) return
        val night = isNight
        worker.execute { if (Walls.follow(applicationContext, store, night)) ui.post { if (!isDestroyed && resumed) freshColours() } }
    }

    private fun say(s: String, back: (() -> Unit)?) { if (back == null) toast(s) else snack(s, "Undo", tap = back) }

    /** A wallpaper from before has been put back. */
    private fun wallpaperBack() { if (!isDestroyed) { redrawn = 0; shownThemed = !store.themed; freshColours(); applySettings() } }

    // ------------------------------------------------------------------ the wallpaper studio

    fun openStudio() {
        if (studio != null) return
        dismissMenu(true); closeFolder(true); closePages()
        if (drawer.isOpen) drawer.close(false)
        // The page with the clock, which is what has to stay readable.
        if (pager.page != 0) pager.goTo(0, false)
        val back = View(this).apply { setBackgroundColor(0xFF0B0E14.toInt()) }
        val wall = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; visibility = View.INVISIBLE }
        root.addView(back, 0, FrameLayout.LayoutParams(-1, -1)); root.addView(wall, 1, FrameLayout.LayoutParams(-1, -1))
        stageBack = back; stageWall = wall
        back.alpha = 0f; back.animate().alpha(1f).setDuration(220).start()
        // Seen here, not used: a screen reader stays in the studio.
        content.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        content.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        val v = Studio(this, object : Studio.Host {
            override fun stage(at: android.graphics.RectF?) = moveStage(at)
            override fun show(b: android.graphics.Bitmap, colours: android.app.WallpaperColors?, light: Boolean) {
                wall.setImageBitmap(b)
                if (wall.visibility != View.VISIBLE) { wall.visibility = View.VISIBLE; wall.alpha = 0f; wall.animate().alpha(1f).setDuration(220).start() }
                val was = lightWallpaper; val tone = Tone.seed; val held = haze
                trial = colours; trialLight = light; computeWallpaperColors()
                if (was != lightWallpaper || tone != Tone.seed || held != haze) applyLook()
            }
            override fun restyle() { computeWallpaperColors(); val i = store.themed != shownThemed; if (i) { shownThemed = store.themed; IconCache.clear() }; applyLook(); if (i) refreshIcons(null) }
            override fun words(): Pair<Rect, Int> {
                val r = Rect()
                // Where it is on the full screen, however small it is shown now.
                if (head.width > 0) { r.set(0, 0, head.width, head.height); try { content.offsetDescendantRectToMyCoords(head, r) } catch (_: Exception) { r.setEmpty() } }
                return r to look.text
            }
            override fun pickPhoto() {
                val i = Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).setType("image/*")
                try { startActivityForResult(i, REQ_PHOTO) } catch (_: Exception) {
                    try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), REQ_PHOTO) } catch (_: Exception) { toast("Can't open your photos") }
                }
            }
            override fun systemWallpapers() { closeStudio(); openWallpaper() }
            override fun leave() = closeStudio()
            override fun done(what: String, back: (() -> Unit)?) {
                afterwards = what to back
                closeStudio(true)
            }
        })
        studio = v
        overlay.addView(v, FrameLayout.LayoutParams(-1, -1))
        v.setInsets(sysTop, sysBottom, 0)
        v.alpha = 0f; v.animate().alpha(1f).setDuration(220).start()
        applyBars()
    }

    private fun moveStage(at: android.graphics.RectF?) {
        val s = if (at == null) 1f else at.height() / root.height
        val glide = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
        stageWall?.let { w ->
            w.outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, if (at == null) 0f else dp(26f) / s) } }
            w.clipToOutline = true
        }
        for (v in listOfNotNull(content, stageWall)) {
            v.pivotX = 0f; v.pivotY = 0f
            v.animate().cancel()
            v.animate().alpha(1f).scaleX(s).scaleY(s).translationX(at?.left ?: 0f).translationY(at?.top ?: 0f).setDuration(280).setInterpolator(glide).start()
        }
    }

    private fun closeStudio(kept: Boolean = false) {
        val v = studio ?: return
        // Half set, it would forget what belongs to the new wallpaper. It closes by itself in a moment.
        if (v.working && !kept) return
        studio = null; trial = null; trialLight = null
        v.close()
        v.animate().alpha(0f).setDuration(140).withEndAction { overlay.removeView(v) }.start()
        moveStage(null)
        content.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        content.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        val back = stageBack; val wall = stageWall
        stageBack = null; stageWall = null
        // The real wallpaper is behind. If it was just set it looks the same, so nothing jumps.
        for (x in listOfNotNull(back, wall)) x.animate().alpha(0f).setStartDelay(if (kept) 450 else 120).setDuration(200).withEndAction { root.removeView(x) }.start()
        if (!kept) { computeWallpaperColors(); val i = store.themed != shownThemed; if (i) { shownThemed = store.themed; IconCache.clear() }; applyLook(); if (i) refreshIcons(null) }
        else {
            ui.postDelayed({
                if (isDestroyed) return@postDelayed
                // The drawer and the pages beside this one were drawn in the old colours.
                store.toneSeed = Tone.seed; redrawn = android.os.SystemClock.uptimeMillis()
                recreate()
            }, 700)
        }
        applyBars()
        ui.removeCallbacks(handLater); if (!kept) ui.postDelayed(handLater, 400)
    }

    private fun applyBars() {
        // the drawer is dark glass in every theme, so its status bar icons are always light
        val light = if (curtain.isOpen || news.isOpen) !isNight else lightWallpaper && !drawer.isOpen && !ai.isOpen && pagesView == null && studio == null
        val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (light) mask else 0, mask)
    }

    /** Themed icons: light glyph on a dark chip over dark wallpapers so they stay legible. True if the colours changed. */
    private fun chipColours(): Boolean {
        val dark = !lightWallpaper; val seed = Tone.seed
        val bg = if (seed != null) (if (dark) Tone.of(seed, 0.55f, 0.24f) else Tone.of(seed, 0.8f, 0.87f)) else if (dark) 0xFF3A3A44.toInt() else null
        val fg = if (seed != null) (if (dark) Tone.of(seed, 0.9f, 0.88f) else Tone.of(seed, 0.75f, 0.22f)) else if (dark) 0xFFF2F2F7.toInt() else null
        if (IconCache.bgOverride != bg || IconCache.fgOverride != fg) { IconCache.bgOverride = bg; IconCache.fgOverride = fg; IconCache.clear() }
        val new = shownChip != (bg to fg)
        shownChip = bg to fg
        return new
    }

    private fun applyLook() {
        look = Look(lightWallpaper, haze)
        shownTone = Tone.seed
        restyleTaps()
        if (chipColours() && store.themed) {
            refreshIcons(null)
            // In the studio only the home screen is on show.
            if (studio == null) drawer.iconChanged()
        }
        for (t in listOf(greeting, dateText, clock, weatherLine, dayPct, ratesLine)) {
            t.setTextColor(if (t === clock || t === dateText) look.text else look.sub)
            t.softShadow(look)
        }
        dayBar.look = look; dayBar.invalidate()
        searchPill.style(store, look)
        dots.look = look
        board.applyLook(look)
        dock.background = GlassDrawable(look, dp(32f))
        centre.applyLook(look)
        for (t in tiles.values) t.applyLook(look)
        for (c in cards.values) c.applyLook(look)
        for (s in stacks.values) s.look = look
        for (i in store.homeItems()) if (i.type == "folder") tiles[i.id]?.let { dress(i, it) }
        showCachedWeather()
    }

    // ------------------------------------------------------------------ static UI

    private fun sideMargin(l: Int, t: Int, r: Int, b: Int) = LinearLayout.LayoutParams(-1, -2).apply { setMargins(dpi(l), dpi(t), dpi(r), dpi(b)) }

    private fun buildStatic() {
        look = Look(lightWallpaper, haze)
        root = HomeRoot(this)
        root.listener = this
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(content, FrameLayout.LayoutParams(-1, -1))

        head = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(24), dpi(10), dpi(24), 0) }

        greeting = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); typeface = Fonts.sans; includeFontPadding = false
        }
        dateText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); typeface = Fonts.sansMedium; includeFontPadding = false
            letterSpacing = 0.14f
        }
        clock = TextView(this).apply {
            text = timeNow()
            typeface = Fonts.dot(this@HomeActivity); includeFontPadding = false
            maxLines = 1
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 112f)
            tappable(this) { openClockAlarms() }
        }
        weatherLine = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); typeface = Fonts.sans; includeFontPadding = false
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            tappable(this) { if (!Flavor.weatherTap(this@HomeActivity)) openWeather() }
        }
        dayBar = DayBar(this)
        dayPct = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); typeface = Fonts.dot(this@HomeActivity); includeFontPadding = false
        }
        ratesLine = TextView(this).apply {
            typeface = Fonts.dot(this@HomeActivity); includeFontPadding = false
            maxLines = 1
            setAutoSizeTextTypeUniformWithConfiguration(10, 16, 1, TypedValue.COMPLEX_UNIT_SP)
            tappable(this) { openRatesConverter() }
            setOnLongClickListener { ratesMenu(); true }
        }
        tappable(greeting) { openCalendarToday() }
        tappable(dateText) { openCalendarToday() }
        head.addView(greeting, LinearLayout.LayoutParams(-2, -2))
        head.addView(dateText, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dpi(10) })
        head.addView(clock, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(2) })
        head.addView(weatherLine, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(4) })
        notes = NoteBox(this)
        head.addView(notes, LinearLayout.LayoutParams(-1, -2))
        val dayRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        dayRow.addView(dayBar, LinearLayout.LayoutParams(0, dpi(10), 1f))
        dayRow.addView(dayPct, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dpi(10) })
        tappable(dayRow) { openCalendarToday() }
        for (v in listOf(greeting, dateText, clock, dayRow)) v.setOnLongClickListener { clockMenu(it); true }
        weatherLine.setOnLongClickListener { weatherMenu(); true }
        head.addView(dayRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(12) })
        head.addView(ratesLine, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(12) })

        // --- pages: the first one has the header, and each has a bento grid
        first = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        first.addView(head, LinearLayout.LayoutParams(-1, -2))
        bentos.add(BentoView(this))
        first.addView(bentos[0], LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(dpi(14), dpi(14), dpi(14), dpi(8)) })
        pager = HomePager(this)
        pager.addView(first, FrameLayout.LayoutParams(-1, -1))
        content.addView(pager, LinearLayout.LayoutParams(-1, 0, 1f))
        left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        board = Board(this)
        bottomRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fold = FoldWatch(this, { reshape(resources.configuration, false) }) { a -> if (wide && opening == null) pager.open = ((a - 45f) / 55f).coerceIn(0f, 1f) }
        dots = PageDots(this)
        pager.onMove = { dots.pos = it }
        content.addView(dots, LinearLayout.LayoutParams(-1, dpi(14)))

        // --- search pill
        searchPill = SearchPill(this).apply {
            setOnClickListener { when (store.searchTap) { 1 -> drawer.openSearch(); 2 -> openAi(true); else -> openGoogleSearch() } }
            ask.setOnClickListener { openAi(true) }
            lens.setOnClickListener { openLens() }
            mic.setOnClickListener { openVoiceSearch() }
            for (v in listOf(this, ask, lens, mic)) v.setOnLongClickListener { searchMenu(); true }
        }
        refreshLens()

        // --- floating dock
        dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(8), 0, dpi(8), 0)
        }
        for (i in 0 until Store.DOCK) dock.addView(ShrinkFrame(this), LinearLayout.LayoutParams(0, -1, 1f))
        content.addView(dock, dockSpot())

        centre = CentreTile(this, look)

        // --- drawer & overlay
        drawer = ShelfDrawer(this, store, this)
        root.addView(drawer, FrameLayout.LayoutParams(-1, -1))
        curtain = FeedCurtain(this)
        curtain.onProgress = { p -> besideHome(p, 1) }
        curtain.onRest = { open -> applyBars(); if (open && !feed.openDiscoverApp()) { toast("Google app not found"); curtain.settle(false, 0f) } }
        root.addView(curtain, FrameLayout.LayoutParams(-1, -1))
        Watches.ears.add(eye)
        news = NewsPanel(this)
        news.onProgress = { p -> besideHome(p, 1) }
        news.onRest = { applyBars() }
        root.addView(news, FrameLayout.LayoutParams(-1, -1))
        ai = AiPanel(this)
        ai.onProgress = { p -> besideHome(p, -1) }
        ai.onRest = { open -> applyBars(); ai.rested(open) }
        root.addView(ai, FrameLayout.LayoutParams(-1, -1))
        overlay = FrameLayout(this)
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))

        root.setOnApplyWindowInsetsListener { _, ins ->
            var bars = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            if (desk) deskBottom = bars.bottom
            else if (yields() && deskBottom > bars.bottom) bars = android.graphics.Insets.of(bars.left, bars.top, bars.right, deskBottom)
            val ime = ins.getInsets(WindowInsets.Type.ime())
            sysTop = bars.top; sysBottom = bars.bottom
            content.setPadding(0, bars.top, 0, bars.bottom)
            drawer.setInsets(bars.top, bars.bottom, ime.bottom)
            ai.setInsets(bars.top, bars.bottom, ime.bottom)
            news.setInsets(bars.top, bars.bottom)
            studio?.setInsets(bars.top, bars.bottom, ime.bottom)
            ins
        }
        drawer.setPalette(pal)
        placeSearch()
    }

    private fun dockSpot() = LinearLayout.LayoutParams(-1, dpi(64)).apply { setMargins(dpi(BarSize.DOCK_SIDE), dpi(10), dpi(BarSize.DOCK_SIDE), dpi(10)) }

    /** Fits the home screen to how the phone is held: folded, unfolded, or standing half open. */
    private fun reshape(c: Configuration, animate: Boolean) {
        val w = store.foldTwo && Fold.roomy(c)
        val s = w && store.foldStand && fold.standing && fold.crease != null
        val turn = Fold.turn(this, store)
        if (requestedOrientation != turn) requestedOrientation = turn
        shownFold = store.foldLook()
        if (w == wide && s == stand) return
        root.cancelDrag(); dismissMenu(); closePages()
        val was = shownPages().first()
        val turned = w != wide
        wide = w; stand = s
        for (v in listOf(head, dock, bottomRow, left, board)) (v.parent as? ViewGroup)?.removeView(v)
        if (w) {
            left.addView(board, LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(dpi(14), dpi(if (s) 8 else 12), dpi(6), 0) })
            pager.addView(left, 0, FrameLayout.LayoutParams(-1, -1))
            if (s) content.addView(head, 0, LinearLayout.LayoutParams(-1, maxOf(dpi(200), fold.crease!!.top - sysTop)))
            else left.addView(head, 0, LinearLayout.LayoutParams(-1, -2))
            bottomRow.addView(dock)
            content.addView(bottomRow, LinearLayout.LayoutParams(-1, -2))
        } else {
            first.addView(head, 0, LinearLayout.LayoutParams(-1, -2))
            content.addView(dock, dockSpot())
        }
        // On a table the clock is read from further away, so it is bigger and in the middle.
        clock.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (s) 124f else if (w) 98f else 112f)
        for (v in listOf(clock, weatherLine, ratesLine)) v.gravity = if (s) Gravity.CENTER_HORIZONTAL else Gravity.START
        for (v in listOf(greeting, dateText)) (v.layoutParams as LinearLayout.LayoutParams).gravity = if (s) Gravity.CENTER_HORIZONTAL else Gravity.NO_GRAVITY
        greeting.visibility = if (s) View.GONE else View.VISIBLE
        head.gravity = if (s) Gravity.CENTER_VERTICAL else Gravity.TOP
        pager.across = if (w) 2 else 1
        bentos.forEach { it.tallest = if (w) 1.4f else 1.12f }
        placeSearch()
        dots.count = pager.stops
        pager.goTo(stopOf(was), false)
        if (turned) { drawer.setSplit(w); ai.setSplit(w); news.setSplit(w) }
        if (w) refreshBoard() else board.listen(false)
        opening?.cancel(); opening = null
        pager.open = 1f
        if (w && turned && animate) {
            // The pages open out from the crease.
            pager.open = 0.25f
            opening = android.animation.ValueAnimator.ofFloat(0.25f, 1f).apply {
                duration = 480
                interpolator = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
                addUpdateListener { pager.open = it.animatedValue as Float }
                addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(a: android.animation.Animator) { if (opening === a) opening = null } })
                start()
            }
        }
    }

    // The board comes before the first page.
    private val lead get() = if (wide) 1 else 0
    private fun stopOf(page: Int) = pager.stopOf(page + lead)
    /** The pages with tiles on screen, from left to right. */
    private fun shownPages(): List<Int> {
        val k = pager.firstAt(pager.page) - lead
        return (k until k + pager.across).filter { it in bentos.indices }.ifEmpty { listOf(0) }
    }
    private fun showPage(page: Int) { if (page !in shownPages()) pager.goTo(stopOf(page), true) }

    /** Reads the apps used last and starts listening for music, if there is a board to show them on. */
    private fun refreshBoard() {
        if (!wide) return
        board.showHours(Weather.from(store.weatherJson))
        board.showPairs()
        board.listen(true)
        val on = store.items.filter { it.container == "dock" }.mapNotNullTo(HashSet<String>()) { it.pkg }
        worker.execute {
            val homes = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0).map { it.activityInfo.packageName }
            val me = AppRepo.serialOfMe(this)
            val list = Rank.recent(applicationContext, on + homes + packageName, 12).mapNotNull { p -> AppRepo.visible(store).firstOrNull { it.pkg == p && it.serial == me } }.take(5)
            ui.post { if (!isDestroyed) board.showRecent(list) }
        }
    }

    fun openForecast() = openWeather()

    fun boardMenu(e: AppEntry, v: View) {
        hold(null, e, null)
        showMenu(AppRepo.rectOf(v), shortcutEntries(e, null) + listOfNotNull(MenuEntry("Add to Home", glyph = "plus") { addToHome(e) }, widgetsEntry(e), moreEntry(besideEntry(e), iconEntry(e))), headFor(e), lift = v)
    }

    // ---- two apps side by side

    fun pairIcon(a: AppEntry, b: AppEntry): Drawable = Pairs.icon(this, IconCache.forApp(this, a, pal, store.themed), IconCache.forApp(this, b, pal, store.themed))

    private fun besideEntry(e: AppEntry): MenuEntry? = if (!Pairs.fits(e)) null else MenuEntry("Split screen", glyph = "split", away = true) {
        pickApp("Open beside ${e.label}", { it.key != e.key && Pairs.fits(it) }) { o -> Pairs.open(this, e, o) }
    }

    fun newPair() = pickApp("First app", { Pairs.fits(it) }) { a -> pickApp("Next to ${a.label}", { it.key != a.key && Pairs.fits(it) }) { b ->
        store.pairs = listOf(a.key to b.key) + store.pairs.filter { it != a.key to b.key }
        board.showPairs()
    } }

    fun pairMenu(a: AppEntry, b: AppEntry, at: Rect) {
        val now = a.key to b.key
        showMenu(at, listOf(
            MenuEntry("Add to Home", glyph = "plus") {
                if (blocked()) return@MenuEntry
                val it = Item(store.nextId(), "pair", "home", -1, -1).apply { pkg = a.pkg; cls = a.cls; user = a.serial; sid = b.key; tier = 1; base = 1; page = pageFor(2, 1) }
                store.items.add(it); commitRebuild(); showPage(it.page)
            },
            MenuEntry("Swap sides", glyph = "swap") { store.pairs = store.pairs.map { if (it == now) it.second to it.first else it }.distinct(); board.showPairs() }, MenuEntry.LINE,
            MenuEntry("Remove pair", glyph = "delete", danger = true) { store.pairs = store.pairs.filter { it != now }; board.showPairs() }), MenuHead("${a.label} + ${b.label}", "Side by side", pairIcon(a, b)))
    }

    // ---- the clock, the weather, the rates and the panels under them

    private fun clockMenu(v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        showMenu(AppRepo.rectOf(v), listOf(
            MenuEntry("Alarms", glyph = "bell") { openClockAlarms() },
            MenuEntry("Timer", glyph = "clock") { quickDo("do:timer") },
            MenuEntry("Calendar", glyph = "calendar") { openCalendarToday() },
            MenuEntry("Count down to a day", glyph = "glass") { startActivity(MakerActivity.of(this, "Countdown to ")) },
            MenuEntry("Another city's time", glyph = "web") { startActivity(MakerActivity.of(this, "World clock ")) },
            MenuEntry.LINE,
            MenuEntry("At a glance settings", glyph = "tune", away = true) { openSettings(SettingsActivity.GLANCE) },
        ), MenuHead("Clock and date", null, glyphPlate("clock")), lift = v)
    }

    private fun weatherMenu() {
        weatherLine.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        showMenu(AppRepo.rectOf(weatherLine), weatherEntries(), MenuHead("Weather", null, glyphPlate("cloud")), lift = weatherLine)
    }

    private fun weatherEntries() = listOf(
        MenuEntry("Forecast", glyph = "sun") { openWeather() },
        MenuEntry("Refresh", glyph = "refresh") { refreshWeather(true) },
        MenuEntry("Tell me when it may rain", glyph = "watch", away = true) { startActivity(WatchSetActivity.blank(this, WatchKind.SKY)) },
        MenuEntry("Place", glyph = "place") { startActivity(Intent(this, CityActivity::class.java)) })

    private fun ratesMenu() {
        ratesLine.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        showMenu(AppRepo.rectOf(ratesLine), listOf(
            MenuEntry("Convert", glyph = "swap") { openRatesConverter() },
            MenuEntry("Refresh", glyph = "refresh") { refreshRates(true) },
            MenuEntry("Watch a rate", glyph = "watch", away = true) { startActivity(WatchSetActivity.blank(this, WatchKind.RATE)) },
            MenuEntry("Currencies", glyph = "tune") { openSettings(SettingsActivity.CURRENCIES) },
        ), MenuHead("Exchange rates", "From ${Money.name(store.baseCurrency)}", glyphPlate("chart")), lift = ratesLine)
    }

    /** A panel under the clock of an unfolded phone, and which others are there. */
    fun panelMenu(key: String, v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val names = linkedMapOf("media" to ("Now playing" to "music"), "hours" to ("Weather for the next hours" to "cloud"), "recent" to ("Where you left off" to "clock"), "pairs" to ("Side by side" to "split"))
        if (!Ask.BADGES.built(this)) names.remove("media")
        val (name, glyph) = names[key] ?: return
        fun set(on: Set<String>, what: String) { store.foldCards = on; commitRebuild(what); board.showAll() }
        val was = store.foldCards
        showMenu(AppRepo.rectOf(v), (when (key) {
            "hours" -> weatherEntries()
            "pairs" -> listOf(MenuEntry("New pair", glyph = "plus") { newPair() })
            else -> emptyList()
        }) + MenuEntry("Hide this panel", glyph = "hide") { if (!blocked()) { set(was - key, "$name hidden"); undoSnack("$name hidden") } } +
            MenuEntry.LINE + names.map { (k, n) -> MenuEntry(n.first, glyph = n.second, on = k in was) { if (!blocked()) { if (k in was) set(was - k, "${n.first} hidden") else set(was + k, "${n.first} shown") } } },
            MenuHead(name, "Pick the panels you want here", glyphPlate(glyph)), lift = v)
    }

    /** Puts the search bar where the user wants it: with the dock or at the very top it stays put, under the clock it moves along with the first page. */
    private fun placeSearch(at: Int = store.searchPos) {
        (searchPill.parent as? ViewGroup)?.removeView(searchPill)
        searchPill.visibility = if (at == 4) View.GONE else View.VISIBLE
        if (wide) { placeWide(at); return }
        val side = searchPill.side(store)
        val (home, i) = when (at) { 0 -> content to 0; 1 -> first to 1; 3 -> content to content.childCount; else -> content to content.indexOfChild(dock) }
        home.addView(searchPill, i, LinearLayout.LayoutParams(-1, searchPill.tall(store)).apply {
            when (at) { 0 -> setMargins(side, dpi(10), side, 0); 1 -> setMargins(side, dpi(14), side, 0); 3 -> setMargins(side, 0, side, dpi(10)); else -> setMargins(side, dpi(4), side, 0) }
        })
        shownSearch = store.searchLook()
    }

    /** Unfolded, the search bar has the left half of the bottom row and the dock the right one, unless it is somewhere else. */
    private fun placeWide(at: Int) {
        val tall = searchPill.tall(store)
        val beside = at == 2 || at == 3
        when {
            at == 0 -> content.addView(searchPill, if (stand) 1 else 0, LinearLayout.LayoutParams(-1, tall).apply { setMargins(dpi(24), dpi(10), dpi(24), 0) })
            at == 1 -> left.addView(searchPill, left.indexOfChild(board), LinearLayout.LayoutParams(-1, tall).apply { setMargins(dpi(14), dpi(14), dpi(6), 0) })
            beside -> bottomRow.addView(searchPill, 0, LinearLayout.LayoutParams(0, tall, store.searchShare / 50f).apply { setMargins(dpi(14), dpi(8), dpi(10), dpi(10)) })
        }
        dock.layoutParams = if (beside) LinearLayout.LayoutParams(0, dpi(64), 2f - store.searchShare / 50f).apply { setMargins(dpi(10), dpi(8), dpi(14), dpi(10)) }
            else LinearLayout.LayoutParams(dpi(420), dpi(64)).apply { setMargins(0, dpi(8), 0, dpi(10)) }
        bottomRow.gravity = if (beside) Gravity.CENTER_VERTICAL else Gravity.CENTER
        shownSearch = store.searchLook()
    }

    private fun searchMenu() {
        searchPill.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        hold(null, null, searchPill, search = true)
        showMenu(AppRepo.rectOf(searchPill), listOf(
            MenuEntry("Customise", glyph = "tune", away = true) { startActivity(Intent(this, SearchBarActivity::class.java)) },
            MenuEntry("Lens", glyph = "scan") { openLens() },
            MenuEntry("Voice", glyph = "mic") { openVoiceSearch() },
            MenuEntry.LINE,
        ) + listOf("At the top", "Under the clock", "Above the dock", "Below the dock").mapIndexed { i, s ->
            MenuEntry(s, glyph = listOf("up", "clock", "grid", "down")[i], on = store.searchPos == i) { store.searchPos = i; placeSearch() }
        } + MenuEntry.LINE + MenuEntry("Hide search bar", glyph = "hide") { val was = store.searchPos; store.searchPos = 4; placeSearch(); snack("Search bar hidden", "Undo") { store.searchPos = was; placeSearch() } }, MenuHead("Search bar", if (store.locked) null else "Drag it to move it, or pull its sides to resize it", glyphPlate("search")), lift = searchPill)
        if (!store.locked) frameSearch()
    }

    /** Shows the frame around the held search bar. It stays in the middle, so both sides move along; unfolded, it shares the row with the dock. */
    private fun frameSearch() {
        val at = store.searchPos
        val beside = wide && at >= 2
        val upright = if (at >= 2) ResizeFrame.TOP else ResizeFrame.BOTTOM
        var side0 = 0; var tall0 = 0; var share0 = 0
        fun spot(): android.graphics.RectF { val r = IntArray(2); overlay.getLocationOnScreen(r); return android.graphics.RectF(AppRepo.rectOf(searchPill)).apply { offset(-r[0].toFloat(), -r[1].toFloat()) } }
        val follow = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> root.post { frame?.show(spot()) } }
        val d = resources.displayMetrics.density
        frame = ResizeFrame(this, look, { s, dx, dy ->
            val side = store.searchSide; val tall = store.searchTall; val share = store.searchShare
            when {
                s == upright -> store.searchTall = BarSize.tall(tall0, Math.round((if (s == ResizeFrame.TOP) -dy else dy) / d))
                beside -> store.searchShare = BarSize.share(share0, Math.round(dx / d), Math.round(bottomRow.width / d))
                else -> store.searchSide = BarSize.side(side0, Math.round((if (s == ResizeFrame.LEFT) -dx else dx) / d), Math.round(content.width / d))
            }
            if (store.searchLook() != shownSearch) {
                val snapped = store.searchSide != side && store.searchSide == BarSize.DOCK_SIDE || store.searchTall != tall && store.searchTall in listOf(BarSize.TALLS[1], BarSize.DOCK_TALL) || store.searchShare != share && store.searchShare == 50
                if (snapped) root.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                searchPill.style(store, this.look); placeSearch()
            }
        }, {
            menuCard?.let { overlay.removeView(it) }; menuCard = null; unveil(true)
            side0 = store.searchSide; tall0 = store.searchTall; share0 = store.searchShare
        }, {
            if (store.searchSide != side0 || store.searchTall != tall0 || store.searchShare != share0) {
                val was = Triple(side0, tall0, share0)
                snack("Search bar resized", "Undo", if (at >= 2) searchPill else null) {
                    store.searchSide = was.first; store.searchTall = was.second; store.searchShare = was.third
                    searchPill.style(store, this.look); placeSearch()
                }
            }
            frame?.fit(spot(), false)
        }, if (!wide) setOf(ResizeFrame.LEFT, ResizeFrame.RIGHT, upright) else if (beside) setOf(ResizeFrame.RIGHT, upright) else setOf(upright), false).also {
            overlay.addView(it, FrameLayout.LayoutParams(-1, -1)); it.fit(spot(), false); it.alpha = 0f; it.animate().alpha(1f).setDuration(140).start()
            searchPill.addOnLayoutChangeListener(follow)
            it.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {}
                override fun onViewDetachedFromWindow(v: View) { searchPill.removeOnLayoutChangeListener(follow) }
            })
        }
    }

    // ------------------------------------------------------------------ pages

    /** Brings the pages in line with how many the store says there are. */
    private fun syncPages() {
        while (bentos.size < store.pages) {
            val b = BentoView(this).also { it.tallest = bentos[0].tallest }
            val page = FrameLayout(this)
            page.addView(b, FrameLayout.LayoutParams(-1, -1).apply { setMargins(dpi(14), dpi(18), dpi(14), dpi(8)) })
            bentos.add(b)
            pager.addView(page, FrameLayout.LayoutParams(-1, -1))
        }
        while (bentos.size > store.pages) { pager.removeViewAt(bentos.size - 1 + lead); bentos.removeAt(bentos.size - 1) }
        dots.count = pager.stops
        if (pager.page >= pager.stops) pager.goTo(pager.stops - 1, false)
    }

    /** A page with room for something of this size: this one if it can, else the nearest, else a new one. */
    private fun pageFor(sx: Int, sy: Int): Int {
        val here = shownPages().first()
        (shownPages() + bentos.indices.filter { it > here } + bentos.indices.filter { it < here }).firstOrNull { bentos[it].hasRoom(sx, sy) }?.let { return it }
        store.pages = bentos.size + 1
        return bentos.size
    }

    override fun onPinch() = openPages()

    fun openPages() {
        if (pagesView != null || !gesturesEnabled()) return
        root.performHapticFeedback(HapticFeedbackConstants.GESTURE_START)
        val shots = bentos.indices.mapTo(ArrayList()) { pictureOf(pager.getChildAt(it + lead), 0.5f) }
        if (shots.firstOrNull() == null) return
        val v = PagesView(this, shots, shownPages().first(), object : PagesView.Host {
            override fun openPage(i: Int) { pager.goTo(stopOf(i), false); leavePages() }
            override fun addPage() {
                store.pages = bentos.size + 1
                syncPages()
                pagesView?.added(android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888))
            }
            override fun movePage(from: Int, to: Int) {
                val order = bentos.indices.toMutableList().apply { add(to, removeAt(from)) }
                for (i in store.homeItems()) i.page = order.indexOf(i.page)
                store.qaCell = store.qaCell.also { it[2] = order.indexOf(it[2]).coerceAtLeast(0) }
                centreCell = store.qaCell
                pager.goTo(stopOf(order.indexOf(shownPages().first())), false)
                store.save(); populate(false)
            }
            override fun removePage(i: Int, done: () -> Unit) {
                val on = store.homeItems().filter { it.page == i }
                val quick = store.arranged && centre.shown && store.qaCell[2] == i
                fun go() {
                    if (quick) { store.qaCell = intArrayOf(-1, -1, 0); centreCell = store.qaCell }
                    val n = bentos.size - 1
                    for (x in on) dropItem(x)
                    for (x in store.homeItems()) if (x.page > i) x.page--
                    if (store.qaCell[2] > i) { store.qaCell = store.qaCell.also { it[2]-- }; centreCell = store.qaCell }
                    store.pages = n
                    shownPages().first().let { if (it >= i) pager.goTo(stopOf(it - 1), false) }
                    commitRebuild()
                    done()
                }
                if (on.isEmpty()) { go(); return }
                MaterialAlertDialogBuilder(this@HomeActivity).setTitle("Remove page ${i + 1}?")
                    .setMessage((if (on.size == 1) "The one thing on it leaves" else "The ${on.size} things on it leave") + " the home screen. No app is uninstalled.")
                    .setPositiveButton("Remove") { _, _ -> go() }.setNegativeButton("Cancel", null).show()
            }
            override fun tools() = listOfNotNull<Triple<String, String, (() -> Unit)?>>(
                if (store.locked) Triple("lock", "Unlock") { leavePages(); lock(false) } else null,
                if (store.locked) null else Triple("undo", "Undo", if (History.canUndo) ({ leavePages(); undo() }) else null),
                if (store.locked) null else Triple("redo", "Redo", if (History.canRedo) ({ leavePages(); redo() }) else null),
                if (store.locked) null else Triple("remove", "Remove") { leavePages(); pickRemove() },
                if (store.locked) null else Triple("widgets", "Widgets") { leavePages(); pickWidget() },
                Triple("tune", "Settings") { leavePages(); openSettings(SettingsActivity.HOME) })
            override fun leavePages() = closePages()
        })
        v.setInsets(sysTop, sysBottom)
        pagesView = v
        overlay.addView(v, FrameLayout.LayoutParams(-1, -1))
        v.alpha = 0f; v.scaleX = 1.12f; v.scaleY = 1.12f
        v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)).start()
        content.animate().alpha(0f).scaleX(0.82f).scaleY(0.82f).setDuration(200).start()
        applyBars()
    }

    private fun closePages() {
        val v = pagesView ?: return
        pagesView = null
        v.animate().alpha(0f).scaleX(1.12f).scaleY(1.12f).setDuration(160).withEndAction { overlay.removeView(v) }.start()
        content.animate().cancel()
        content.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(200).start()
        applyBars()
    }

    // ------------------------------------------------------------------ header text

    private fun greetingText(): String {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val g = when (h) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            in 17..21 -> "Good evening"
            else -> "Good night"
        }
        val name = Flavor.name(store)
        return if (name.isEmpty()) g else "$g, $name"
    }

    private fun smallCaps(s: String): CharSequence {
        val sb = SpannableStringBuilder()
        for (ch in s) {
            if (ch.isLowerCase()) {
                val st = sb.length
                sb.append(ch.uppercaseChar())
                sb.setSpan(RelativeSizeSpan(0.8f), st, st + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else sb.append(ch)
        }
        return sb
    }

    /** Numbers go in the dot-matrix font; everything else stays in the sans-serif. */
    private fun dotDigits(s: String): CharSequence {
        val sb = SpannableStringBuilder(s)
        val dot = Fonts.dot(this)
        var i = 0
        while (i < s.length) {
            if (s[i].isDigit()) {
                var j = i
                while (j < s.length && (s[j].isDigit() || s[j] == '.')) j++
                sb.setSpan(TypefaceSpan(dot), i, j, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                i = j
            } else i++
        }
        return sb
    }

    private fun timeNow(): String = SimpleDateFormat(if (android.text.format.DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm", Locale.getDefault()).format(System.currentTimeMillis())

    private fun updateTime() {
        clock.text = timeNow()
        greeting.text = greetingText()
        dateText.text = smallCaps(SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(System.currentTimeMillis()))
        val c = Calendar.getInstance()
        val f = (c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)) / 1440f
        dayBar.frac = f
        dayPct.text = "${(f * 100).toInt()}%"
    }

    // ------------------------------------------------------------------ populate bento + dock

    /** Brings the tiles and the dock in line with the store. Anything that did not change is left alone. */
    private fun populate(animate: Boolean) {
        if (store.loads != shownLoads) {
            // The items were read again, so nothing may hold on to the old ones.
            shownLoads = store.loads
            tiles.clear(); cards.clear(); stacks.clear(); missing.clear(); centreCell = store.qaCell
            for (s in 0 until Store.DOCK) dock.getChildAt(s).tag = null
        }
        rebuildBento(animate)
        populateDock()
        if (dragItem == null && !dragCentre) { keepCells(); first(null); if (store.homeItems().none { it.page < 0 }) History.settle(store) }
        builtVersion = store.version
        if (store.tileActions) loadTileActions()
    }

    /** Finds a page for things that another screen made. */
    private fun placeNew() {
        var at = -1
        while (true) {
            val i = store.homeItems().firstOrNull { it.page < 0 } ?: break
            val s = spanOf(i)
            at = pageFor(s[0], s[1]); i.page = at
            store.save(); Rank.fillCounts(this, store); populate(true)
        }
        if (at >= 0) { if (drawer.isOpen) drawer.close(true); showPage(at) }
    }

    /** Drops home and dock items whose app has really been uninstalled, not just switched off or being updated. */
    private fun dropUninstalled(): Boolean {
        val gone = store.items.filter { it.type == "app" && AppRepo.find(it.pkg, it.cls, it.user) == null && !installed(it) }
        if (gone.isEmpty()) return false
        store.items.removeAll(gone.toSet())
        store.save()
        Rank.fillCounts(this, store)
        return true
    }

    private fun installed(i: Item): Boolean = try {
        AppRepo.launcherApps(this).getApplicationInfo(i.pkg ?: "", 0, AppRepo.userByKey(this, i.user)) != null
    } catch (_: PackageManager.NameNotFoundException) {
        false
    } catch (_: Exception) {
        true   // a profile that can't be asked right now says nothing about the app
    }

    private fun rebuildBento(animate: Boolean) {
        if (store.arranged && !bentos[0].arranged) adoptCells()
        syncPages()
        bentos.forEachIndexed { i, b -> b.arranged = store.own(i) }
        val items = store.homeItems()
        val dayHash = Rank.dayKey(System.currentTimeMillis()).hashCode() and 0x7fff
        val kinds = intArrayOf(TileView.COOKIE, TileView.CLOVER, TileView.SOFT)
        var bigIndex = 0
        val pages = List(bentos.size) { ArrayList<BentoEntry>() }
        val live = HashSet<Long>()
        for (item in items) {
            // Still looking for a place. Drawn here it would make this page seem to have more room than it has.
            if (item.page < 0) continue
            val entries = pages[item.page.coerceIn(0, pages.size - 1)]
            val own = store.own(item.page)
            if (item.type == "widget") {
                val v = widgetView(item) ?: continue
                entries.add(BentoEntry("w${item.id}", v, item.spanX.coerceIn(1, 6), item.spanY.coerceIn(1, 6), widget = true, col = item.col, row = item.row))
                v.visibility = if (item === dragItem) View.INVISIBLE else View.VISIBLE
                continue
            }
            if (item.type == "stack") {
                val v = stackView(item, live) ?: continue
                v.visibility = if (item === dragItem) View.INVISIBLE else View.VISIBLE
                entries.add(BentoEntry(keyOf(item), v, item.spanX.coerceIn(1, 6), item.spanY.coerceIn(1, 6), widget = true, col = item.col, row = item.row))
                continue
            }
            if (item.type == "card") {
                val spec = CardSpec.from(item.data) ?: continue
                live.add(item.id)
                val v = cards.getOrPut(item.id) { CardView(this, store, look).also { it.host = cardHost } }
                v.tag = item
                v.onLong = { cardMenu(item, v) }
                v.bind(spec, item.spanX, item.spanY)
                v.visibility = if (item === dragItem) View.INVISIBLE else View.VISIBLE
                entries.add(BentoEntry(keyOf(item), v, item.spanX.coerceIn(1, 6), item.spanY.coerceIn(1, 6), widget = true, col = item.col, row = item.row))
                continue
            }
            if (item.type == "app" && AppRepo.find(item.pkg, item.cls, item.user) == null) continue
            live.add(item.id)
            val fresh = item.id !in tiles
            val tile = tiles.getOrPut(item.id) {
                TileView(this, look).apply {
                    setOnClickListener { launchItem(item, it) }
                    setOnLongClickListener { homeMenu(item, this); true }
                }
            }
            val mode = when (item.tier) { 2 -> TileView.BIG; 1 -> TileView.MEDIUM; else -> TileView.SMALL }
            val kind = if (item.type == "folder") TileView.RECT else if (mode == TileView.BIG) kinds[(bigIndex++ + dayHash) % kinds.size] else TileView.RECT
            if (fresh) tile.icon = iconFor(item)
            tile.label = labelFor(item)
            tile.pinned = item.pinned
            tile.usage = if (mode == TileView.BIG && item.type == "app") Rank.usageText(this, store, item) else ""
            if (item.type == "folder") dress(item, tile)
            else { tile.badge = Badges.has(item.pkg, item.user) && item.type == "app"; if (!store.tileActions || mode != TileView.BIG) tile.minis = emptyList() }
            tile.visibility = if (item === dragItem) View.INVISIBLE else View.VISIBLE
            tile.setTier(mode, kind, animate)
            val (sx, sy) = when (mode) { TileView.BIG -> 2 to 2; TileView.MEDIUM -> 2 to 1; else -> 1 to 1 }
            entries.add(BentoEntry("a${item.id}", tile, sx, sy, col = if (own) item.col else -1, row = if (own) item.row else -1))
        }
        tiles.keys.retainAll(live)
        cards.keys.retainAll(live)
        stacks.keys.retainAll(live)
        centre.refresh()
        if (centre.shown) {
            centre.view.setTier(TileView.CENTRE, TileView.RECT, false)
            centre.view.visibility = if (dragCentre) View.INVISIBLE else View.VISIBLE
            val own = store.arranged
            pages[if (own) centreCell[2].coerceIn(0, pages.size - 1) else 0].add(BentoEntry("centre", centre.view, 2, 1, reserved = !own, col = if (own) centreCell[0] else -1, row = if (own) centreCell[1] else -1))
        }
        pages.forEachIndexed { i, e -> bentos[i].setEntries(e, animate) }
        bentoBuilt = true
    }

    private fun refreshUsageText() {
        for (item in store.homeItems()) {
            if (item.type != "app" || item.tier != 2) continue
            tiles[item.id]?.usage = Rank.usageText(this, store, item)
        }
    }

    private fun populateDock() {
        for (slot in 0 until Store.DOCK) {
            val holder = dock.getChildAt(slot) as FrameLayout
            val item = store.dockItem(slot)?.takeIf { it.type != "app" || AppRepo.find(it.pkg, it.cls, it.user) != null }
            if (holder.tag == (item?.id ?: -1L)) continue
            holder.tag = item?.id ?: -1L
            holder.removeAllViews()
            holder.setOnClickListener(null)
            holder.isClickable = false
            if (item != null) {
                val img = ImageView(this).apply { setImageDrawable(iconFor(item)) }
                holder.contentDescription = labelFor(item)
                holder.addView(img, FrameLayout.LayoutParams(dpi(40), dpi(40), Gravity.CENTER))
                holder.addView(View(this).apply {
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Badges.COLOR) }
                    visibility = if (item.type == "app" && Badges.has(item.pkg, item.user)) View.VISIBLE else View.GONE
                }, FrameLayout.LayoutParams(dpi(9), dpi(9), Gravity.CENTER).apply { leftMargin = dpi(15); bottomMargin = dpi(15) })
                holder.setOnClickListener { launchItem(item, img) }
                holder.setOnLongClickListener { dockMenu(item, slot, holder); true }
            } else {
                holder.contentDescription = "Empty dock slot"
                holder.setOnLongClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    pickApp("Add to dock") { e -> placeApp(e, "dock", slot) }; true
                }
            }
        }
    }

    /** Swaps icons and names in place. `pkgs` limits it to the apps that changed; null means every icon. */
    private fun refreshIcons(pkgs: Set<String>?) {
        for (item in store.homeItems()) {
            if (item.type == "widget" || (pkgs != null && item.pkg !in pkgs && item.type != "folder")) continue
            val tile = tiles[item.id] ?: continue
            tile.icon = iconFor(item)
            tile.label = labelFor(item)
            if (item.type == "folder") dress(item, tile)
        }
        for (slot in 0 until Store.DOCK) {
            val item = store.dockItem(slot) ?: continue
            if (pkgs != null && item.pkg !in pkgs && item.type != "folder") continue
            ((dock.getChildAt(slot) as FrameLayout).getChildAt(0) as? ImageView)?.setImageDrawable(iconFor(item))
        }
    }

    /** Keeps a change by the user, which can be undone. True when it really changed something. */
    private fun commitRebuild(what: String = "Home screen changed"): Boolean {
        store.save(); Rank.fillCounts(this, store)
        val new = History.commit(store, what)
        populate(true)
        return new
    }

    fun iconFor(item: Item): Drawable? {
        when (item.type) {
            "app" -> AppRepo.find(item.pkg, item.cls, item.user)?.let { return IconCache.forApp(this, it, pal, store.themed) }
            "shortcut" -> {
                shortcutInfo(item)?.let { si ->
                    IconCache.forDrawable(this, AppRepo.shortcutIcon(this, si), pal, false)?.let { return it }
                }
                AppRepo.apps.firstOrNull { it.pkg == item.pkg }?.let { return IconCache.forApp(this, it, pal, store.themed) }
            }
            "pair" -> {
                val a = AppRepo.find(item.pkg, item.cls, item.user); val b = AppRepo.findByKey(item.sid)
                if (a != null && b != null) return pairIcon(a, b)
            }
            "folder" -> return Folders.icon(Folders.apps(store, drawer.model, item).take(4).map { IconCache.forApp(this, it, pal, store.themed) }, look)
            "legacy" -> item.icon?.let { name ->
                BitmapFactory.decodeFile(File(filesDir, name).path)?.let { return BitmapDrawable(resources, it) }
            }
        }
        return null
    }

    private fun shortcutInfo(item: Item) = try {
        val q = LauncherApps.ShortcutQuery().setPackage(item.pkg).setShortcutIds(listOf(item.sid))
            .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED or LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST)
        AppRepo.launcherApps(this).getShortcuts(q, AppRepo.userByKey(this, item.user))?.firstOrNull()
    } catch (_: Exception) {
        null
    }

    private fun labelFor(item: Item): String = when (item.type) {
        "app" -> AppRepo.find(item.pkg, item.cls, item.user)?.label ?: ""
        "pair" -> listOfNotNull(AppRepo.find(item.pkg, item.cls, item.user)?.label, AppRepo.findByKey(item.sid)?.label).joinToString(" + ")
        "card" -> CardSpec.from(item.data)?.name() ?: ""
        "widget" -> widgetName(item)
        "stack" -> "Stack"
        else -> item.label ?: ""
    }

    private fun widgetName(item: Item): String = try { awm.getAppWidgetInfo(item.widgetId)?.loadLabel(packageManager) } catch (_: Exception) { null }
        ?: AppRepo.apps.firstOrNull { it.pkg == item.pkg }?.label ?: "Widget"

    /** A stack with a view for each thing in it. */
    private fun stackView(item: Item, live: HashSet<Long>): StackView? {
        val all = item.kids.mapNotNull { k ->
            val v: View = if (k.type == "widget") widgetView(k) ?: return@mapNotNull null else {
                val spec = CardSpec.from(k.data) ?: return@mapNotNull null
                cards.getOrPut(k.id) { CardView(this, store, look).also { it.host = cardHost } }.also { it.tag = k; it.bind(spec, item.spanX, item.spanY) }
            }
            live.add(k.id)
            val menu = { stacks[item.id]?.let { stackMenu(item, k, it) }; Unit }
            when (v) { is WidgetHostView -> v.onLong = menu; is CardView -> v.onLong = menu; else -> v.setOnLongClickListener { menu(); true } }
            Triple(k.id, labelFor(k), v)
        }
        if (all.isEmpty()) return null
        live.add(item.id)
        val sv = stacks.getOrPut(item.id) { StackView(this, look) }
        sv.tag = item
        sv.onShown = { id ->
            Stacks.show(store, item.id, id, true)
            // Only what is stayed on counts as wanted.
            ui.postDelayed({ if (Stacks.current(store, item) == id && item in store.items) Stacks.learn(store, item, id) }, 3000)
        }
        sv.set(all, Stacks.current(store, item))
        return sv
    }

    /** Back on the home screen: every stack shows what it should. Only after having been [away] may one choose by itself. */
    private fun turnStacks(away: Boolean) {
        for (i in store.homeItems()) if (i.type == "stack") {
            val id = if (away) Stacks.pick(this, store, i) else Stacks.current(store, i)
            if (id != Stacks.current(store, i)) Stacks.show(store, i.id, id)
            stacks[i.id]?.jump(id)
        }
    }

    /** What stands for this thing on its page. */
    private fun viewOf(i: Item): View? = when (i.type) { "widget" -> widgetViews[i.widgetId] ?: missing[i.id]; "card" -> cards[i.id]; "stack" -> stacks[i.id]; else -> tiles[i.id] }

    private fun widgetView(item: Item): View? {
        val info = awm.getAppWidgetInfo(item.widgetId) ?: return missingWidget(item)
        if (item.pkg == null) { item.pkg = info.provider.packageName; item.cls = info.provider.className; item.user = getSystemService(android.os.UserManager::class.java).getSerialNumberForUser(info.profile) }
        val hv = widgetViews.getOrPut(item.widgetId) {
            (host.createView(this, item.widgetId, info) as WidgetHostView).also { v ->
                v.outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) { outline.setRoundRect(0, 0, view.width, view.height, dp(22f)) }
                }
                v.clipToOutline = true
                v.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
                    val w = r - l; val h = b - t
                    if (w > 0 && h > 0 && (w != v.lastW || h != v.lastH)) {
                        v.lastW = w; v.lastH = h
                        val d = resources.displayMetrics.density
                        try { v.updateAppWidgetSize(Bundle(), listOf(SizeF(w / d, h / d))) } catch (_: Exception) {}
                    }
                }
            }
        }
        hv.tag = item
        hv.onLong = { widgetMenu(item, hv) }
        return hv
    }

    private val missing = HashMap<Long, View>()

    /** Android ties widgets to one install, so after a restore each one is put back with a tap, in the place it had. */
    private fun missingWidget(item: Item): View? {
        val pkg = item.pkg ?: return null
        return missing.getOrPut(item.id) {
            val user = AppRepo.userByKey(this, item.user)
            val name = try { packageManager.getApplicationLabel(AppRepo.launcherApps(this).getApplicationInfo(pkg, 0, user)).toString() } catch (_: Exception) { null }
            text(this, if (name == null) "Install the app for this widget, then tap" else "Tap to put back the $name widget", 14f, look.text).apply {
                gravity = Gravity.CENTER; setPadding(dpi(12), dpi(8), dpi(12), dpi(8)); background = GlassDrawable(look, dp(22f))
                setOnClickListener {
                    val p = try { awm.getInstalledProvidersForPackage(pkg, user).firstOrNull { it.provider.className == item.cls } } catch (_: Exception) { null }
                    if (p == null) toast("That widget isn't on this phone") else { pendingItem = item; pendingStack = -1; addWidget(p) }
                }
                setOnLongClickListener { widgetMenu(item, it); true }
            }
        }
    }

    /** The place waiting for the widget that is being put back. */
    private var pendingItem: Item? = null

    /** `tier` null hands the size back to the launcher. */
    private fun pinSize(item: Item, tier: Int?) {
        if (store.own(item.page)) { item.tier = tier ?: 0; first("a${item.id}"); "${labelFor(item)} resized".let { if (commitRebuild(it)) undoSnack(it) }; return }
        if (tier == null) item.pinned = false
        else {
            val cap = when (tier) { 2 -> store.bigCount; 1 -> store.medCount; else -> Int.MAX_VALUE }
            if (store.homeItems().count { it !== item && it.pinned && it.tier == tier } >= cap) {
                toast(if (tier == 2) "All $cap big tiles are already pinned" else "All $cap medium tiles are already pinned")
                return
            }
            item.tier = tier
            item.pinned = true
        }
        "${labelFor(item)} resized".let { if (commitRebuild(it)) undoSnack(it) }
    }

    // ------------------------------------------------------------------ launching

    fun launchItem(item: Item, v: View) {
        try {
            when (item.type) {
                "app" -> AppRepo.find(item.pkg, item.cls, item.user)?.let {
                    store.bumpLaunch(it.useKey)
                    AppRepo.launch(this, it, v)
                }
                "shortcut" -> {
                    val b = android.app.ActivityOptions.makeScaleUpAnimation(v, 0, 0, v.width, v.height).toBundle()
                    AppRepo.launcherApps(this).startShortcut(item.pkg!!, item.sid!!, AppRepo.rectOf(v), b, AppRepo.userByKey(this, item.user))
                }
                "pair" -> {
                    val a = AppRepo.find(item.pkg, item.cls, item.user); val b = AppRepo.findByKey(item.sid)
                    if (a != null && b != null) Pairs.open(this, a, b) else toast("One of these apps is gone")
                }
                "folder" -> openFolder(item, v)
                "legacy" -> startActivity(Intent.parseUri(item.uri, 0).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        } catch (e: Exception) {
            Log.w(TAG, "launch failed", e)
            toast("Can't open that")
        }
    }

    // ------------------------------------------------------------------ opening things

    fun openUrl(url: String) {
        val uri = Uri.parse(url)
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(CHROME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            try { startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { toast("Can't open that") }
        }
    }

    // ------------------------------------------------------------------ search, notifications, wallpaper

    private fun openGoogleSearch() {
        startFirst(listOf(
            Intent("android.search.action.GLOBAL_SEARCH").setPackage(GSA),
            Intent(Intent.ACTION_WEB_SEARCH).setPackage(GSA),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com"))
        ))
    }

    private fun openVoiceSearch() {
        startFirst(listOf(
            Intent(RecognizerIntent.ACTION_WEB_SEARCH).setPackage(GSA),
            Intent("android.intent.action.VOICE_COMMAND").setPackage(GSA),
            Intent(RecognizerIntent.ACTION_WEB_SEARCH),
            Intent("android.intent.action.VOICE_ASSIST")
        ))
    }

    /**
     * Opens the Lens camera, or null when the Google app or Lens is missing or turned off. The Lens app is only a door
     * into the Google app, so both are needed. (Opening google://lens ourselves fails: Lens closes it at once.)
     */
    private fun lensIntent(): Intent? {
        if (packageManager.getLaunchIntentForPackage(GSA) == null) return null
        return packageManager.getLaunchIntentForPackage(LENS)
    }

    private fun refreshLens() { searchPill.hasLens = lensIntent() != null; searchPill.style(store, look) }

    private fun openLens() {
        val i = lensIntent()
        if (i == null) refreshLens() else startFirst(listOf(i), "Google Lens isn't available")
    }

    private fun startFirst(tries: List<Intent>, sorry: String = "Google search isn't available"): Boolean {
        for (i in tries) {
            try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true } catch (e: Exception) { Log.w(TAG, "intent failed: $i", e) }
        }
        toast(sorry)
        return false
    }

    /** Opens Samsung's Wallpaper and style screen, as One UI Home does; falls back to picking a photo. */
    private fun openWallpaper() {
        val tries = listOf(
            Intent("com.samsung.intent.action.WALLPAPER_SETTING"),
            Intent().setComponent(ComponentName("com.samsung.android.app.dressroom", "com.samsung.android.app.dressroom.presentation.settings.WallpaperSettingActivity"))
        )
        for (i in tries + Intent.createChooser(Intent(Intent.ACTION_SET_WALLPAPER), "Wallpaper")) {
            try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (e: Exception) { Log.w(TAG, "wallpaper intent failed: $i", e) }
        }
        val pick = Intent(Intent.ACTION_PICK).setType("image/*")
        try {
            // go straight to Samsung Gallery so no unrelated app shows up in a chooser
            startActivityForResult(Intent(pick).setPackage("com.sec.android.gallery3d"), REQ_WALL)
        } catch (_: Exception) {
            try { startActivityForResult(pick, REQ_WALL) } catch (_: Exception) { toast("Can't open wallpapers") }
        }
    }

    private fun expandNotifications() {
        try {
            val sb = getSystemService("statusbar")
            Class.forName("android.app.StatusBarManager").getMethod("expandNotificationsPanel").invoke(sb)
        } catch (e: Throwable) {
            Log.w(TAG, "expand failed", e)
            toast("Couldn't open notifications")
        }
    }

    private fun askUsageOnce() {
        if (isFinishing || isDestroyed || !resumed) return
        if (Rank.hasUsageAccess(this) || store.usageAsked) return
        store.usageAsked = true
        MaterialAlertDialogBuilder(this)
            .setTitle("Usage access")
            .setMessage("AI Launcher can size your tiles by today's screen time for each app. If you skip this, it counts how often you open each app from the launcher instead.")
            .setPositiveButton("Open settings") { _, _ ->
                try {
                    startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName")))
                } catch (_: Exception) {
                    try { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) } catch (_: Exception) { toast("Can't open settings") }
                }
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    // ------------------------------------------------------------------ HomeRoot.Listener

    override fun onTouchStart() = drawer.finishClosing()
    override fun gesturesEnabled() = menuCard == null && frame == null && folderView == null && pagesView == null && studio == null && !drawer.isOpen && !curtain.isOpen && !news.isOpen && !ai.isOpen
    override fun onSwipeUpStart() { drawer.dragFromHome(0f) }
    override fun onSwipeUpMove(dy: Float) { drawer.dragFromHome(dy) }
    override fun onSwipeUpEnd(dy: Float, vy: Float) {
        // a flick decides by its direction; a slow drag by how far it went
        val open = if (vy < -900f) true else if (vy > 900f) false else -dy > root.height * 0.18f
        swiped = open
        drawer.settle(open, -vy)
    }
    override fun onSwipeDown() { expandNotifications() }

    // ---- the pages beside the home screen: news on the left, the AI page on the right

    private var side: SidePanel? = null

    override fun onSideStart(right: Boolean): Boolean {
        fromPage = pager.page
        // The pages come first. News is before the first one, and the AI page after the last.
        turning = if (right) fromPage > 0 else fromPage < pager.stops - 1
        if (turning) return true
        side = if (right) left() else ai.also { it.refresh() }
        return true
    }
    /** The page a swipe to the right brings in, ready to be shown. */
    private fun left(): SidePanel = if (store.googleDiscover) curtain.also { it.night = isNight } else news.also { it.refresh() }
    val nightNow get() = isNight
    fun openDiscover() { if (!feed.openDiscoverApp()) toast("Google app not found") }
    private var turning = false
    private var fromPage = 0
    override fun onSideMove(dx: Float) { if (turning) { pager.drag(fromPage, dx); return }; side?.let { it.drag((if (it === ai) -dx else dx) / max(1, root.width)) } }
    override fun onSideEnd(dx: Float, vx: Float) { if (turning) { turning = false; pager.release(fromPage, vx); return }; side?.release(vx); side = null }
    override fun onSideCancel() { if (turning) { turning = false; pager.release(fromPage, 0f); return }; side?.settle(false, 0f); side = null }

    /** The home screen makes room for the page coming in: it moves along, slower, and fades. */
    private fun besideHome(p: Float, dir: Int) {
        root.plain = p <= 0f
        val layer = if (p > 0f && p < 1f) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
        if (content.layerType != layer) content.setLayerType(layer, null)
        content.translationX = dir * p * content.width * 0.28f
        content.alpha = 1f - p
        val vis = if (p >= 1f) View.INVISIBLE else View.VISIBLE
        if (content.visibility != vis) content.visibility = vis
    }

    val shelfModel get() = drawer.model

    /** With [type] the keyboard comes along. */
    fun openAi(type: Boolean = false) { ai.refresh(); if (type) ai.typeSoon(); ai.settle(true, 0f) }

    /** Keeps an answer on the home screen: as a checklist when it is a list, or else as a note. */
    fun keepAnswer(q: String, answer: String) {
        if (blocked()) return
        fun plain(s: String) = s.replace(Regex("^\\s*(?:[-•*]|\\d+[.)]|#+)\\s+(?:\\[[ x]] )?"), "").replace(Regex("\\*\\*|__|`"), "").trim()
        val lines = answer.lines().filter { it.isNotBlank() }
        val points = lines.filter { Regex("^\\s*(?:[-•*]|\\d+[.)])\\s+").containsMatchIn(it) }
        val name = q.trim().take(60).replaceFirstChar { it.uppercase() }
        val spec = if (points.size >= 3 && points.size * 10 >= lines.size * 7 && points.all { it.length < 140 }) CardSpec(CardKind.LIST).apply { title = name; items = points.map { plain(it) to false }.filter { it.first.isNotEmpty() }.take(60) }
            else CardSpec(CardKind.NOTE).apply { title = name; text = lines.joinToString("\n") { plain(it) }.take(4000) }
        if (spec.missing() != null) return
        Describe.keep(store, spec); ai.settle(false, 0f); showFresh()
    }

    fun choosePhotos() {
        val i = Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).setType("image/*").putExtra(android.provider.MediaStore.EXTRA_PICK_IMAGES_MAX, 6)
        try { startActivityForResult(i, REQ_ATTACH) } catch (_: Exception) { chooseFiles("image/*") }
    }

    /** The phone's own camera takes the photo, so AI Launcher needs no access to it. The photo only goes to the question, not to the gallery. */
    fun takePhoto() {
        try {
            val uri = Shots.fresh(this)
            val i = Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            i.clipData = android.content.ClipData.newRawUri("", uri)
            startActivityForResult(i, REQ_SHOT)
        } catch (_: Exception) { Shots.clear(this); toast("Can't open the camera") }
    }

    fun chooseFiles(type: String = "*/*") {
        try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), REQ_ATTACH) } catch (_: Exception) { toast("Can't open your files") }
    }

    /** A menu on the AI page. */
    fun aiMenu(v: View, entries: List<MenuEntry>, head: MenuHead?) = showMenu(AppRepo.rectOf(v), entries, head)

    /** Dictation of AI Launcher's own. Where that can't work, or isn't allowed the microphone, the phone's voice typing takes over. */
    fun speakPrompt() {
        if (!Dictation.can(this)) speakPlain()
        else if (!Dictation.allowed(this)) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), Dictation.MIC)
        else ai.box().let { to -> Dictation(this, store, ai.words()) { s, or -> ai.dictated(s, or, to) }.show() }
    }

    private fun speakPlain() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say your prompt")
        try { startActivityForResult(i, REQ_SPEAK) } catch (_: Exception) { toast("Voice typing isn't available") }
    }

    /** Makes a saved prompt, or changes [old]. */
    fun savePrompt(words: String, old: SavedPrompt?, done: () -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(24), dpi(8), dpi(24), 0) }
        val name = EditText(this).apply { setSingleLine(true); hint = "Name"; setText(old?.title ?: ""); inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        val body = EditText(this).apply {
            hint = "Prompt. {clipboard} is swapped for what you copied"; setText(old?.text ?: words); minLines = 3; maxLines = 8; gravity = Gravity.TOP
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        box.addView(name, LinearLayout.LayoutParams(-1, -2)); box.addView(body, LinearLayout.LayoutParams(-1, -2))
        MaterialAlertDialogBuilder(this).setTitle(if (old == null) "Save a prompt" else "Edit prompt").setView(box)
            .setPositiveButton("Save") { _, _ ->
                val t = body.text.toString().trim()
                if (t.isEmpty()) return@setPositiveButton
                val p = SavedPrompt(name.text.toString().trim().ifEmpty { t.lineSequence().first().take(40) }, t, old?.pinned == true)
                val list = store.prompts
                store.prompts = if (old == null) listOf(p) + list else list.map { if (it.title == old.title && it.text == old.text) p else it }
                done()
            }.setNegativeButton("Cancel", null).show()
    }

    fun promptMenu(p: SavedPrompt, v: View, done: () -> Unit) {
        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        fun rest() = store.prompts.filter { it.title != p.title || it.text != p.text }
        showMenu(AppRepo.rectOf(v), listOf(
            MenuEntry("Edit", glyph = "note") { savePrompt("", p, done) },
            MenuEntry(if (p.pinned) "Unpin" else "Pin under the box", glyph = "bookmark", sub = if (p.pinned) null else "Room for two") {
                // The one pinned last goes first, and a third makes room by letting the older one go.
                var left = if (p.pinned) 2 else 1
                store.prompts = store.prompts.map { if (it.title == p.title && it.text == p.text) SavedPrompt(it.title, it.text, !p.pinned) else if (it.pinned && --left < 0) SavedPrompt(it.title, it.text) else it }
                done()
            },
            MenuEntry("To the top", glyph = "up") { store.prompts = listOf(p) + rest(); done() },
            MenuEntry("Delete", glyph = "delete", danger = true) { val was = store.prompts; store.prompts = rest(); done(); snack("Prompt deleted", "Undo") { store.prompts = was; done() } },
            MenuEntry("Add as a button on home", glyph = "spark") { if (!blocked()) { Describe.keep(store, CardSpec(CardKind.PROMPT).apply { title = p.title; text = p.text }); ai.hideKeyboard(); ai.settle(false, 0f); showFresh() } }
        ), MenuHead(p.title, p.text, glyphPlate("spark")))
    }

    private var assistantName: String? = null
    override fun assistant(): String? = if (Models.connected(store).isNotEmpty()) store.aiSheet?.app ?: store.aiPicks.let { if (it.size > 1) "${it.size} models" else it.firstOrNull()?.name ?: "AI" } else (assistantName ?: (Assistants.chosen(this, store, drawer.model)?.label ?: "").also { assistantName = it }).ifEmpty { null }

    override fun onPauseWork(on: Boolean) { if (!Profiles.pause(this, on)) toast("Android didn't allow that") }

    // ---- quick actions

    fun quickMenu(v: View) {
        val list = with(QuickAction) { store.qaMore }.mapTo(ArrayList()) { m -> MenuEntry(m.name, readable(QuickAction.iconOf(this, pal, look.text, m.target))) { centre.open(v, m.target) } }
        if (list.isNotEmpty()) list.add(MenuEntry.LINE)
        list.add(MenuEntry("Edit quick actions", glyph = "tune") { centre.edit() })
        if (!store.locked) list.add(MenuEntry("Hide this tile", glyph = "hide") { store.qaHidden = true; store.save(); if (commitRebuild("Quick action hidden")) undoSnack("Quick action hidden") })
        hold(null, null, v, true)
        showMenu(AppRepo.rectOf(v), list, MenuHead("Quick actions", null, glyphPlate("bolt")), lift = v)
    }

    private var torchOn = false

    /** The quick actions AI Launcher does itself. */
    fun quickDo(what: String) {
        when (what) {
            "do:ai" -> openAi(true)
            "do:voice" -> { openAi(); speakPrompt() }
            "do:watch" -> startActivity(WatchActivity.of(this))
            "do:lens" -> openLens()
            "do:discover" -> left().settle(true, 0f)
            "do:timer" -> if (!launchFirst(Intent(AlarmClock.ACTION_SET_TIMER), Intent(AlarmClock.ACTION_SHOW_TIMERS))) toast("Clock app not found")
            "do:event" -> if (!launchFirst(Intent(Intent.ACTION_INSERT, android.provider.CalendarContract.Events.CONTENT_URI))) toast("No calendar app found")
            "do:torch" -> try {
                val cm = getSystemService(android.hardware.camera2.CameraManager::class.java)
                val id = cm.cameraIdList.first { cm.getCameraCharacteristics(it).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                // The torch may have been switched in quick settings, so its real state is asked for first.
                cm.registerTorchCallback(mainExecutor, object : android.hardware.camera2.CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(c: String, on: Boolean) {
                        if (c != id) return
                        cm.unregisterTorchCallback(this)
                        torchOn = !on
                        try { cm.setTorchMode(id, torchOn) } catch (_: Exception) { toast("The camera is using the light") }
                    }
                })
            } catch (_: Exception) { toast("This phone has no torch") }
        }
    }

    // ---- dragging things into place

    private class Spot(val i: Item, val c: String, val col: Int, val row: Int, val page: Int, val tier: Int)
    private sealed class Target {
        object Away : Target()
        class Dock(val slot: Int) : Target()
        class Home(val col: Int, val row: Int, val page: Int) : Target()
        /** On top of an app or a folder: the two go together. */
        class Into(val i: Item) : Target()
        fun same(o: Target?) = this === o || (this is Into && o is Into && i === o.i) || (this is Dock && o is Dock && slot == o.slot) || (this is Home && o is Home && col == o.col && row == o.row && page == o.page)
    }

    private var heldItem: Item? = null
    private var heldApp: AppEntry? = null
    private var heldView: View? = null
    private var heldCentre = false
    private var heldSearch = false
    /** Something that doesn't exist yet but will when it is dragged out: a shortcut in a menu. */
    private var heldMake: (() -> Item)? = null
    /** The folder the held app is taken out of. */
    private var heldFrom: Item? = null
    /** A place that something else has now. It only moves aside when the finger waits there, so there is time to drop onto it. */
    private var waiting: Target? = null
    private val settleTarget = Runnable { val t = waiting; waiting = null; if (t != null && ghost != null) aim(t) }
    /** The place the search bar would get now, while it is dragged. */
    private var searchSpot = -1
    /** The drag has made a page at the end. */
    private var madePage = false
    /** -1 or 1 while the finger is at a side of the screen, waiting to turn the page. */
    private var edge = 0
    private var fingerX = 0f
    private var fingerY = 0f

    private fun first(key: String?) = bentos.forEach { it.first = key }
    /** Where everything is, by key: column, row and page. */
    private fun cellsNow(): Map<String, IntArray> = HashMap<String, IntArray>().also { out ->
        bentos.forEachIndexed { p, b -> for ((k, c) in b.cells()) out[k] = intArrayOf(c[0], c[1], p) }
    }
    /** The grid on screen once its page is in place, whatever the pages are doing right now. */
    private fun gridRect(page: Int): Rect = AppRepo.rectOf(pager).let { p -> val b = bentos[page]; val x = p.left + pager.restX(page + lead) + b.left; Rect(x, p.top + b.top, x + b.width, p.top + b.bottom) }

    /** From sizes by use to the user's own layout, without anything moving. */
    private fun makeOwn() {
        if (store.arranged) return
        for (i in store.homeItems()) if (i.page == 0) { i.col = -1; i.row = -1 }
        store.qaCell = intArrayOf(-1, -1, 0)
        adoptCells()
        store.arranged = true
        bentos[0].arranged = true
    }

    private val turnPage = Runnable {
        if (ghost == null || edge == 0) return@Runnable
        val to = pager.page + edge
        if (to == pager.stops && !madePage && dragItem != null) { madePage = true; store.pages = bentos.size + 1; syncPages(); bentos.last().arranged = true }
        // With two pages side by side, a new one can come in without there being another stop.
        if (to in 0 until pager.stops || (madePage && to == pager.stops)) {
            root.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            pager.goTo(to, true)
            target = null
            root.postDelayed({ if (ghost != null) { onDragMove(fingerX, fingerY); if (edge != 0) root.postDelayed(turnAgain, 500) } }, 260)
        }
    }
    private val turnAgain: Runnable = Runnable { turnPage.run() }

    private var dragItem: Item? = null
    private var dragCentre = false
    private var dragNew = false
    private var before: List<Spot> = emptyList()
    private var centreCell = intArrayOf(-1, -1, 0)
    private var centreBefore = intArrayOf(-1, -1, 0)
    private var wasArranged = false
    private var target: Target? = null
    private var ghost: ImageView? = null
    private var bin: TextView? = null
    private var grabX = 0f
    private var grabY = 0f

    /** Something is being held. If the finger moves now, it is dragged; if it lifts, its menu stays. */
    private fun hold(item: Item?, app: AppEntry?, v: View?, quick: Boolean = false, search: Boolean = false) {
        heldItem = item; heldApp = app; heldView = v; heldCentre = quick; heldSearch = search; heldMake = null; heldFrom = null
        if (!store.locked) root.armDrag()
    }

    private fun spanOf(i: Item?): IntArray = when {
        i == null -> intArrayOf(2, 1)
        Stacks.fits(i) -> intArrayOf(i.spanX.coerceIn(1, 6), i.spanY.coerceIn(1, 6))
        i.tier == 2 -> intArrayOf(2, 2)
        i.tier == 1 -> intArrayOf(2, 1)
        else -> intArrayOf(1, 1)
    }

    /** Takes over the places the tiles have on screen, so going from the automatic layout to the user's own moves nothing. */
    private fun adoptCells() {
        centreCell = store.qaCell
        val cells = cellsNow()
        for (i in store.homeItems()) if (i.row < 0) cells[keyOf(i)]?.let { i.col = it[0]; i.row = it[1] }
        if (centreCell[1] < 0) cells["centre"]?.let { centreCell = it }
    }

    private fun keyOf(i: Item) = (if (i.type == "widget") "w" else "a") + i.id

    /** Saves the places the grid gave to things that had none, or that had to move aside. */
    private fun keepCells() {
        val cells = cellsNow()
        var changed = false
        for (i in store.homeItems()) if (store.own(i.page)) cells[keyOf(i)]?.let { if (i.col != it[0] || i.row != it[1]) { i.col = it[0]; i.row = it[1]; changed = true } }
        if (store.arranged) cells["centre"]?.let { centreCell = it; if (!it.contentEquals(store.qaCell)) store.qaCell = it }
        if (changed) store.save()
    }

    override fun onDragStart(x: Float, y: Float) {
        val v = heldView
        val app = heldApp
        val make = heldMake
        dismissMenu(true); closeFolder()
        if (heldSearch) { dragSearch(y); return }
        wasArranged = store.arranged
        makeOwn()
        madePage = false; edge = 0
        val at = heldItem ?: app?.let { a -> store.homeItems().firstOrNull { it.type == "app" && it.pkg == a.pkg && it.cls == a.cls && it.user == a.serial } }
        dragNew = at == null && !heldCentre
        before = store.items.map { Spot(it, it.container, it.col, it.row, it.page, it.tier) }
        centreBefore = centreCell
        dragCentre = heldCentre
        dragItem = if (heldCentre) null else at ?: make?.invoke()?.also { it.container = "drag"; store.items.add(it) } ?: Item(store.nextId(), "app", "drag", -1, -1).apply { pkg = app!!.pkg; cls = app.cls; user = app.serial }.also { store.items.add(it) }
        // A picture of the thing follows the finger; the thing itself is hidden until it lands.
        val shot: Drawable? = if (make != null) iconFor(dragItem!!) else if (app != null) IconCache.forApp(this, app, pal, store.themed) else v?.takeIf { it.width > 0 }?.let {
            pictureOf(it)?.let { b -> BitmapDrawable(resources, b) }
        }
        val gw = if (app != null || make != null) dpi(56) else v?.width ?: dpi(56)
        val gh = if (app != null || make != null) dpi(56) else v?.height ?: dpi(56)
        val o = IntArray(2); overlay.getLocationOnScreen(o)
        if (app != null || make != null || v == null) { grabX = gw / 2f; grabY = gh / 2f } else {
            val p = AppRepo.rectOf(v)
            grabX = (x + o[0] - p.left).coerceIn(0f, gw.toFloat()); grabY = (y + o[1] - p.top).coerceIn(0f, gh.toFloat())
        }
        ghost = ImageView(this).apply { setImageDrawable(shot); alpha = 0.94f; pivotX = grabX; pivotY = grabY }.also {
            overlay.addView(it, FrameLayout.LayoutParams(gw, gh))
            it.x = x - grabX; it.y = y - grabY
            it.animate().scaleX(1.08f).scaleY(1.08f).setDuration(120).start()
        }
        bin = text(this, if (dragNew) "Cancel" else if (dragCentre) "Hide" else "Remove", 15f, look.text, true).apply {
            gravity = Gravity.CENTER; background = GlassDrawable(Look(false), dp(24f), strong = true); setTextColor(Color.WHITE)
            alpha = 0f; translationY = -dp(20f)
        }.also {
            overlay.addView(it, FrameLayout.LayoutParams(dpi(170), dpi(48), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = sysTop + dpi(6) })
            it.animate().alpha(1f).translationY(0f).setDuration(160).start()
        }
        bentos.forEach { it.quick = true }
        target = null
        if (drawer.isOpen) drawer.close(true)
    }

    override fun onDragMove(x: Float, y: Float) {
        if (searchSpot >= 0) { fingerX = x; dragSearch(y); return }
        val g = ghost ?: return
        g.x = x - grabX; g.y = y - grabY
        fingerX = x; fingerY = y
        val side = if (x < dp(22f)) -1 else if (x > root.width - dp(22f)) 1 else 0
        if (side != edge) { edge = side; root.removeCallbacks(turnPage); root.removeCallbacks(turnAgain); if (side != 0) root.postDelayed(turnPage, 450) }
        val now = targetAt(x, y)
        if (now.same(waiting)) return
        waiting = null; root.removeCallbacks(settleTarget)
        if (now.same(target)) return
        val s = spanOf(dragItem)
        // Passing over a widget on the way to somewhere else isn't stacking.
        if (target != null && now is Target.Into && Stacks.fits(now.i)) { waiting = now; root.postDelayed(settleTarget, 220) }
        else if (target != null && now is Target.Home && bentos[now.page].taken(now.col, now.row, s[0], s[1], dragItem?.let { keyOf(it) } ?: "centre")) { waiting = now; root.postDelayed(settleTarget, 340) }
        else aim(now)
    }

    private fun aim(now: Target) {
        val first = target == null
        target = now
        if (!first) root.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        preview(now)
    }

    /** The app or folder that the dragged app would go together with here, or the widget a dragged widget would be stacked with. */
    private fun intoAt(page: Int, x: Float, y: Float): Item? {
        val d = dragItem?.takeIf { it.type == "app" || Stacks.fits(it) } ?: return null
        val (e, far) = bentos[page].under(x, y) ?: return null
        val i = store.homeItems().firstOrNull { it !== d && keyOf(it) == e.key } ?: return null
        if (Stacks.fits(d)) return i.takeIf { Stacks.fits(it) && far < 0.2f && Stacks.roomFor(it, d) }
        val room = if (i.type == "folder") 0.42f else if (i.type == "app") 0.34f else return null
        return i.takeIf { far < room }
    }

    private fun targetAt(x: Float, y: Float): Target {
        if (y < sysTop + dp(62f)) return Target.Away
        val r = IntArray(2); root.getLocationOnScreen(r)
        val d = AppRepo.rectOf(dock)
        if (!dragCentre && dragItem?.let { Stacks.fits(it) } != true && y + r[1] > d.top - dp(12f)) {
            val slot = ((x + r[0] - d.left - dp(8f)) / ((d.width() - dp(16f)) / Store.DOCK)).toInt().coerceIn(0, Store.DOCK - 1)
            return Target.Dock(slot)
        }
        val s = spanOf(dragItem)
        // Measured from the middle of the tile, so it lands where it looks like it will.
        val g = ghost!!
        val mid = g.x + g.layoutParams.width / 2f + r[0]
        // The page under the tile, or the nearest one: either side of the crease will do.
        val page = shownPages().minBy { abs(gridRect(it).centerX() - mid) }
        val b = gridRect(page); val grid = bentos[page]
        val px = grid.sizeOf(s[0], s[1])
        val cx = mid - b.left
        val cy = g.y + g.layoutParams.height / 2f + r[1] - b.top
        intoAt(page, cx, cy)?.let { return Target.Into(it) }
        val c = grid.cellAt(cx - px[0] / 2, cy - px[1] / 2, s[0], s[1])
        return Target.Home(c[0], c[1], page)
    }

    private fun putBack() {
        for (s in before) { s.i.container = s.c; s.i.col = s.col; s.i.row = s.row; s.i.page = s.page; s.i.tier = s.tier }
        centreCell = centreBefore
    }

    private var glowing: View? = null
    /** Lights up the widget or stack that the dragged one would join. */
    private fun glow(i: Item, on: Boolean) {
        val v = viewOf(i) ?: return
        if (on == (glowing === v)) return
        glowing = if (on) v else null
        v.foreground = if (on) GradientDrawable().apply { cornerRadius = dp(22f); setColor(withAlpha(ACCENT, 0x33)); setStroke(dpi(3), ACCENT) } else null
        v.animate().scaleX(if (on) 0.95f else 1f).scaleY(if (on) 0.95f else 1f).setDuration(140).start()
    }

    /** Shows how things would lie if the finger were lifted now. */
    private fun preview(t: Target) {
        for (i in store.homeItems()) if (Stacks.fits(i)) glow(i, t is Target.Into && t.i === i) else tiles[i.id]?.hot = t is Target.Into && t.i === i
        bin?.background = if (t is Target.Away) rect(0xF2C5402F.toInt(), dp(24f)) else GlassDrawable(Look(false), dp(24f), strong = true)
        for (s in 0 until Store.DOCK) dock.getChildAt(s).background = if (t is Target.Dock && t.slot == s) rect(look.press, dp(22f)) else null
        // The rest stays where it is, or the thing under the finger could move away.
        if (t is Target.Into) return
        putBack()
        val item = dragItem
        when (t) {
            is Target.Home -> {
                if (item != null) { if (item.container != "home") item.tier = 0; item.container = "home"; item.col = t.col; item.row = t.row; item.page = t.page; first(keyOf(item)) }
                else { centreCell = intArrayOf(t.col, t.row, t.page); first("centre") }
            }
            else -> if (item != null) { item.container = "drag"; first(null) }
        }
        rebuildBento(true)
        populateDock()
    }

    override fun onDragEnd(x: Float, y: Float, cancelled: Boolean) {
        if (searchSpot >= 0) {
            if (!cancelled) store.searchPos = searchSpot
            searchSpot = -1; heldSearch = false
            placeSearch()
            searchPill.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(140).start()
            return
        }
        root.removeCallbacks(turnPage); root.removeCallbacks(turnAgain); edge = 0
        waiting?.let { if (!cancelled) aim(it) }; waiting = null; root.removeCallbacks(settleTarget)
        tiles.values.forEach { it.hot = false }
        glowing?.let { it.foreground = null; it.animate().cancel(); it.scaleX = 1f; it.scaleY = 1f }; glowing = null
        val t = if (cancelled) null else target
        val from = heldFrom; val made = heldMake != null
        var what = if (dragNew) "${item0()} added" else "${item0()} moved"
        val item = dragItem
        val key = item?.let { keyOf(it) } ?: "centre"
        var remove: Item? = null
        var hideTile = false
        when {
            t is Target.Home -> {
                val cells = cellsNow()
                for (i in store.homeItems()) cells[keyOf(i)]?.let { i.col = it[0]; i.row = it[1] }
                cells["centre"]?.let { centreCell = it; store.qaCell = it }
                // Nothing on the first page was touched, so it can go on sorting itself by use.
                if (!wasArranged && item != null && t.page > 0 && before.none { it.i === item && it.c == "home" && it.page == 0 }) { store.arranged = false; bentos[0].arranged = false }
            }
            t is Target.Into && item != null -> {
                putBack()
                if (!wasArranged) { store.arranged = false; bentos[0].arranged = false }
                what = join(item, t.i)
            }
            t is Target.Dock && item != null -> {
                val was = before.firstOrNull { it.i === item }
                val there = store.dockItem(t.slot)
                putBack()
                if (there != null && there !== item) {
                    if (was?.c == "dock") there.col = was.col else { there.container = "home"; there.tier = 0; there.col = was?.col ?: -1; there.row = was?.row ?: -1; there.page = was?.page ?: shownPages().first() }
                }
                item.container = "dock"; item.col = t.slot; item.row = 0
            }
            else -> {
                putBack()
                if (dragNew) store.items.remove(item) else if (t is Target.Away) { if (item != null) remove = item else hideTile = true }
                if (!wasArranged) { store.arranged = false; bentos[0].arranged = false }
            }
        }
        for (s in 0 until Store.DOCK) dock.getChildAt(s).background = null
        val firstTime = !wasArranged && store.arranged
        bin?.let { b -> b.animate().alpha(0f).setDuration(120).withEndAction { overlay.removeView(b) }.start() }
        bin = null
        bentos.forEach { it.quick = false }
        first(if (t is Target.Home) key else null)
        val g = ghost; ghost = null
        target = null; before = emptyList(); heldItem = null; heldApp = null; heldView = null; heldCentre = false; heldMake = null; heldFrom = null
        if (from != null && item != null && remove == null && !cancelled && t != null && t !is Target.Away && (t as? Target.Into)?.i !== from) takeOut(from, "${item.pkg}/${item.cls}@${item.user}")
        fun land() {
            dragItem = null; dragCentre = false
            if (madePage && store.homeItems().none { it.page == bentos.size - 1 }) { store.pages = bentos.size - 1 }
            madePage = false
            if (hideTile) { store.qaHidden = true; what = "Quick action hidden" }
            if (remove != null) removeItem(remove)
            else if (commitRebuild(what)) { if (hideTile || t is Target.Into) undoSnack(what) }
            if (made) item?.let { History.repin(this, store, (it.pkg ?: "") to it.user) }
            if (firstTime) toast("Tiles now stay where you put them")
        }
        if (t is Target.Into && g != null) {
            // It shrinks into the tile it was dropped on.
            val at = viewOf(t.i)?.let { AppRepo.rectOf(it) }; val o = IntArray(2); root.getLocationOnScreen(o)
            land()
            if (at != null) g.animate().x(at.exactCenterX() - o[0] - g.width / 2f).y(at.exactCenterY() - o[1] - g.height / 2f).scaleX(0.2f).scaleY(0.2f).alpha(0f).setDuration(170).withEndAction { overlay.removeView(g) }.start() else overlay.removeView(g)
            return
        }
        val to = if (t is Target.Home) bentos[t.page].spotOf(key) else null
        if (g == null || to == null) { g?.let { overlay.removeView(it) }; land(); return }
        val b = gridRect((t as Target.Home).page); val r = IntArray(2); root.getLocationOnScreen(r)
        val tile = !(dragNew || before.isNotEmpty())
        g.animate().x(b.left - r[0] + to.centerX() - g.width / 2f).y(b.top - r[1] + to.centerY() - g.height / 2f)
            .scaleX(1f).scaleY(1f).setDuration(if (tile) 150 else 130).withEndAction { land(); overlay.removeView(g) }.start()
    }

    /** Moves the search bar to the place nearest to the finger. */
    private fun dragSearch(y: Float) {
        if (searchSpot < 0) searchPill.animate().alpha(0.85f).scaleX(1.05f).scaleY(1.05f).setDuration(120).start()
        val r = IntArray(2); root.getLocationOnScreen(r)
        val d = AppRepo.rectOf(dock); val g = AppRepo.rectOf(bentos[0])
        val now = when {
            wide && y + r[1] > d.top - searchPill.height -> 2
            wide && y < sysTop + dp(60f) -> 0
            wide && !stand && pager.page == 0 && fingerX < root.width / 2f && y > sysTop + dp(80f) -> 1
            wide -> if (searchSpot < 0) store.searchPos else searchSpot
            y + r[1] > d.centerY() -> 3
            y + r[1] > d.top - searchPill.height * 2.2f -> 2
            pager.page == 0 && y > sysTop + dp(80f) && y + r[1] < g.top + searchPill.height * 1.5f -> 1
            y < sysTop + dp(80f) -> 0
            else -> if (searchSpot < 0) store.searchPos else searchSpot
        }
        if (now == searchSpot) return
        if (searchSpot >= 0) root.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        searchSpot = now
        placeSearch(now)
    }

    // ---- pulling the sides of a tile

    private var frame: ResizeFrame? = null
    private var sized: Item? = null
    /** Column, row, width and height when the pull began. */
    private var sizeFrom = intArrayOf(0, 0, 1, 1)

    /** Shows the frame around a held tile or widget, over its menu. */
    private fun frameFor(item: Item) {
        val at = spotInOverlay(keyOf(item)) ?: return
        sized = item
        frame = ResizeFrame(this, look, ::pullSide, {
            menuCard?.let { overlay.removeView(it) }; menuCard = null; unveil(true)
            if (item.page == 0) { val was = store.arranged; makeOwn(); if (!was) toast("Tiles now stay where you put them") }
            val c = cellsNow()[keyOf(item)] ?: intArrayOf(item.col, item.row, item.page)
            val s = spanOf(item)
            item.col = c[0]; item.row = c[1]
            sizeFrom = intArrayOf(c[0], c[1], s[0], s[1])
            bentos.forEach { it.quick = true }
        }, {
            bentos.forEach { it.quick = false }
            commitRebuild("${labelFor(item).ifEmpty { "Widget" }} resized")
            spotInOverlay(keyOf(item))?.let { frame?.fit(it, true) }
        }).also { overlay.addView(it, FrameLayout.LayoutParams(-1, -1)); it.fit(at, false); it.alpha = 0f; it.animate().alpha(1f).setDuration(140).start() }
    }

    private fun spotInOverlay(key: String): android.graphics.RectF? {
        val page = shownPages().firstOrNull { bentos[it].spotOf(key) != null } ?: return null
        val s = bentos[page].spotOf(key) ?: return null
        val b = gridRect(page); val r = IntArray(2); overlay.getLocationOnScreen(r)
        return android.graphics.RectF(s).apply { offset((b.left - r[0]).toFloat(), (b.top - r[1]).toFloat()) }
    }

    private fun pullSide(side: Int, dx: Float, dy: Float) {
        val item = sized ?: return
        val bento = bentos[item.page.coerceIn(bentos.indices)]
        val (c0, r0, w0, h0) = sizeFrom
        val across = side == ResizeFrame.LEFT || side == ResizeFrame.RIGHT
        val steps = Math.round(if (across) dx / bento.pitchX else dy / bento.pitchY)
        var w = w0; var h = h0
        when (side) {
            ResizeFrame.RIGHT -> w = (w0 + steps).coerceIn(1, BentoView.COLS - c0)
            ResizeFrame.LEFT -> w = (w0 - steps).coerceIn(1, c0 + w0)
            ResizeFrame.BOTTOM -> h = (h0 + steps).coerceIn(1, maxOf(1, bento.rows - r0))
            else -> h = (h0 - steps).coerceIn(1, r0 + h0)
        }
        if (Stacks.fits(item)) { if (item.spanX == w && item.spanY == h) return; item.spanX = w; item.spanY = h }
        else {
            // Apps come in three sizes: 1 by 1, 2 by 1 and 2 by 2.
            val big = if (across) (if (w < 2) 0 else if (h0 == 2) 2 else 1) else if (h >= 2) 2 else if (w0 >= 2) 1 else 0
            if (item.tier == big) return
            item.tier = big
            val s = spanOf(item); w = s[0]; h = s[1]
        }
        item.col = (if (side == ResizeFrame.LEFT) c0 + w0 - w else c0).coerceIn(0, BentoView.COLS - w)
        item.row = (if (side == ResizeFrame.TOP) r0 + h0 - h else r0).coerceAtLeast(0)
        root.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        first(keyOf(item))
        rebuildBento(true)
    }

    private fun showBadges() {
        for (i in store.homeItems()) if (i.type == "app") tiles[i.id]?.badge = Badges.has(i.pkg, i.user) else if (i.type == "folder") tiles[i.id]?.badge = Folders.apps(store, drawer.model, i).any { Badges.has(it) }
        for (s in 0 until Store.DOCK) {
            val i = store.dockItem(s)
            (dock.getChildAt(s) as FrameLayout).getChildAt(1)?.visibility = if (i?.type == "app" && Badges.has(i.pkg, i.user)) View.VISIBLE else View.GONE
        }
        drawer.dotsChanged()
    }

    override fun onEmptyLongPress(x: Float, y: Float) {
        val off = store.locked
        val make = MenuEntry("Create with AI", glyph = "spark", sub = "Describe a card, folder or change", lead = true, addGlyph = "mic", addLabel = "Say it",
            add = { startActivity(MakerActivity.of(this).putExtra(MakerActivity.SPEAK, true)) }) { startActivity(MakerActivity.of(this).putExtra(MakerActivity.TYPE, true)) }
        val edits = if (off) emptyList() else listOf(make, MenuEntry.LINE,
            MenuEntry("Widgets", glyph = "widgets", away = true) { pickWidget() },
            MenuEntry("Add apps, folders or cards", glyph = "plus", into = listOf(
                MenuEntry("App", glyph = "grid", away = true) { pickApp("Add to home screen") { e -> addToHome(e) } },
                MenuEntry("Folder", glyph = "folder", away = true) { newFolder() },
                MenuEntry("Card", glyph = "note", sub = "Lists, notes, countdowns and more", away = true) { startActivity(MakerActivity.of(this)) },
                MenuEntry("Watch", glyph = "watch", sub = "Prices, rates, weather and news", away = true) { startActivity(MakerActivity.watch(this).putExtra(MakerActivity.TYPE, true)) })))
        showSheet(GlassMenu(this, look, null, edits + listOf(
            MenuEntry("Wallpaper and icons", glyph = "image", into = listOf(
                MenuEntry("Wallpaper studio", glyph = "image", away = true) { openStudio() },
                MenuEntry("Icons and names", glyph = "palette", away = true) { startActivity(Intent(this, IconsActivity::class.java)) },
                MenuEntry("Colours and glass", glyph = "layers", away = true) { openSettings(SettingsActivity.LOOK) })),
            MenuEntry("Pages", glyph = "pages", sub = if (off) null else "Order, undo and remove", away = true) { openPages() },
            MenuEntry.LINE,
            MenuEntry(if (off) "Unlock layout" else "Lock layout", glyph = "lock") { lock(!off) },
            MenuEntry("Launcher settings", glyph = "tune", away = true) { openSettings(SettingsActivity.MAIN) })) { dismissMenu() })
    }

    private fun lock(on: Boolean) {
        store.locked = on
        snack(if (on) "The layout is locked" else "The layout is unlocked", if (on) "Unlock" else "Lock") { lock(!on) }
    }

    /** True, and says why, when the layout is locked. */
    private fun blocked(): Boolean { if (store.locked) snack("The layout is locked", "Unlock") { lock(false) }; return store.locked }

    private var lastAdminAsk = 0L
    override fun onEmptyDoubleTap() {
        val svc = SleepService.instance
        if (svc != null) {
            svc.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
            return
        }
        if (Flavor.explainSleep(this)) return
        // First use: the user switches the helper on once in Accessibility settings.
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastAdminAsk < 3000) return
        lastAdminAsk = now
        Toast.makeText(this, "Turn on AI Launcher in Accessibility to enable double tap to sleep", Toast.LENGTH_LONG).show()
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }
    override fun placing() = false
    override fun onPlaceTap(x: Float, y: Float) {}

    private fun openSettings(page: String) { startActivity(SettingsActivity.of(this, page)) }

    // ------------------------------------------------------------------ ShelfDrawer.Host

    override fun onDrawerApp(e: AppEntry, v: View, at: Rect) {
        store.bumpLaunch(e.useKey)
        AppRepo.launch(this, e, v, at)
    }

    override fun onDrawerAppMenu(e: AppEntry, anchor: Rect) {
        val entries = shortcutEntries(e, null)
        entries.add(MenuEntry("Add to Home", glyph = "plus") { addToHome(e) })
        entries.add(MenuEntry("Move to shelf", glyph = "folder", sub = drawer.model.shelf(drawer.model.shelfOf(e))?.name?.let { "Now on $it" }, into = shelfEntries(e)))
        widgetsEntry(e)?.let { entries.add(it) }
        entries.add(moreEntry(besideEntry(e), iconEntry(e), MenuEntry("Hide app", glyph = "hide") { hideApp(e) }, MenuEntry.LINE, uninstallEntry(e)))
        hold(null, e, null)
        showMenu(anchor, entries, headFor(e), icon = IconCache.forApp(this, e, pal, store.themed))
    }

    private fun shelfEntries(e: AppEntry): List<MenuEntry> {
        val now = drawer.model.shelfOf(e)
        val entries = ArrayList<MenuEntry>()
        for (s in drawer.model.shelves) {
            if (s.id == ShelfModel.MOST) continue
            entries.add(MenuEntry(s.name, on = s.id == now) {
                if (s.id != now) {
                    drawer.model.moveApp(e, s.id)
                    drawer.rebuild()
                    toast("${e.label} moved to ${s.name}")
                }
            })
        }
        entries.add(MenuEntry.LINE)
        entries.add(MenuEntry("New shelf…", glyph = "plus") {
            askName("New shelf", "", "Create") { name ->
                val s = drawer.model.add(name)
                drawer.model.moveApp(e, s.id)
                drawer.rebuild()
                toast("${e.label} moved to $name")
            }
        })
        return entries
    }

    override fun onShelfMenu(ui: ShelfUi, anchor: Rect) {
        val s = ui.shelf
        val order = drawer.shownOrder()
        val at = order.indexOf(s.id)
        val entries = ArrayList<MenuEntry>()
        entries.add(MenuEntry("Rename", glyph = "note") { askName("Rename shelf", s.name, "Save") { drawer.model.rename(s.id, it); drawer.rebuild() } })
        if (at > 0) entries.add(MenuEntry("Move up", glyph = "up") { drawer.model.move(s.id, true, order); drawer.rebuild() })
        if (at in 0 until order.size - 1) entries.add(MenuEntry("Move down", glyph = "down") { drawer.model.move(s.id, false, order); drawer.rebuild() })
        entries.add(MenuEntry.LINE)
        if (s.id != ShelfModel.MOST && !store.locked) entries.add(MenuEntry("Add to Home as a folder", glyph = "folder", sub = "It keeps up with the shelf") { addFolder(s.name, Folders.ofShelf(s.id)) })
        entries.add(MenuEntry("New shelf", glyph = "plus") { onNewShelf() })
        entries.add(MenuEntry("Hide shelf", glyph = "hide") {
            drawer.model.setHidden(s.id, true); drawer.rebuild()
            snack("${s.name} is hidden. Bring it back in App drawer settings", "Undo") { drawer.model.setHidden(s.id, false); drawer.rebuild() }
        })
        entries.add(MenuEntry.LINE)
        if (s.id != ShelfModel.MOST && s.id != ShelfModel.UTILITIES) entries.add(MenuEntry("Delete shelf…", glyph = "delete", danger = true) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Delete ${s.name}?")
                .setMessage("Its apps go back to the shelves they came from, or to Utilities. No app is uninstalled.")
                .setPositiveButton("Delete") { _, _ -> drawer.model.delete(s.id); drawer.rebuild() }
                .setNegativeButton("Cancel", null)
                .show()
        })
        showMenu(anchor, entries, MenuHead(s.name, if (ui.apps.size == 1) "1 app" else "${ui.apps.size} apps", glyphPlate("grid")))
    }

    override fun onNewShelf() {
        askName("New shelf", "", "Create") { name ->
            val s = drawer.model.add(name)
            drawer.rebuild()
            drawer.goTo(s.id, false)
            toast("Long-press an app and choose Move to shelf to fill $name")
        }
    }

    private fun askName(title: String, now: String, action: String, what: String = "Shelf name", onName: (String) -> Unit) {
        val box = FrameLayout(this).apply { setPadding(dpi(24), dpi(8), dpi(24), 0) }
        val input = EditText(this).apply {
            setSingleLine(true)
            hint = what
            setText(now)
            setSelectAllOnFocus(true)
            filters = arrayOf(android.text.InputFilter.LengthFilter(24))
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        box.addView(input, FrameLayout.LayoutParams(-1, -2))
        val dialog = MaterialAlertDialogBuilder(this).setTitle(title).setView(box)
            .setPositiveButton(action) { _, _ -> input.text.toString().trim().let { if (it.isNotEmpty()) onName(it) } }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    override fun onDrawerSettings() { keepDrawer = true; openSettings(SettingsActivity.DRAWER) }

    /** Contacts are asked for once, with a short explanation. Saying no simply leaves contacts out of search. */
    override fun onSearchTapped() {
        if (store.contactsAsked || Search.canReadContacts(this)) return
        store.contactsAsked = true
        if (Flavor.explainContacts(this)) return
        MaterialAlertDialogBuilder(this)
            .setTitle("Search your contacts too?")
            .setMessage("AI Launcher can show people from your contacts next to your apps. Names are only read on this phone, while you search. If you say no, search simply leaves contacts out.")
            .setPositiveButton("Continue") { _, _ -> requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), REQ_CONTACTS) }
            .setNegativeButton("No thanks", null)
            .show()
    }

    override fun onHit(h: Hit) {
        when (h) {
            is Hit.Answer -> {
                getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText("Answer", h.copy))
                toast("Copied")
            }
            is Hit.Ask -> if (Models.connected(store).isNotEmpty()) { drawer.close(true); openAi(); ai.ask(h.query, true) } else Assistants.chosen(this, store, drawer.model)?.let { Assistants.send(this, it, h.query) }
            is Hit.App -> { store.bumpLaunch(h.e.useKey); AppRepo.launch(this, h.e, null) }
            is Hit.Shortcut -> AppRepo.startShortcut(this, h.s, content)
            is Hit.Setting -> { keepDrawer = true; h.go(this) }
            is Hit.Make -> if (h.plan.steps.all { it is Step.Change } || !blocked()) { Describe.carryOut(store, h.plan); drawer.close(true); showFresh() }
            is Hit.Look -> startActivity(WatchSetActivity.of(this, h.heard.watch, h.heard.ask, h.heard.choices))
            is Hit.Create -> startActivity(MakerActivity.of(this, h.query))
            is Hit.Do -> command(h.c)
            is Hit.Person -> launchFirst(Intent(Intent.ACTION_VIEW, h.uri))
            is Hit.Web -> {
                val q = Uri.encode(h.query)
                if (h.play) launchFirst(
                    Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=$q&c=apps")).setPackage("com.android.vending"),
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/search?q=$q&c=apps"))
                ) else launchFirst(
                    Intent(Intent.ACTION_WEB_SEARCH).setPackage(GSA).putExtra(android.app.SearchManager.QUERY, h.query),
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$q"))
                )
            }
            else -> {}
        }
    }

    override fun onDrawerProgress(p: Float) {
        val layer = if (p > 0f && p < 1f) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
        if (content.layerType != layer) content.setLayerType(layer, null)
        content.alpha = 1f - p
        content.scaleX = 1f - 0.04f * p
        content.scaleY = 1f - 0.04f * p
        val vis = if (p >= 1f) View.INVISIBLE else View.VISIBLE
        if (content.visibility != vis) content.visibility = vis
    }

    override fun onDrawerOpened() { applyBars(); if (swiped && store.swipeTypes) drawer.type(); swiped = false }
    private var swiped = false
    override fun onDrawerClosed() {
        applyBars()
        // changes that arrived while the drawer covered the home screen
        if (store.version != builtVersion) populate(false)
    }

    // ------------------------------------------------------------------ glass menus

    private var lifted: View? = null
    private var heldBy: View? = null
    private var veiled: View? = null
    private var veil: android.animation.ValueAnimator? = null
    private val screen = IntArray(2)

    /** Everything behind a menu steps back: it is dimmed and out of focus. */
    private fun veil(tap: () -> Unit): View {
        ui.removeCallbacks(snackOff); snackOff.run()
        val behind: View = if (drawer.isOpen) drawer else if (ai.isOpen) ai else if (news.isOpen) news else content
        veil?.cancel()
        if (veiled !== behind) veiled?.let { it.setRenderEffect(null); it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO }
        veiled = behind
        // A screen reader stays in the menu too.
        behind.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        val scrim = View(this).apply { setBackgroundColor(0x5C040B20); alpha = 0f; isClickable = true; setOnClickListener { tap() }; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        scrim.animate().alpha(1f).setDuration(180).start()
        if (!Feel.solid) blurTo(behind, 0f, dp(16f), if (Feel.calm) 0 else 200)
        return scrim
    }

    private fun blurTo(v: View, from: Float, to: Float, ms: Long) {
        veil?.cancel()
        veil = android.animation.ValueAnimator.ofFloat(from, to).apply {
            duration = ms
            addUpdateListener { val r = it.animatedValue as Float; v.setRenderEffect(if (r < 1f) null else android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP)) }
            start()
        }
    }

    /** Brings back what is behind. [keep] leaves the touch catcher, for the frame that is still there. */
    private fun unveil(keep: Boolean, now: Boolean = false) {
        lifted?.let { overlay.removeView(it) }; lifted = null
        if (keep) menuScrim?.setBackgroundColor(0)
        if (folderView != null) return
        veiled?.let { it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO; if (now) { veil?.cancel(); it.setRenderEffect(null) } else if (!Feel.solid) blurTo(it, dp(16f), 0f, if (Feel.calm) 0 else 140) }
        veiled = null
    }

    /**
     * Opens a menu next to [anchor]. [lift] is the thing that is held: it stays sharp, on top of what is behind. So does
     * [icon], for an app in the drawer, at the anchor itself.
     */
    private fun showMenu(anchor: Rect, entries: List<MenuEntry>, head: MenuHead?, sizes: List<SizeChoice> = emptyList(), colours: List<ColourChoice> = emptyList(), lift: View? = null, icon: Drawable? = null) {
        dismissMenu(true)
        root.held()
        // over the drawer the menu is always dark glass, whatever the wallpaper
        val look = if (drawer.isOpen || ai.isOpen || news.isOpen) Look(false) else this.look
        root.getLocationOnScreen(screen)
        val a = Rect(anchor).apply { offset(-screen[0], -screen[1]) }
        // It shrank a little under the finger.
        lift?.let { it.animate().cancel(); it.scaleX = 1f; it.scaleY = 1f }
        val shot = lift?.let { v -> pictureOf(v)?.let { b -> AppRepo.rectOf(v) to b } }
            ?: icon?.takeIf { anchor.width() > 0 && anchor.height() > 0 }?.let { d ->
                val side = min(anchor.width(), anchor.height()); val b = android.graphics.Bitmap.createBitmap(side, side, android.graphics.Bitmap.Config.ARGB_8888)
                val old = Rect(d.bounds); d.setBounds(0, 0, side, side); d.draw(android.graphics.Canvas(b)); d.bounds = old
                Rect(0, 0, side, side).apply { offset(anchor.centerX() - side / 2, anchor.centerY() - side / 2) } to b
            }
        val folder = folderView
        val scrim = if (folder == null) veil { dismissMenu() } else View(this).apply { setBackgroundColor(0x55000814); isClickable = true; setOnClickListener { dismissMenu() } }
        overlay.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        if (shot != null) lifted = ImageView(this).apply {
            setImageBitmap(shot.second); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            this@HomeActivity.overlay.addView(this, FrameLayout.LayoutParams(shot.first.width(), shot.first.height()))
            x = (shot.first.left - screen[0]).toFloat(); y = (shot.first.top - screen[1]).toFloat()
        }
        val rootW = root.width; val rootH = root.height
        val w = min(dpi(GlassMenu.WIDTH), rootW - dpi(24))
        // above the keyboard when it is open, so every row can be scrolled to
        val keyboard = root.rootWindowInsets?.getInsets(WindowInsets.Type.ime())?.bottom ?: 0
        val top = sysTop + dpi(8); val bottom = rootH - max(sysBottom, keyboard) - dpi(8)
        val gap = dpi(12)
        // Under it or above it, wherever it fits, and never over the thing itself while there is another way.
        val below = bottom - a.bottom - gap; val above = a.top - gap - top
        val beside = if (rootW >= dpi(600)) listOf(a.left - w - gap, a.right + gap).filter { it >= dpi(12) && it + w <= rootW - dpi(12) } else emptyList()
        // Where there is little room the app's own shortcuts give way first.
        val room = if (beside.isNotEmpty()) bottom - top else max(below, above)
        lateinit var card: GlassMenu
        for (n in 2 downTo 0) {
            card = GlassMenu(this, look, head, entries, sizes, colours, n) { dismissMenu() }
            card.list.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            if (card.list.measuredHeight <= room || entries.none { it.short }) break
        }
        val full = card.list.measuredHeight
        val x = if (beside.isNotEmpty()) (if (a.centerX() > rootW / 2) beside.first() else beside.last()) else (a.centerX() - w / 2).coerceIn(dpi(12), max(dpi(12), rootW - w - dpi(12)))
        // A list that opens in the menu stays on the side where the menu is.
        val side = if (beside.isNotEmpty()) 0 else if (full <= below) 1 else if (full <= above) 2 else if (max(below, above) >= dpi(260)) (if (below >= above) 1 else 2) else 0
        fun place(full: Int): Pair<Int, Int> {
            val h = min(full, when (side) { 1 -> below; 2 -> above; else -> bottom - top })
            val y = when (side) { 1 -> a.bottom + gap; 2 -> a.top - gap - h; else -> a.centerY() - h / 2 }
            return y.coerceIn(top, max(top, bottom - h)) to h
        }
        val (y, h) = place(full)
        card.place = { place(it) }; card.fade(full > h)
        overlay.addView(card, FrameLayout.LayoutParams(w, h))
        card.x = x.toFloat(); card.y = y.toFloat()
        card.enter(a.exactCenterX() - x, a.exactCenterY() - y)
        heldBy = lift
        menuCard = card; menuScrim = scrim
    }

    /** The sheet for an empty spot, at the bottom where a thumb is. */
    private fun showSheet(v: View) {
        dismissMenu(true)
        val scrim = veil { dismissMenu() }
        overlay.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        val low = sysBottom + dpi(14)
        if (v is GlassMenu) {
            val w = min(root.width - dpi(24), dpi(420))
            v.list.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            fun place(full: Int): Pair<Int, Int> { val h = min(full, root.height - sysTop - low - dpi(8)); return root.height - low - h to h }
            val full = v.list.measuredHeight; val (y, h) = place(full)
            v.place = { place(it) }; v.fade(full > h)
            // Its place is a margin, so that the way it moves in is free.
            overlay.addView(v, FrameLayout.LayoutParams(w, h, Gravity.CENTER_HORIZONTAL).apply { topMargin = y })
            v.rise()
        } else overlay.addView(v, FrameLayout.LayoutParams(min(root.width - dpi(24), dpi(420)), -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = low })
        (v as? StackSheet)?.enter()
        heldBy = null
        menuCard = v; menuScrim = scrim
    }

    private fun dismissMenu(now: Boolean = false) {
        val card = menuCard; val scrim = menuScrim
        val f = frame
        menuCard = null; menuScrim = null; frame = null; sized = null
        f?.let { overlay.removeView(it) }
        if (card == null && scrim == null) return
        for (v in listOfNotNull(card, scrim)) if (now) overlay.removeView(v) else {
            v.isClickable = false; v.setOnClickListener(null)
            v.animate().alpha(0f).setStartDelay(0).setDuration(if (Feel.calm) 0 else Feel.MENU_OUT).withEndAction { overlay.removeView(v) }.apply { if (v is GlassMenu && !Feel.calm) scaleX(0.96f).scaleY(0.96f) }.start()
        }
        unveil(false, now)
        // A screen reader goes back to what was held.
        heldBy?.let { v -> heldBy = null; if (!now) v.postDelayed({ v.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }, 200) }
    }

    /** The app at the top of its menu, with what it was used for today. */
    private fun headFor(e: AppEntry, icon: Drawable? = null): MenuHead {
        val use = e.home ?: Rank.usageText(this, store, e.pkg).let { if (it.isEmpty() || it.startsWith("0")) null else if (Rank.hasUsageAccess(this)) "$it today" else it }
        return MenuHead(e.label, use, icon ?: IconCache.forApp(this, e, pal, store.themed)) { AppRepo.appInfo(this, e) }
    }

    /** A line drawing on a round plate, for the top of a menu that isn't about an app. */
    private fun glyphPlate(glyph: String): Drawable {
        val l = if (drawer.isOpen || ai.isOpen || news.isOpen) Look(false) else look
        return android.graphics.drawable.LayerDrawable(arrayOf(rect(l.part(), dp(14f)), android.graphics.drawable.InsetDrawable(Glyph(glyph, l.text), 0.25f)))
    }

    // ---- saying what happened, and taking it back

    private var snack: View? = null
    private val snackOff = Runnable { snack?.let { v -> snack = null; v.animate().alpha(0f).translationY(dp(20f)).setDuration(160).withEndAction { root.removeView(v) }.start() } }

    /** [over] is what the note should stand above, so it doesn't cover it. [stay] is how long it is there, in ms. */
    fun snack(s: String, action: String, over: View? = null, stay: Int = 4500, tap: () -> Unit) {
        ui.removeCallbacks(snackOff)
        snack?.let { root.removeView(it) }
        val v = Snack(this, s, action) { ui.removeCallbacks(snackOff); snackOff.run(); tap() }
        snack = v
        val low = root.rootWindowInsets?.getInsets(WindowInsets.Type.ime())?.bottom ?: 0
        root.addView(v, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = max(low, sysBottom + (if (drawer.isOpen) 0 else dpi(74))) + dpi(14)
            if (over != null) { val a = IntArray(2); val r = IntArray(2); over.getLocationInWindow(a); root.getLocationInWindow(r); bottomMargin = r[1] + root.height - a[1] + dpi(10); leftMargin = a[0] + over.width / 2 - r[0] - root.width / 2 } })
        v.alpha = 0f; v.translationY = dp(24f)
        v.animate().alpha(1f).translationY(0f).setDuration(220).setInterpolator(Feel.ENTER).start()
        ui.postDelayed(snackOff, getSystemService(android.view.accessibility.AccessibilityManager::class.java).getRecommendedTimeoutMillis(stay, 6).toLong())
    }

    private fun undoSnack(what: String) = snack(what, "Undo") { undo() }

    private fun undo(say: Boolean = true) {
        val what = History.undo(this, store) ?: return
        applySettings(); populate(true)
        if (wide) board.showAll()
        if (say) snack("Undone: $what", "Redo") { redo() }
    }

    private fun redo() {
        val what = History.redo(this, store) ?: return
        applySettings(); populate(true)
        if (wide) board.showAll()
        snack("Done again: $what", "Undo") { undo() }
    }

    /** Shows what a sentence just brought about. */
    private fun showFresh() {
        applySettings(); drawer.syncSettings()
        if (store.version != builtVersion) populate(true)
        placeNew()
        History.fresh?.let { History.fresh = null; undoSnack(it) }
    }

    private fun item0() = dragItem?.let { labelFor(it) }?.ifEmpty { null } ?: "Tile"

    /** The app's own shortcuts. The plus puts one on the home screen, and so does holding it and dragging it there. */
    private fun shortcutEntries(e: AppEntry, v: View?): ArrayList<MenuEntry> {
        val out = ArrayList<MenuEntry>()
        for (s in AppRepo.shortcuts(this, e.pkg, e.user)) {
            val make = { Item(store.nextId(), "shortcut", "home", -1, -1).apply { pkg = e.pkg; sid = s.id; user = e.serial; label = (s.shortLabel ?: s.longLabel)?.toString() ?: e.label } }
            val add = {
                if (store.items.any { it.type == "shortcut" && it.pkg == e.pkg && it.sid == s.id && it.user == e.serial }) toast("Already on the home screen")
                else { val it = make().apply { page = pageFor(1, 1) }; store.items.add(it); commitRebuild("${it.label} added"); History.repin(this, store, e.pkg to e.serial); if (drawer.isOpen) drawer.close(true); showPage(it.page) }
            }
            out.add(MenuEntry(s.shortLabel?.toString() ?: s.id, readable(AppRepo.shortcutIcon(this, s)), short = true, add = if (store.locked) null else add, hold = { _: View -> hold(null, null, null); if (!store.locked) heldMake = make }) { AppRepo.startShortcut(this, s, v ?: content) })
        }
        if (out.isNotEmpty()) out.add(MenuEntry.LINE)
        return out
    }

    /** Shortcut icons that would vanish on the menu glass (black glyphs on dark, white on light) get a contrasting plate. */
    private fun readable(d: Drawable?): Drawable? {
        if (d == null) return null
        val dark = drawer.isOpen || !look.light
        val n = 24
        val b = android.graphics.Bitmap.createBitmap(n, n, android.graphics.Bitmap.Config.ARGB_8888)
        val old = Rect(d.bounds)
        d.setBounds(0, 0, n, n); d.draw(android.graphics.Canvas(b)); d.bounds = old
        val px = IntArray(n * n); b.getPixels(px, 0, n, 0, 0, n, n)
        val seen = px.filter { Color.alpha(it) > 128 }
        if (seen.isEmpty()) return d
        // enough pixels of its own that stand out from the menu: leave it alone
        val clear = seen.count { val l = Color.luminance(it); if (dark) l > 0.12f else l < 0.6f }
        if (clear > seen.size * 0.15f) return d
        val plate = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (dark) 0xFFF2F2F4.toInt() else 0xFF3A3A40.toInt()) }
        return android.graphics.drawable.LayerDrawable(arrayOf(plate, android.graphics.drawable.InsetDrawable(d, 0.17f)))
    }

    /** Null for system apps, which can't be uninstalled. */
    private fun uninstallEntry(e: AppEntry): MenuEntry? {
        if (e.info.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0) return null
        return MenuEntry("Uninstall…", glyph = "delete", danger = true) {
            launchFirst(Intent(Intent.ACTION_DELETE, Uri.fromParts("package", e.pkg, null)).putExtra(Intent.EXTRA_USER, e.user))
        }
    }

    /** Null when the app has no widgets. */
    private fun widgetsEntry(e: AppEntry): MenuEntry? {
        val any = try { awm.getInstalledProvidersForPackage(e.pkg, e.user).isNotEmpty() } catch (_: Exception) { false }
        return if (any) MenuEntry("Widgets", glyph = "widgets", away = true) { pickWidget(e) } else null
    }

    private fun iconEntry(e: AppEntry) = MenuEntry("Icon and name", glyph = "palette", away = true) { startActivity(IconsActivity.of(this, e.key)) }

    /** What is needed less often, in a list of its own. Uninstalling is only ever there. */
    private fun moreEntry(vararg all: MenuEntry?) = MenuEntry("More actions", glyph = "more", into = all.filterNotNull())

    /** While the layout is locked this stands where the sizes and the changes would be. */
    private fun unlockEntry() = MenuEntry("Unlock layout", glyph = "lock", sub = "To move, resize or remove things") { lock(false) }

    private fun hideApp(e: AppEntry, item: Item? = null) {
        store.setHidden(e.key, true)
        val on = item != null && item in store.items
        if (on) { dropItem(item!!); commitRebuild("${e.label} hidden") }
        drawer.rebuild()
        snack("${e.label} is hidden. Bring it back in App drawer settings", "Undo") { store.setHidden(e.key, false); if (on) undo(false); drawer.rebuild() }
    }

    private fun homeMenu(item: Item, v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val e = if (item.type == "app") AppRepo.find(item.pkg, item.cls, item.user) else null
        val off = store.locked
        val entries = if (e != null) shortcutEntries(e, v) else ArrayList()
        if (item.type == "folder") {
            entries.add(MenuEntry("Rename", glyph = "note") { renameFolder(item) })
            if (Folders.shelf(item) == null) entries.add(MenuEntry("Add apps", glyph = "plus", away = true) { fillFolder(item) })
        }
        entries.add(if (off) unlockEntry() else MenuEntry.SIZES)
        if (item.type == "folder" && !off) entries.add(MenuEntry("Take folder apart", glyph = "grid", sub = "Its apps go on the home screen") { unpack(item) })
        if (e != null) {
            widgetsEntry(e)?.let { entries.add(it) }
            entries.add(moreEntry(besideEntry(e),
                // Android only lets the owner's own profile be opened this way.
                if (e.work) null else MenuEntry("Notification settings", glyph = "bell", away = true) {
                    launchFirst(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, e.pkg))
                },
                iconEntry(e), if (off) null else MenuEntry("Hide app", glyph = "hide") { hideApp(e, item) }, MenuEntry.LINE, uninstallEntry(e)))
        }
        if (!off) { entries.add(MenuEntry.LINE); entries.add(MenuEntry("Remove from Home", glyph = "remove") { removeItem(item) }) }
        val own = store.own(item.page)
        fun size(label: String, tier: Int?, w: Int, h: Int) = SizeChoice(label, w, h, if (own || item.type != "app") item.tier == tier else if (tier == null) !item.pinned else item.pinned && item.tier == tier) {
            if (item.type == "app") pinSize(item, tier) else { item.tier = tier ?: 0; item.base = item.tier; first(keyOf(item)); if (commitRebuild("${labelFor(item)} resized")) undoSnack("${labelFor(item)} resized") }
        }
        val sizes = if (off) emptyList() else listOfNotNull(size("Small", 0, 1, 1), size("Medium", 1, 2, 1), size("Big", 2, 2, 2), if (own || item.type != "app") null else size("By use", null, 0, 0))
        hold(item, null, v)
        val head = when {
            e != null -> headFor(e)
            item.type == "folder" -> Folders.apps(store, drawer.model, item).size.let { n -> MenuHead(labelFor(item), if (n == 1) "1 app" else "$n apps", iconFor(item)) }
            else -> MenuHead(labelFor(item).ifEmpty { "Shortcut" }, AppRepo.apps.firstOrNull { it.pkg == item.pkg }?.label?.takeIf { item.type == "shortcut" }, iconFor(item))
        }
        // Room for the knobs on the frame
        showMenu(AppRepo.rectOf(v).apply { inset(-dpi(8), -dpi(8)) }, entries, head, sizes, lift = v)
        if (!off) frameFor(item)
    }

    private fun dockMenu(item: Item, slot: Int, v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val e = if (item.type == "app") AppRepo.find(item.pkg, item.cls, item.user) else null
        val off = store.locked
        val entries = if (e != null) shortcutEntries(e, v) else ArrayList()
        if (item.type == "folder") {
            entries.add(MenuEntry("Rename", glyph = "note") { renameFolder(item) })
            if (Folders.shelf(item) == null) entries.add(MenuEntry("Add apps", glyph = "plus", away = true) { fillFolder(item) })
        }
        entries.add(if (off) unlockEntry() else MenuEntry("Replace", glyph = "swap", away = true) { pickApp("Replace in dock") { r -> store.items.remove(item); placeApp(r, "dock", slot) } })
        if (e != null) {
            widgetsEntry(e)?.let { entries.add(it) }
            entries.add(moreEntry(besideEntry(e), iconEntry(e), MenuEntry.LINE, uninstallEntry(e)))
        }
        if (!off) { entries.add(MenuEntry.LINE); entries.add(MenuEntry("Remove from dock", glyph = "remove") { removeItem(item) }) }
        hold(item, null, v)
        showMenu(AppRepo.rectOf(v), entries, if (e != null) headFor(e) else MenuHead(labelFor(item).ifEmpty { "Dock" }, null, iconFor(item)), lift = v)
    }

    /** Sizes to choose from without pulling the frame. */
    private fun boxSizes(item: Item, all: List<Pair<Int, Int>>) = if (store.locked) emptyList() else all.map { (w, h) ->
        SizeChoice("$w × $h", w, h, item.spanX == w && item.spanY == h) { item.spanX = w; item.spanY = h; first(keyOf(item)); "${labelFor(item).ifEmpty { "Widget" }} resized".let { if (commitRebuild(it)) undoSnack(it) } }
    }

    private fun widgetMenu(item: Item, v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val info = awm.getAppWidgetInfo(item.widgetId)
        val app = AppRepo.apps.firstOrNull { it.pkg == item.pkg && it.serial == item.user } ?: AppRepo.apps.firstOrNull { it.pkg == item.pkg }
        val entries = ArrayList<MenuEntry>()
        if (info?.configure != null && info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_RECONFIGURABLE != 0) entries.add(MenuEntry("Configure", glyph = "tune", away = true) {
            try { host.startAppWidgetConfigureActivityForResult(this, item.widgetId, 0, REQ_AGAIN, null) } catch (_: Exception) { toast("This widget can't be set up again") }
        })
        if (app != null) entries.add(MenuEntry("Open ${app.label}", glyph = "open-app") { store.bumpLaunch(app.useKey); AppRepo.launch(this, app, v) })
        entries.add(if (store.locked) unlockEntry() else MenuEntry.SIZES)
        if (!store.locked) entries.add(MenuEntry("Stack widgets and cards", glyph = "layers") { openStack(item) })
        if (app != null) entries.add(MenuEntry("More from ${app.label}", glyph = "widgets", away = true) { pickWidget(app) })
        if (!store.locked) { entries.add(MenuEntry.LINE); entries.add(MenuEntry("Remove from Home", glyph = "remove") { removeItem(item) }) }
        hold(item, null, v)
        showMenu(AppRepo.rectOf(v).apply { inset(-dpi(8), -dpi(8)) }, entries,
            MenuHead(try { info?.loadLabel(packageManager) } catch (_: Exception) { null } ?: app?.label ?: "Widget", if (store.locked) app?.label else "Pull the sides for any size", app?.let { IconCache.forApp(this, it, pal, store.themed) } ?: glyphPlate("widgets")) ,
            boxSizes(item, listOf(2 to 2, 3 to 2, 4 to 2, 6 to 2, 6 to 3)), lift = v)
        if (!store.locked) frameFor(item)
    }

    // ---- cards

    private val cardHost = object : CardView.Host {
        override fun onCardTap(v: CardView, spec: CardSpec) {
            val item = v.tag as? Item ?: return
            when (spec.kind) {
                CardKind.PROMPT -> askAi(spec.text)
                CardKind.WEATHER, CardKind.TODAY -> openWeather()
                CardKind.CLOCKS -> openClockAlarms()
                CardKind.RATES -> openRatesConverter()
                CardKind.WATCH -> startActivity(WatchActivity.of(this@HomeActivity, spec.text))
                else -> startActivity(MakerActivity.edit(this@HomeActivity, item.id))
            }
        }
        override fun onCardChanged(v: CardView, spec: CardSpec) {
            val item = v.tag as? Item ?: return
            val was = item.data
            item.data = spec.toJson()
            History.amend(was, item.data)
            val same = store.version == builtVersion
            store.save()
            if (same) { builtVersion = store.version; History.settle(store) }
        }
    }

    /** Asks on the AI page with the user's own key, or in the assistant they use. */
    fun askAi(q: String) {
        if (Models.connected(store).isNotEmpty()) { openAi(); ai.ask(q, true) }
        else Assistants.chosen(this, store, drawer.model)?.let { Assistants.send(this, it, q) } ?: openAi().also { ai.put(q) }
    }

    private fun cardMenu(item: Item, v: CardView) {
        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val spec = CardSpec.from(item.data) ?: return
        val entries = ArrayList<MenuEntry>()
        if (spec.kind == CardKind.WATCH) entries.addAll(watchEntries(spec)) else {
            entries.add(MenuEntry("Edit", glyph = "note", away = true) { startActivity(MakerActivity.edit(this, item.id)) })
            entries.add(MenuEntry("Refine with AI", glyph = "spark", away = true) { startActivity(MakerActivity.edit(this, item.id).putExtra(MakerActivity.TYPE, true)) })
        }
        if (spec.kind == CardKind.LIST && spec.items.any { it.second }) entries.add(MenuEntry("Clear what is done", glyph = "check") { spec.items = spec.items.filter { !it.second }; item.data = spec.toJson(); if (commitRebuild("Done items cleared")) undoSnack("Done items cleared") })
        entries.add(if (store.locked) unlockEntry() else MenuEntry.SIZES)
        val text = when (spec.kind) { CardKind.LIST -> spec.items.joinToString("\n") { (if (it.second) "☑ " else "☐ ") + it.first }; CardKind.NOTE -> spec.text; else -> null }
        if (text != null) entries.add(MenuEntry("Share", glyph = "share", away = true) { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)) })
        if (!store.locked) {
            entries.add(MenuEntry("Stack widgets and cards", glyph = "layers") { openStack(item) })
            entries.add(MenuEntry.LINE); entries.add(MenuEntry("Remove from Home", glyph = "remove") { removeItem(item) })
        }
        hold(item, null, v)
        showMenu(AppRepo.rectOf(v).apply { inset(-dpi(8), -dpi(8)) }, entries, MenuHead(spec.name(), if (spec.title.isBlank()) "Card" else spec.kind.title, glyphPlate(spec.kind.glyph)),
            boxSizes(item, if (spec.kind.sy == 1) listOf(2 to 1, 3 to 1, 6 to 1, 2 to 2) else listOf(3 to 1, 2 to 2, 3 to 2, 3 to 3, 6 to 2)),
            CARD_COLOURS.mapIndexed { i, (c, n) -> ColourChoice(c, n, spec.colour == i) { spec.colour = i; item.data = spec.toJson(); commitRebuild("Colour changed") } }, lift = v)
        if (!store.locked) frameFor(item)
    }

    /** A watch is more than its card: taking the card away leaves the watch as it is. */
    private fun watchEntries(spec: CardSpec): List<MenuEntry> {
        val w = Watches.find(store, spec.text) ?: return listOf(MenuEntry("All watches", glyph = "watch", away = true) { startActivity(WatchActivity.of(this)) })
        fun work(f: (Context) -> String?) { val app = applicationContext; Thread { val s = try { f(app) } catch (_: Exception) { "That didn't work" }; if (s != null) ui.post { toast(s) } }.start() }
        return listOf(MenuEntry("Open watch", glyph = "watch", away = true) { startActivity(WatchActivity.of(this, w.id)) },
            if (w.live) MenuEntry("Look now", glyph = "refresh") { work { WatchRun.go(it, listOf(w.id)) } } else MenuEntry("Go on watching", glyph = "play") { work { Watches.pause(it, listOf(w.id), false); WatchRun.go(it, listOf(w.id)) } },
            MenuEntry("Change", glyph = "note", away = true) { startActivity(WatchSetActivity.edit(this, w.id)) }) +
            if (w.live) listOf(MenuEntry("Pause", glyph = "pause") { work { Watches.pause(it, listOf(w.id), true); null } }) else emptyList()
    }

    // ---- stacks

    private fun stackMenu(item: Item, kid: Item, v: StackView) {
        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val off = store.locked
        val entries = ArrayList<MenuEntry>()
        if (!off) entries.add(MenuEntry("Edit stack", glyph = "layers") { openStack(item) })
        val spec = if (kid.type == "card") CardSpec.from(kid.data) else null
        val app = if (kid.type == "widget") AppRepo.apps.firstOrNull { it.pkg == kid.pkg && it.serial == kid.user } ?: AppRepo.apps.firstOrNull { it.pkg == kid.pkg } else null
        if (spec?.kind == CardKind.WATCH) entries.addAll(watchEntries(spec))
        else if (spec != null) entries.add(MenuEntry("Edit card", glyph = "note", away = true) { startActivity(MakerActivity.edit(this, kid.id)) })
        else {
            val info = awm.getAppWidgetInfo(kid.widgetId)
            if (info?.configure != null && info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_RECONFIGURABLE != 0) entries.add(MenuEntry("Configure widget", glyph = "tune", away = true) {
                try { host.startAppWidgetConfigureActivityForResult(this, kid.widgetId, 0, REQ_AGAIN, null) } catch (_: Exception) { toast("This widget can't be set up again") }
            })
            if (app != null) entries.add(MenuEntry("Open ${app.label}", glyph = "open-app") { store.bumpLaunch(app.useKey); AppRepo.launch(this, app, v) })
        }
        if (!off) {
            entries.add(MenuEntry.SIZES)
            entries.add(moreEntry(MenuEntry("Take ${labelFor(kid)} out", glyph = "up", sub = "It gets its own place on the page") { takeFromStack(item, kid) },
                MenuEntry("Remove ${labelFor(kid)}", glyph = "remove") { deleteFromStack(item, kid) },
                MenuEntry("Take stack apart", glyph = "grid", sub = "Everything gets its own place again") { unstack(item) }))
            entries.add(MenuEntry.LINE); entries.add(MenuEntry("Remove stack from Home", glyph = "remove") { removeItem(item) })
        } else entries.add(unlockEntry())
        hold(item, null, v)
        showMenu(AppRepo.rectOf(v).apply { inset(-dpi(8), -dpi(8)) }, entries, MenuHead(labelFor(kid), "${item.kids.indexOf(kid) + 1} of ${item.kids.size} in this stack", partIcon(kid)),
            boxSizes(item, listOf(2 to 2, 3 to 2, 4 to 2, 6 to 2, 6 to 3)), lift = v)
        if (!off) frameFor(item)
    }

    private fun partIcon(i: Item): Drawable = when (i.type) {
        "card" -> glyphPlate(CardSpec.from(i.data)?.kind?.glyph ?: "note")
        "widget" -> (AppRepo.apps.firstOrNull { it.pkg == i.pkg && it.serial == i.user } ?: AppRepo.apps.firstOrNull { it.pkg == i.pkg })?.let { IconCache.forApp(this, it, pal, store.themed) } ?: glyphPlate("widgets")
        else -> glyphPlate("pages")
    }

    private fun partAbout(i: Item): String = when (i.type) {
        "card" -> CardSpec.from(i.data)?.kind?.let { "${it.title} card" } ?: "Card"
        "widget" -> AppRepo.apps.firstOrNull { it.pkg == i.pkg }?.let { "${it.label} widget" } ?: "Widget"
        else -> i.kids.joinToString { labelFor(it) }
    }

    private fun openStack(item: Item) = showSheet(StackSheet(this, look, item, object : StackSheet.Host {
        override fun name(i: Item) = labelFor(i)
        override fun about(i: Item) = partAbout(i)
        override fun icon(i: Item) = partIcon(i)
        override fun show(i: Item) { Stacks.show(store, item.id, i.id, true); dismissMenu(); stacks[item.id]?.turnTo(i.id) }
        override fun order(ids: List<Long>) {
            if (item.kids.map { it.id } == ids) return
            // What is on top stays on top.
            Stacks.show(store, item.id, Stacks.current(store, item), true)
            item.kids.sortBy { ids.indexOf(it.id) }
            commitRebuild("Stack reordered")
        }
        override fun takeOut(i: Item) { dismissMenu(); takeFromStack(item, i) }
        override fun delete(i: Item) { dismissMenu(); deleteFromStack(item, i) }
        override fun smart(on: Boolean) { item.smart = on; commitRebuild("Smart order ${if (on) "on" else "off"}") }
        override fun addWidget() { dismissMenu(); pickWidget(null, item) }
        override fun addCard() { dismissMenu(); startActivity(MakerActivity.of(this@HomeActivity).putExtra(MakerActivity.INTO, item.id)) }
        override fun addFromHome() { dismissMenu(); stackFromHome(item) }
    }))

    private fun stackFromHome(item: Item) {
        val all = store.homeItems().filter { it !== item && Stacks.fits(it) }
        if (all.isEmpty()) { toast("There are no other widgets or cards on the home screen"); return }
        showPicker(this, pal, "Move into this stack", all.map { PickRow("${it.id}", labelFor(it), partAbout(it), partIcon(it)) }, true, emptySet(), "Stack") { sel ->
            val from = all.filter { "${it.id}" in sel }.map { it.page }.toSet()
            var at = item; var n = 0
            for (i in all) if ("${i.id}" in sel && Stacks.roomFor(at, i)) { val top = Stacks.parts(i).first().id; at = Stacks.put(store.items, at, i) { store.nextId() }; Stacks.show(store, at.id, top, true); n++ }
            if (n == 0) return@showPicker
            // A page that only had what moved in here goes with it.
            while (store.pages > 1 && store.pages - 1 in from && store.homeItems().none { it.page == store.pages - 1 }) store.pages--
            if (n < sel.size) toast("A stack holds up to ${Stacks.MOST}")
            if (commitRebuild("Stacked")) undoSnack("Stacked")
        }
    }

    /** Things that left a stack look for a place of their own. */
    private fun settleOut(out: List<Item>, what: String) {
        for (i in out) { i.container = "home"; i.col = -1; i.row = -1; i.page = -1; store.items.add(i) }
        first(null)
        if (commitRebuild(what)) { placeNew(); undoSnack(what) }
    }

    private fun takeFromStack(item: Item, kid: Item) { Stacks.drop(store.items, item, kid); settleOut(listOf(kid), "${labelFor(kid)} taken out") }

    private fun deleteFromStack(item: Item, kid: Item) {
        val n = labelFor(kid)
        Stacks.drop(store.items, item, kid)
        if (commitRebuild("$n removed")) undoSnack("$n removed")
    }

    private fun unstack(item: Item) {
        val out = item.kids.drop(1)
        for (k in out) Stacks.drop(store.items, item, k)
        settleOut(out, "Stack taken apart")
    }

    // ---- folders

    private var folderView: FolderPanel? = null
    private var folderItem: Item? = null

    /** A folder's icons and what they do on its tile. */
    private fun dress(item: Item, tile: TileView) {
        val apps = Folders.apps(store, drawer.model, item)
        val icons = apps.map { IconCache.forApp(this, it, pal, store.themed) }
        tile.folder = true
        // With more than four apps the last place shows that there is more, and opens the folder.
        tile.minis = if (icons.size > 4) icons.take(3) + Folders.icon(icons.drop(3), look) else icons
        tile.icon = Folders.icon(icons.take(4), look)
        tile.badge = apps.any { Badges.has(it) }
        tile.onMini = { i -> if (i == 3 && apps.size > 4) openFolder(item, tile) else apps.getOrNull(i)?.let { store.bumpLaunch(it.useKey); AppRepo.launch(this, it, tile) } }
        tile.contentDescription = "${labelFor(item)}, folder, ${if (apps.size == 1) "1 app" else "${apps.size} apps"}"
    }

    private fun openFolder(item: Item, v: View) {
        closeFolder(true)
        val apps = Folders.apps(store, drawer.model, item)
        val from = AppRepo.rectOf(v); root.getLocationOnScreen(screen); from.offset(-screen[0], -screen[1])
        val scrim = veil { closeFolder() }
        val rows = ((root.height - sysTop - sysBottom - dpi(180)) / dpi(88)).coerceIn(2, 5)
        val p = FolderPanel(this, item, apps, labelFor(item), look, rows, object : FolderPanel.Host {
            override fun openApp(e: AppEntry, v: View) { onDrawerApp(e, v, (v as AppCell).iconRect()) }
            override fun holdApp(e: AppEntry, v: View) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                val entries = shortcutEntries(e, v)
                if (!store.locked && Folders.shelf(item) == null) entries.add(MenuEntry("Take out of folder", glyph = "remove") { takeOut(item, e.key); commitRebuild("${e.label} taken out"); openAgain(item); undoSnack("${e.label} taken out") })
                widgetsEntry(e)?.let { entries.add(it) }
                entries.add(moreEntry(besideEntry(e), iconEntry(e), MenuEntry.LINE, uninstallEntry(e)))
                hold(null, e, null); heldFrom = item.takeIf { Folders.shelf(it) == null }
                val r = (v as AppCell).iconRect(); val o = AppRepo.rectOf(v)
                showMenu(r.apply { offset(o.left, o.top) }, entries, headFor(e))
            }
            override fun rename() = renameFolder(item)
            override fun addApps() = fillFolder(item)
        })
        folderScrim = scrim
        overlay.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        val w = min(root.width - dpi(32), dpi(380))
        p.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        overlay.addView(p, FrameLayout.LayoutParams(w, -2).apply {
            leftMargin = (from.centerX() - w / 2).coerceIn(dpi(16), max(dpi(16), root.width - w - dpi(16)))
            topMargin = (from.centerY() - p.measuredHeight / 2).coerceIn(sysTop + dpi(12), max(sysTop + dpi(12), root.height - sysBottom - p.measuredHeight - dpi(16)))
        })
        folderView = p; folderItem = item
        p.enter(from)
    }

    private var folderScrim: View? = null

    private fun closeFolder(now: Boolean = false) {
        val p = folderView ?: return
        val s = folderScrim
        folderView = null; folderScrim = null; folderItem = null
        for (v in listOfNotNull(p, s)) if (now) overlay.removeView(v) else {
            v.isClickable = false; v.setOnClickListener(null)
            v.animate().alpha(0f).setDuration(120).apply { if (v === p) { scaleX(0.8f); scaleY(0.8f) } }.withEndAction { overlay.removeView(v) }.start()
        }
        unveil(false, now)
    }

    private fun openAgain(item: Item) { if (folderView != null) { closeFolder(true); (tiles[item.id] ?: dockView(item))?.let { if (item in store.items) openFolder(item, it) } } }
    private fun dockView(item: Item): View? = if (item.container == "dock") dock.getChildAt(item.col) else null

    private fun renameFolder(item: Item) = askName("Name this folder", labelFor(item), "Save", "Folder name") { item.label = it; for (s in 0 until Store.DOCK) dock.getChildAt(s).tag = null; commitRebuild("Folder renamed"); openAgain(item) }

    private fun fillFolder(item: Item) {
        val now = Folders.keys(item).toSet()
        pickApps("Apps in ${labelFor(item)}", now) { keys ->
            if (keys.isEmpty()) removeItem(item) else { item.data = Folders.of(keys); for (s in 0 until Store.DOCK) dock.getChildAt(s).tag = null; commitRebuild("Folder changed"); openAgain(item) }
        }
    }

    private fun pickApps(title: String, on: Set<String>, done: (List<String>) -> Unit) {
        // What is in it already comes first.
        val rows = appRows(AppRepo.visible(store).sortedBy { it.key !in on })
        showPicker(this, pal, title, rows, true, on) { done(it) }
    }

    private fun newFolder() = pickApps("Apps for the folder", emptySet()) { keys ->
        if (keys.isNotEmpty()) addFolder(Folders.nameFor(drawer.model, keys.mapNotNull { AppRepo.findByKey(it) }), Folders.of(keys))
    }

    private fun addFolder(name: String, data: String) {
        val it = Item(store.nextId(), "folder", "home", -1, -1).apply { label = name; this.data = data; tier = 2; base = 2; page = pageFor(2, 2) }
        store.items.add(it)
        commitRebuild("$name added")
        if (drawer.isOpen) drawer.close(true)
        showPage(it.page); undoSnack("$name added")
    }

    /** Puts [app] into the folder [at], or makes a folder of the two. Widgets and cards make a stack. Says what happened. */
    private fun join(app: Item, at: Item): String {
        if (Stacks.fits(app)) {
            val top = if (app.type == "stack") Stacks.current(store, app) else app.id
            val s = Stacks.put(store.items, at, app) { store.nextId() }
            Stacks.show(store, s.id, top, true)
            return if (at === s) "Added to the stack" else "Stack made"
        }
        val key = "${app.pkg}/${app.cls}@${app.user}"
        val e = Folders.entry(key)
        store.items.remove(app)
        if (at.type == "folder") {
            val shelf = Folders.shelf(at)
            if (shelf != null) { e?.let { drawer.model.moveApp(it, shelf); drawer.rebuild() } }
            else at.data = Folders.of((Folders.keys(at) + (e?.key ?: key)).distinct())
            return "${e?.label ?: "App"} moved to ${labelFor(at)}"
        }
        val other = "${at.pkg}/${at.cls}@${at.user}"
        val name = Folders.nameFor(drawer.model, listOfNotNull(Folders.entry(other), e))
        val i = store.items.indexOf(at)
        store.items[i] = Item(store.nextId(), "folder", at.container, at.col, at.row).apply { page = at.page; tier = at.tier; base = at.tier; label = name; data = Folders.of(listOf(other, key).distinct()) }
        return "$name folder made"
    }

    private fun takeOut(from: Item, key: String) {
        val rest = Folders.keys(from).filter { it != key && Folders.entry(it)?.key != key }
        for (s in 0 until Store.DOCK) dock.getChildAt(s).tag = null
        if (rest.isEmpty()) { store.items.remove(from); return }
        from.data = Folders.of(rest)
    }

    private fun unpack(item: Item) {
        val apps = Folders.apps(store, drawer.model, item)
        store.items.remove(item)
        // The first app takes the folder's place, the others the first free ones
        val new = apps.filter { e -> store.homeItems().none { it.type == "app" && it.pkg == e.pkg && it.cls == e.cls && it.user == e.serial } }
        for ((n, e) in new.withIndex())
            store.items.add(Item(store.nextId(), "app", "home", if (n == 0) item.col else -1, if (n == 0) item.row else -1).apply { pkg = e.pkg; cls = e.cls; user = e.serial; page = item.page.coerceAtLeast(0) })
        if (commitRebuild("${item.label ?: "Folder"} taken apart")) undoSnack("${item.label ?: "Folder"} taken apart")
    }

    // ---- shortcuts on big tiles

    private fun loadTileActions() {
        val big = store.homeItems().filter { it.type == "app" && it.tier == 2 }
        val todo = big.mapNotNull { i -> AppRepo.find(i.pkg, i.cls, i.user)?.let { i to it } }
        worker.execute {
            val got = todo.map { (i, e) -> Triple(i, e, AppRepo.shortcuts(this, e.pkg, e.user).take(3).map { it to AppRepo.shortcutIcon(this, it) }.filter { it.second != null }) }
            ui.post {
                if (isDestroyed || !store.tileActions) return@post
                for ((i, _, l) in got) tiles[i.id]?.takeIf { it.tierMode() == TileView.BIG }?.let { t ->
                    t.minis = l.map { readable(it.second)!! }
                    t.onMini = { n -> l.getOrNull(n)?.let { AppRepo.startShortcut(this, it.first, t) } }
                }
            }
        }
    }

    // ---- things typed into search

    private fun command(c: Say.Command) {
        val ok = when (c) {
            is Say.Command.Timer -> launchFirst(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, c.seconds).putExtra(AlarmClock.EXTRA_MESSAGE, c.label).putExtra(AlarmClock.EXTRA_SKIP_UI, false))
            is Say.Command.Alarm -> launchFirst(Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, c.at.hour).putExtra(AlarmClock.EXTRA_MINUTES, c.at.minute).putExtra(AlarmClock.EXTRA_MESSAGE, c.label).putExtra(AlarmClock.EXTRA_SKIP_UI, false))
            is Say.Command.Event -> {
                val i = Intent(Intent.ACTION_INSERT, android.provider.CalendarContract.Events.CONTENT_URI).putExtra(android.provider.CalendarContract.Events.TITLE, c.label)
                c.at?.let { i.putExtra(android.provider.CalendarContract.EXTRA_EVENT_BEGIN_TIME, it.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()).putExtra(android.provider.CalendarContract.EXTRA_EVENT_ALL_DAY, c.allDay) }
                launchFirst(i)
            }
            is Say.Command.Do -> { quickDo(c.what); true }
        }
        if (!ok) toast("No app on this phone can do that")
    }

    private fun removeItem(item: Item) { val n = labelFor(item).ifEmpty { "Widget" }; dropItem(item); if (commitRebuild("$n removed")) undoSnack("$n removed") }

    /** Takes it off the screen. Its widget, picture or pinned shortcut is kept as long as undo can bring it back. */
    private fun dropItem(item: Item) {
        store.items.remove(item)
        if (item.type == "widget") widgetViews[item.widgetId]?.let { (it.parent as? ViewGroup)?.removeView(it) }
    }

    // ------------------------------------------------------------------ adding things

    private fun addToHome(e: AppEntry) {
        if (blocked()) return
        if (store.homeItems().any { it.type == "app" && it.pkg == e.pkg && it.user == e.serial }) { toast("Already on the home screen"); return }
        val it = Item(store.nextId(), "app", "home", -1, -1).apply { pkg = e.pkg; cls = e.cls; user = e.serial; tier = 0; base = 0; page = pageFor(1, 1) }
        store.items.add(it)
        commitRebuild("${e.label} added")
        if (drawer.isOpen) toast("Added to the home screen")
        showPage(it.page)
    }

    private fun placeApp(e: AppEntry, container: String, slot: Int) {
        store.items.removeAll { it.container == container && it.col == slot && container == "dock" }
        val it = Item(store.nextId(), "app", container, slot, 0).apply { pkg = e.pkg; cls = e.cls; user = e.serial }
        store.items.add(it)
        commitRebuild()
    }

    private fun pickApp(title: String, only: (AppEntry) -> Boolean = { true }, onPick: (AppEntry) -> Unit) {
        val rows = appRows(AppRepo.visible(store).filter(only))
        showPicker(this, pal, title, rows, false) { sel -> AppRepo.findByKey(sel.firstOrNull())?.let(onPick) }
    }

    private fun pickRemove() {
        val homes = store.homeItems().filter { it.type != "widget" && it.type != "stack" }
        if (homes.isEmpty()) { toast("Nothing to remove"); return }
        val rows = homes.map { PickRow(it.id.toString(), labelFor(it), null, iconFor(it)) }
        showPicker(this, pal, "Remove from home", rows, true, emptySet(), "Remove") { sel ->
            val ids = sel.mapNotNull { it.toLongOrNull() }.toSet()
            if (ids.isEmpty()) return@showPicker
            for (it in homes.filter { x -> x.id in ids }) dropItem(it)
            val what = if (ids.size == 1) "1 thing removed" else "${ids.size} things removed"
            if (commitRebuild(what)) undoSnack(what)
        }
    }

    private fun pickWidget(e: AppEntry? = null, into: Item? = null) {
        showWidgetPicker(this, pal, awm, e?.pkg, e?.label, e?.user) { p ->
            // the widget's own size in cells maps straight onto the 6-column home grid; Resize changes it later
            val (cw, ch) = widgetCells(this, p)
            pendingSx = cw.coerceIn(1, 6); pendingSy = ch.coerceIn(1, 4)
            if (drawer.isOpen) drawer.close(true)
            pendingItem = null; pendingStack = into?.id ?: -1
            addWidget(p)
        }
    }

    private fun addWidget(p: AppWidgetProviderInfo) {
        val id = host.allocateAppWidgetId()
        if (awm.bindAppWidgetIdIfAllowed(id, p.profile, p.provider, null)) {
            configureOrPlace(id, p)
        } else {
            pendingId = id; pendingProvider = p
            val i = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, p.provider)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, p.profile)
            try { startActivityForResult(i, REQ_BIND) } catch (e: Exception) { host.deleteAppWidgetId(id); toast("Can't add that widget") }
        }
    }

    private fun configureOrPlace(id: Int, p: AppWidgetProviderInfo) {
        if (p.configure != null) {
            pendingId = id; pendingProvider = p
            try { host.startAppWidgetConfigureActivityForResult(this, id, 0, REQ_CONFIG, null) } catch (e: Exception) { placeWidget(id) }
        } else placeWidget(id)
    }

    private fun placeWidget(id: Int) {
        val back = pendingItem
        pendingItem = null
        if (back != null) {
            missing.remove(back.id)
            if (back in store.all()) { back.widgetId = id; commitRebuild(); return }
        }
        val at = store.items.firstOrNull { it.id == pendingStack }
        pendingStack = -1
        if (at != null) {
            val w = Item(store.nextId(), "widget", "home", -1, -1).apply { spanX = pendingSx; spanY = pendingSy; widgetId = id }
            if (Stacks.roomFor(at, w)) {
                val s = Stacks.put(store.items, at, w) { store.nextId() }
                Stacks.show(store, s.id, w.id, true)
                if (commitRebuild("Added to the stack")) undoSnack("Added to the stack")
                return
            }
        }
        val it = Item(store.nextId(), "widget", "home", -1, -1).apply { spanX = pendingSx; spanY = pendingSy; widgetId = id; page = pageFor(spanX, spanY) }
        store.items.add(it)
        commitRebuild()
        showPage(it.page)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SPEAK) {
            data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { ai.put(it, true) }
            return
        }
        if (requestCode == REQ_AGAIN) return
        if (requestCode == REQ_ATTACH) {
            if (resultCode != RESULT_OK || data == null) return
            val many = data.clipData
            ai.attach(if (many != null) List(many.itemCount) { many.getItemAt(it).uri } else listOfNotNull(data.data))
            return
        }
        if (requestCode == REQ_SHOT) {
            val uri = if (resultCode == RESULT_OK) Shots.taken(this) else null
            if (uri != null) { if (!ai.isOpen) openAi(); ai.attach(listOf(uri)) { Shots.clear(applicationContext) } }
            else { Shots.clear(this); if (resultCode == RESULT_OK) toast("The camera didn't hand over a photo") }
            return
        }
        if (requestCode == REQ_PHOTO) {
            val uri = data?.data?.takeIf { resultCode == RESULT_OK } ?: return
            worker.execute { val name = Walls.take(applicationContext, uri); ui.post { val s = studio; if (name == null) toast("Couldn't open that photo") else if (s != null) s.photo(name) else Walls.sweep(this, store) } }
            return
        }
        if (requestCode == REQ_WALL) {
            val uri = data?.data
            if (resultCode == RESULT_OK && uri != null) {
                Thread {
                    try {
                        contentResolver.openInputStream(uri)?.use { WallpaperManager.getInstance(this).setStream(it) }
                        ui.post { toast("Wallpaper set"); computeWallpaperColors(); applyLook(); applyBars() }
                    } catch (e: Exception) {
                        Log.w(TAG, "wallpaper failed", e)
                        ui.post { toast("Couldn't set that wallpaper") }
                    }
                }.start()
            }
            return
        }
        val id = data?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, pendingId) ?: pendingId
        val p = pendingProvider ?: awm.getAppWidgetInfo(id)
        when (requestCode) {
            REQ_BIND -> if (resultCode == RESULT_OK && p != null) configureOrPlace(id, p) else if (id >= 0) host.deleteAppWidgetId(id)
            REQ_CONFIG -> if (resultCode == RESULT_OK && p != null) placeWidget(id) else if (id >= 0) host.deleteAppWidgetId(id)
        }
        pendingId = -1; pendingProvider = null
    }

    // ------------------------------------------------------------------ tappable header

    private val tapViews = ArrayList<View>()

    /** Makes a header view tappable with a light ripple and a brief dim while pressed. */
    private fun tappable(v: View, onClick: () -> Unit) {
        v.isClickable = true
        v.setOnClickListener { onClick() }
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> view.animate().alpha(0.55f).setDuration(70).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.animate().alpha(1f).setDuration(160).start()
            }
            false
        }
        tapViews.add(v)
        restyleTap(v)
    }

    private fun restyleTap(v: View) {
        val tint = if (lightWallpaper) 0x33000000 else 0x40FFFFFF
        val mask = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(10f) }
        v.background = RippleDrawable(ColorStateList.valueOf(tint), null, mask)
    }

    private fun restyleTaps() { for (v in tapViews) restyleTap(v) }

    private fun launchFirst(vararg intents: Intent?): Boolean {
        for (i in intents) {
            if (i == null) continue
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(i)
                return true
            } catch (_: Exception) {}
        }
        return false
    }

    private fun openClockAlarms() {
        // Opens the Clock app on its Alarm tab.
        if (!launchFirst(Intent(AlarmClock.ACTION_SHOW_ALARMS))) toast("Clock app not found")
    }

    private fun openCalendarToday() {
        val uri = Uri.parse("content://com.android.calendar/time/${System.currentTimeMillis()}")
        val ok = launchFirst(
            Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.calendar"),
            Intent(Intent.ACTION_VIEW, uri).setPackage("com.samsung.android.calendar"),
            Intent(Intent.ACTION_VIEW, uri)
        )
        if (!ok) toast("No calendar app found")
    }

    private fun openWeather() {
        // Samsung Weather's own launcher entry is disabled on some phones; its samsungweather:// link still opens the app.
        val samsungLink = Intent(Intent.ACTION_VIEW, Uri.parse("samsungweather://")).setPackage("com.sec.android.daemonapp")
        val samsung = packageManager.getLaunchIntentForPackage("com.sec.android.daemonapp")
        val search = Intent(Intent.ACTION_WEB_SEARCH).putExtra(android.app.SearchManager.QUERY, Flavor.weatherSearch(store)).setPackage(GSA)
        val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(Flavor.weatherSearch(store))))
        if (!launchFirst(samsungLink, samsung, search, web)) toast("Couldn't open the forecast")
    }

    private fun openRatesConverter() {
        val u = Uri.parse("https://www.google.com/search?q=" + Uri.encode(Flavor.ratesSearch(store)))
        if (!launchFirst(Intent(Intent.ACTION_VIEW, u).setPackage(CHROME), Intent(Intent.ACTION_VIEW, u))) toast("Couldn't open Chrome")
    }

    // ------------------------------------------------------------------ exchange rates

    private fun renderRates() {
        val rates = try { store.ratesJson?.let { JSONObject(it) } } catch (_: Exception) { null }
        val codes = Flavor.lineCurrencies(store)
        if (codes.isEmpty()) { ratesLine.text = "Hold to choose currencies"; return }
        val base = store.baseCurrency
        val sb = StringBuilder(Money.symbols[base] ?: "$base ").append("1 → ")
        var first = true
        for (code in codes) {
            val v = rates?.let { Money.rate(it, base, code) } ?: Double.NaN
            if (!first) sb.append("  ")
            first = false
            sb.append(Money.symbols[code] ?: "$code ").append(if (v.isNaN()) "—" else fmtRate(v))
        }
        if (first) sb.append("…")
        ratesLine.text = sb.toString()
    }

    private fun fmtRate(v: Double) = when {
        v >= 1000 -> String.format(Locale.US, "%,.0f", v)
        v >= 0.1 -> String.format(Locale.US, "%.2f", v)
        else -> String.format(Locale.US, "%.4f", v)
    }

    private fun refreshRates(force: Boolean) {
        renderRates()
        val stale = System.currentTimeMillis() - store.ratesTs > 3_600_000L
        if (!force && store.ratesJson != null && !stale) return
        if (ratesBusy) return
        ratesBusy = true
        Thread {
            try {
                // The service has new rates once a day. Until then the last answer is as good as a new one.
                Rates.keep(this, Rates.kept(this) ?: Net.get(RateSource.URL))
                ui.post { renderRates(); cards.values.forEach { it.tick() } }
            } catch (e: Exception) {
                Log.w(TAG, "rates failed", e)
                if (force) ui.post { toast("Couldn't refresh rates") }
            } finally {
                ratesBusy = false
            }
        }.start()
    }

    // ------------------------------------------------------------------ weather

    private fun showCachedWeather() {
        val w = Weather.from(store.weatherJson)
        if (w != null) showWeather(w) else weatherLine.text = "Loading weather…"
    }

    private fun showWeather(w: Weather) {
        val cond = when (w.condition()) {
            "Clear sky", "Clear night" -> "clear"
            else -> w.condition().lowercase()
        }
        val city = w.place.substringBefore(',').trim().ifEmpty { "your area" }
        weatherLine.text = dotDigits("${w.temp.roundToInt()}° $cond in $city · feels like ${w.feels.roundToInt()}°")
        if (wide) board.showHours(w)
        renderNotes(w)
    }

    /** One plain line per warning under the weather line. Nothing is shown when there is nothing to warn about. */
    private fun renderNotes(w: Weather) {
        val now = System.currentTimeMillis()
        // A line on screen stays while the new hour's reading is on its way, so it does not blink every hour.
        val turning = shownAir != null && weatherBusy && now - w.aqiTime < Weather.HOUR + 60_000L
        val air = w.airWarning(store.aqiSensitive, if (turning) minOf(now, w.aqiTime + Weather.HOUR - 1) else now)
        shownAir = air
        val list = listOfNotNull(w.severe(), air)
        val key = list.joinToString("|") { it.text } + (if (list.isEmpty()) "" else look.light.toString())
        if (notesKey == key) return
        logAir(w)
        notesKey = key
        for (i in 0 until notes.childCount) tapViews.remove(notes.getChildAt(i))
        notes.show(list.map { n ->
            noticeLine(this, look, n).apply {
                contentDescription = "${n.text}. Opens the weather app"
                tappable(this) { openWeather() }
            }
        })
    }

    /** The reading behind the air quality line, its hour, and the rule that showed or hid the line. */
    private fun logAir(w: Weather) {
        val on = store.aqiSensitive
        val now = System.currentTimeMillis()
        val v = w.aqiAt(now)
        val at = if (w.aqiTime > 0) java.text.SimpleDateFormat("d MMM HH:mm", Locale.US).format(java.util.Date(w.aqiTime)) else "unknown"
        val rule = when {
            v < 0 -> "not from this hour, so no line"
            v < 101 -> "below 101, so no line"
            v < 151 -> if (on) "101 to 150 with sensitive groups on, so a line" else "101 to 150 with sensitive groups off, so no line"
            else -> "151 or more, so a line"
        }
        Log.i(TAG, "air quality: us_aqi=${w.aqi}, reading for $at, sensitive groups ${if (on) "on" else "off"}: $rule")
    }

    /** True once a new hour has begun since the last air quality reading. Tries again every few minutes until it has one. */
    private fun airDue(w: Weather?): Boolean {
        val now = System.currentTimeMillis()
        return w != null && w.aqiAt(now) < 0 && android.os.SystemClock.elapsedRealtime() - airTried >= AIR_RETRY
    }

    private fun askLocationOnce() {
        val sp = getSharedPreferences("tiffin", MODE_PRIVATE)
        if (!hasLocation() && !sp.getBoolean("askedLocation", false)) {
            sp.edit().putBoolean("askedLocation", true).apply()
            requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION), REQ_PERM)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == Dictation.MIC) { if (Dictation.allowed(this)) speakPrompt() else if (grantResults.isNotEmpty()) speakPlain(); return }
        if (requestCode == REQ_PERM) refreshWeather(true)
        if (requestCode == REQ_CONTACTS && Search.canReadContacts(this)) drawer.searchAgain()
    }

    fun hasLocation() =
        checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun refreshWeather(force: Boolean) {
        val cached = Weather.from(store.weatherJson)
        val fresh = !force && cached != null && (!wide || cached.hours.isNotEmpty()) && System.currentTimeMillis() - cached.ts < 20 * 60_000L && !airDue(cached)
        val start = !fresh && !weatherBusy
        if (start) weatherBusy = true
        if (cached != null) showWeather(cached)
        if (!start) return
        airTried = android.os.SystemClock.elapsedRealtime()
        withLocation { at ->
            if (at == null) { weatherBusy = false; askedForPlace = true; weatherLine.text = if (hasLocation()) "No location yet · tap to set your city" else "Add your city for weather"; return@withLocation }
            if (askedForPlace && cached == null) weatherLine.text = "Loading weather…"
            askedForPlace = false
            Thread {
                try {
                    val lat = at.lat; val lon = at.lon
                    val place = at.name ?: if (Flavor.PLACE_NAMES) placeName(lat, lon) else "your area"
                    // Air quality is a separate request. If it fails, the last reading only counts until its hour is over.
                    val air = try { Net.airQuality(lat, lon) } catch (e: Exception) {
                        Log.w(TAG, "air quality failed", e)
                        if (cached != null && cached.aqiAt(System.currentTimeMillis()) >= 0) Air(cached.aqi, cached.aqiTime) else Air.NONE
                    }
                    val w = try { Net.weather(lat, lon, place, air) } catch (e: Exception) {
                        if (cached == null) throw e
                        Log.w(TAG, "weather failed", e)
                        cached.withAir(air)
                    }
                    store.weatherJson = w.toJson()
                    weatherBusy = false
                    ui.post { logAir(w); showWeather(w); cards.values.forEach { it.tick() } }
                } catch (e: Exception) {
                    Log.w(TAG, "weather failed", e)
                    weatherBusy = false
                    ui.post { if (cached == null) weatherLine.text = "Weather unavailable · tap to retry" else showWeather(cached) }
                }
            }.start()
        }
    }

    /** Where the phone is, or the place the flavor falls back to. Null when neither is known. */
    private fun withLocation(cb: (Place?) -> Unit) {
        if (hasLocation()) {
            try {
                val lm = getSystemService(LocationManager::class.java)
                var best: Location? = null
                for (p in lm.getProviders(true)) {
                    try {
                        val l = lm.getLastKnownLocation(p)
                        if (l != null && (best == null || l.time > best.time)) best = l
                    } catch (_: SecurityException) {}
                }
                val fresh = best != null && System.currentTimeMillis() - best.time < 3 * 3_600_000L
                if (fresh) { cb(Place(best!!.latitude, best.longitude, null)); return }
                val provider = listOf("fused", LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER).firstOrNull {
                    try { lm.isProviderEnabled(it) } catch (_: Exception) { false }
                }
                if (provider != null) {
                    val cs = CancellationSignal()
                    var answered = false
                    val answer = { loc: Location? ->
                        if (!answered) {
                            answered = true
                            when {
                                loc != null -> cb(Place(loc.latitude, loc.longitude, null))
                                best != null -> cb(Place(best.latitude, best.longitude, null))
                                else -> cb(Flavor.place(store))
                            }
                        }
                    }
                    // Android does not call back after a cancel, so the timeout has to answer itself.
                    ui.postDelayed({ cs.cancel(); answer(null) }, 15_000)
                    lm.getCurrentLocation(provider, cs, mainExecutor) { answer(it) }
                    return
                }
                if (best != null) { cb(Place(best.latitude, best.longitude, null)); return }
            } catch (e: Exception) {
                Log.w(TAG, "location failed", e)
            }
        }
        cb(Flavor.place(store))
    }

    @Suppress("DEPRECATION")
    private fun placeName(lat: Double, lon: Double): String = try {
        val a = Geocoder(this, Locale.getDefault()).getFromLocation(lat, lon, 1)?.firstOrNull()
        val city = a?.locality ?: a?.subAdminArea ?: a?.adminArea
        listOfNotNull(city, a?.countryName).joinToString(", ").ifEmpty { "Current location" }
    } catch (_: Exception) {
        "Current location"
    }
}
