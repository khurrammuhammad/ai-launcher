package app.tiffin.launcher

import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors

/**
 * Keeps AI Launcher the home app that the user made it.
 *
 * Android notes which home apps there are along with the user's choice, and lets go of the choice when they are no longer the same.
 * During a restart it can make that note while the phone is still locked, when most home apps can't be seen, so a minute
 * later the Home button opens the phone's own home screen. The role itself is still held, and the choice is noted again as soon as
 * anything about any app changes. [Mark] is there to be that change.
 */
object Hold {
    /** Does nothing. Only whether it is switched on ever changes. */
    class Mark : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) {} }

    private const val EARLY = 5 * 60_000L
    private const val EVERY = 4_000L
    private const val REST = 20_000L
    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor()
    @Volatile private var last = -REST

    /** Once per start of the app, as soon as the phone is unlocked. */
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        if (SystemClock.elapsedRealtime() > EARLY) return
        work.execute { if (held(app)) nudge(app) }
        watch(app)
    }

    private fun watch(app: Context) {
        main.postDelayed({ check(app); if (SystemClock.elapsedRealtime() < EARLY) watch(app) }, EVERY)
    }

    /** Puts the choice right if Home would open something else. */
    fun check(ctx: Context) {
        val app = ctx.applicationContext
        work.execute { if (held(app) && !chosen(app)) nudge(app) }
    }

    private fun held(app: Context) = try { app.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_HOME) } catch (_: Exception) { false }

    private fun chosen(app: Context) = try {
        app.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName.let { it == null || it == app.packageName }
    } catch (_: Exception) { true }

    private fun nudge(app: Context) {
        val now = SystemClock.elapsedRealtime()
        if (now - last < REST) return
        last = now
        try {
            val pm = app.packageManager
            val c = ComponentName(app, Mark::class.java)
            val off = pm.getComponentEnabledSetting(c) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            pm.setComponentEnabledSetting(c, if (off) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        } catch (_: Exception) {}
    }
}
