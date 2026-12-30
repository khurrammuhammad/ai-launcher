package app.tiffin.launcher

import android.app.Activity
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.role.RoleManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors

/**
 * Keeps AI Launcher the home app that the user made it.
 *
 * Android keeps two records of that: the role, and a note of which screen the Home button opens. The note can get lost while the role
 * is still held: during a restart, when most home apps can't be seen yet, and on some phones now and then in the middle of the day.
 * Home then opens the phone's own home screen, without asking, and keeps doing so. The note is made again as soon as anything about
 * any app changes. [Mark] is there to be that change.
 *
 * Nothing says when the note is lost, so it is looked at whenever there is a reason to, and above all when another home screen shows.
 * If the note was lost, that wasn't the user's doing, and our own home screen comes back. A home screen that the user opened
 * themselves, with the note in place, is left alone.
 */
object Hold {
    /** Does nothing. Only whether it is switched on ever changes. */
    class Mark : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) {} }

    /** Looks once in a while as long as the phone is awake. The app is asleep while another one is in front, and this wakes it. */
    class Round : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { val p = goAsync(); check(c) { p.finish() } }
    }

    private const val TAG = "AiLauncher"
    private const val EARLY = 5 * 60_000L
    private const val EVERY = 4_000L
    private const val ROUND = 60_000L
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val work = Executors.newSingleThreadExecutor()
    private var last = Long.MIN_VALUE / 2
    private var misses = 0
    @Volatile private var glanced = 0L

    /** Once per start of the app, as soon as the phone is unlocked. */
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        val again = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = check(c) }
        app.registerReceiver(again, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction("android.intent.action.ACTION_PREFERRED_ACTIVITY_CHANGED")
        }, Context.RECEIVER_NOT_EXPORTED)
        try {
            // Never wakes the phone: with the screen off it waits until the phone is up again.
            app.getSystemService(AlarmManager::class.java).setRepeating(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + ROUND, ROUND,
                PendingIntent.getBroadcast(app, 0, Intent(app, Round::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } catch (_: Exception) {}
        if (SystemClock.elapsedRealtime() > EARLY) return check(app)
        work.execute { if (held(app)) nudge(app) }
        watch(app)
    }

    private fun watch(app: Context) {
        main.postDelayed({ check(app); if (SystemClock.elapsedRealtime() < EARLY) watch(app) }, EVERY)
    }

    /** Puts the choice right if Home would open something else. [shown]: another home screen is known to be in front. */
    fun check(ctx: Context, shown: Boolean = false, done: (() -> Unit)? = null) {
        val app = ctx.applicationContext
        work.execute {
            try {
                val ours = held(app)
                if (ours && !chosen(app)) mend(app, shown)
                if (ours) kept(app) else lost(app)
            } finally { done?.invoke() }
        }
    }

    // ---- when the role itself is gone
    //
    // Some phones hand the role to their own home screen when the note is lost. Android gives it back only if the user says so,
    // so all that can be done is to say it once and make it one tap.

    const val TELL = 742
    private const val CHANNEL = "home"
    private const val NOTE = 4102
    private fun own(ctx: Context) = ctx.getSharedPreferences("hold", Context.MODE_PRIVATE)

    private fun kept(app: Context) {
        val p = own(app)
        if (p.getBoolean("was", false)) return
        if (p.getBoolean("gone", false)) { Slips.switched(app, "Home app is AI Launcher again"); p.edit().putBoolean("offer", !mayTell(app)).apply() }
        p.edit().putBoolean("was", true).putBoolean("gone", false).apply()
        try { app.getSystemService(NotificationManager::class.java).cancel(NOTE) } catch (_: Exception) {}
    }

    private fun lost(app: Context) {
        val p = own(app)
        if (!p.getBoolean("was", false)) return
        p.edit().putBoolean("was", false).putBoolean("gone", true).putInt("said", 0).apply()
        val now = try { app.packageManager.resolveActivity(home(), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo } catch (_: Exception) { null }
        val name = now?.takeIf { it.packageName != "android" }?.applicationInfo?.loadLabel(app.packageManager)
        Slips.switched(app, "Home app changed to ${name ?: "none"}")
        if (!tells(app)) return
        try {
            val nm = app.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Home app changed", NotificationManager.IMPORTANCE_HIGH))
            nm.notify(NOTE, Notification.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_launcher_mono).setAutoCancel(true)
                .setContentTitle("AI Launcher is no longer your home app")
                .setContentText(if (name == null) "Tap to bring it back" else "The Home button opens $name. Tap to bring AI Launcher back")
                .setContentIntent(PendingIntent.getActivity(app, 1, Intent(app, BackActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)).build())
        } catch (_: Exception) {}
    }

    fun mayTell(ctx: Context) = ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    fun tells(ctx: Context) = mayTell(ctx) && own(ctx).getBoolean("tell", true)
    fun tells(ctx: Context, on: Boolean) = own(ctx).edit().putBoolean("tell", on).apply()

    /** After two refusals Android stops asking, and its settings are the way in. */
    fun askToTell(act: Activity) {
        val p = own(act)
        if (p.getBoolean("asked", false) && !act.shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS))
            Ask.open(act, Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, act.packageName))
        else act.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), TELL)
        p.edit().putBoolean("asked", true).putBoolean("tell", true).apply()
    }

    /** Something for the home screen to say: the words, the button, and what it does. Each is said a few times at most. */
    fun news(act: Activity): Triple<String, String, () -> Unit>? {
        val p = own(act)
        val said = p.getInt("said", 0)
        if (p.getBoolean("gone", false) && !QuickAction.isHome(act) && said < 3) {
            p.edit().putInt("said", said + 1).apply()
            return Triple("Home opens another app", "Fix") { act.startActivity(Intent(act, BackActivity::class.java)) }
        }
        if (p.getBoolean("offer", false) && QuickAction.isHome(act)) {
            p.edit().putBoolean("offer", false).apply()
            return Triple("Tell you if it happens again?", "Turn on") { askToTell(act) }
        }
        return null
    }

    /** For things that happen often. */
    fun glance(ctx: Context) {
        val now = SystemClock.elapsedRealtime()
        if (now - glanced < 5_000L) return
        glanced = now
        check(ctx)
    }

    /** Our home screen was just left: the next press of Home should find it. */
    fun left(ctx: Context) {
        val app = ctx.applicationContext
        for (t in longArrayOf(300, 1_500)) main.postDelayed({ check(app) }, t)
    }

    /** The home apps other than ours. */
    fun others(ctx: Context): List<ComponentName> = try {
        ctx.packageManager.queryIntentActivities(home(), 0).map { ComponentName(it.activityInfo.packageName, it.activityInfo.name) }.filter { it.packageName != ctx.packageName }
    } catch (_: Exception) { emptyList() }

    /** How long to leave between tries. One that worked costs nothing; the ones that don't get rarer. */
    internal fun rest(misses: Int): Long = (2_000L shl misses.coerceIn(0, 5)).coerceAtMost(60_000L)

    private fun mend(app: Context, shown: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val wait = last + rest(misses) - now
        if (wait > 0) { main.postDelayed({ check(app, shown) }, wait); return }
        nudge(app)
        var ok = false
        for (i in 0 until 40) { Thread.sleep(50); if (chosen(app)) { ok = true; break } }
        Log.i(TAG, "home choice was lost, ${if (ok) "back" else "not back yet"} after ${SystemClock.elapsedRealtime() - now} ms")
        if (!ok) { if (++misses < 5) main.postDelayed({ check(app, shown) }, rest(misses)); return }
        misses = 0
        Slips.switched(app, "Home choice was lost, and put back")
        if (shown || otherShows(app)) comeBack(app, 0)
    }

    /** Android turns down a screen opened from the background in the first seconds after Home was pressed, so it's asked again later. */
    private fun comeBack(app: Context, tries: Int) {
        if (!app.getSystemService(PowerManager::class.java).isInteractive) return
        try { app.startActivity(home().setClass(app, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
        if (tries < 2) main.postDelayed({ work.execute { if (otherShows(app)) comeBack(app, tries + 1) } }, 3_000L)
    }

    /** Whether the screen that opened last is another home app's. Only known with Usage access. */
    private fun otherShows(app: Context): Boolean = try {
        val now = System.currentTimeMillis()
        val list = app.getSystemService(UsageStatsManager::class.java).queryEvents(now - 60 * 60_000L, now)
        val e = UsageEvents.Event()
        var top: ComponentName? = null
        while (list != null && list.hasNextEvent()) {
            list.getNextEvent(e)
            if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) top = e.className?.let { ComponentName(e.packageName, it) }
        }
        top != null && top in others(app)
    } catch (_: Exception) { false }

    private fun home() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)

    private fun held(app: Context) = try { app.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_HOME) } catch (_: Exception) { false }

    private fun chosen(app: Context) = try {
        app.packageManager.resolveActivity(home(), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName.let { it == null || it == app.packageName }
    } catch (_: Exception) { true }

    private fun nudge(app: Context) {
        last = SystemClock.elapsedRealtime()
        try {
            val pm = app.packageManager
            val c = ComponentName(app, Mark::class.java)
            val off = pm.getComponentEnabledSetting(c) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            pm.setComponentEnabledSetting(c, if (off) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        } catch (_: Exception) {}
    }
}
