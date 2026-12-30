package app.tiffin.launcher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Honor's launcher draws the recent apps, also with another home app. In its Stacked style it only places the cards while its own
 * home screen is the one in use, so with any other home app the page stays empty. No other app may change that style or open the
 * page it is on, so all there is to do is to say where it is.
 */
object Recents {
    private const val DAY = 24 * 3600_000L
    private const val TIMES = 3

    /** Whether recent apps come up empty on this phone. Unfolded, and on tablets, Honor doesn't use that style. */
    fun empty(ctx: Context): Boolean {
        if (!android.os.Build.MANUFACTURER.equals("HONOR", true) || Fold.roomy(ctx.resources.configuration)) return false
        val stacked = try { Settings.Global.getInt(ctx.contentResolver, "hn_launcher_recents_style", 0) == 1 } catch (_: SecurityException) { false }
        return stacked && Fold.honorHome(ctx) != null
    }

    /** Mentioned once a day, three times at most. After that it is only in Launcher settings. */
    fun due(times: Int, last: Long, now: Long) = times < TIMES && now - last !in 0 until DAY

    /** Whether to bring it up on the home screen now. */
    fun news(ctx: Context, store: Store): Boolean {
        if (!empty(ctx)) return false
        return due(store.sp.getInt("askedRecents", 0), store.sp.getLong("askedRecentsAt", 0L), System.currentTimeMillis())
    }

    fun told(store: Store) = store.sp.edit().putInt("askedRecents", store.sp.getInt("askedRecents", 0) + 1).putLong("askedRecentsAt", System.currentTimeMillis()).apply()

    fun explain(act: Activity) {
        MaterialAlertDialogBuilder(act).setTitle("Show your recent apps").setMessage(
            "Your phone's recent apps page uses the Stacked style, which stays empty with any home app other than Honor's own. The Tile style works.\n\n" +
                "1. Open Settings and search for \u201CRecent task style\u201D. It is under Home screen & style, Home screen settings.\n2. Choose Tile.")
            .setPositiveButton("Open Settings") { _, _ -> try { act.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {} }
            .setNegativeButton("Not now", null).show()
    }
}
