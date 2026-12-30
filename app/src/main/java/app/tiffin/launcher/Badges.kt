package app.tiffin.launcher

import android.app.Notification
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Which apps have a notification waiting that came in after the app was last opened. Many apps leave theirs behind when
 * they are opened, and a dot that stays says nothing. Only the names of the apps and the times are kept.
 */
object Badges {
    const val COLOR = 0xFFFF7A59.toInt()
    /** App to the time of its newest notification. */
    @Volatile private var waiting: Map<String, Long> = emptyMap()
    @Volatile private var seen: Map<String, Long> = emptyMap()
    @Volatile private var keys: Set<String> = emptySet()
    var onChange: (() -> Unit)? = null

    fun has(pkg: String?, serial: Long) = pkg != null && "$pkg@$serial" in keys
    fun has(e: AppEntry) = has(e.pkg, e.serial)

    @Synchronized fun set(ctx: Context, now: Map<String, Long>) {
        if (seen.isEmpty()) seen = read(ctx)
        waiting = now
        // An app without notifications has nothing left to compare with.
        keep(ctx, seen.filterKeys { it in now })
        work()
    }

    /** The app was opened: what was waiting has been noticed. */
    @Synchronized fun opened(ctx: Context, pkg: String, serial: Long, at: Long = System.currentTimeMillis()) {
        val k = "$pkg@$serial"
        if (k !in waiting || at <= (seen[k] ?: 0L)) return
        keep(ctx, seen + (k to at))
        work()
    }

    /** Apps are also opened from other places, such as the notification itself. Call it off the main thread. */
    fun catchUp(ctx: Context) {
        val me = AppRepo.serialOfMe(ctx)
        val mine = keys.filter { it.endsWith("@$me") }.mapTo(HashSet()) { it.substringBefore('@') }
        if (mine.isEmpty()) return
        val since = mine.minOf { waiting["$it@$me"] ?: Long.MAX_VALUE }
        for ((p, t) in Rank.lastOpened(ctx, mine, since)) opened(ctx, p, me, t)
    }

    private fun work() {
        val k = waiting.filter { it.value > (seen[it.key] ?: 0L) }.keys.toSet()
        if (k != keys) { keys = k; onChange?.invoke() }
    }

    private fun read(ctx: Context): Map<String, Long> =
        (Store.get(ctx).sp.getString("seen", "") ?: "").split('\n').mapNotNull { l -> l.substringAfterLast(' ', "").toLongOrNull()?.let { l.substringBeforeLast(' ') to it } }.toMap()

    private fun keep(ctx: Context, m: Map<String, Long>) {
        if (m == seen) return
        seen = m
        Store.get(ctx).sp.edit().putString("seen", m.entries.joinToString("\n") { "${it.key} ${it.value}" }).apply()
    }
}

/** Counts nothing and reads no text: it looks at which apps have a notification that can be swiped away, and since when. Silent ones count too. */
class BadgeService : NotificationListenerService() {
    private val main = Handler(Looper.getMainLooper())
    private val look = Runnable {
        val um = getSystemService(UserManager::class.java)
        val list = try { activeNotifications } catch (_: Exception) { null } ?: return@Runnable
        val out = HashMap<String, Long>()
        for ((who, all) in list.filter { it.isClearable }.groupBy { "${it.packageName}@${um.getSerialNumberForUser(it.user)}" })
            // The heading of a group is made anew with every message, so it only counts when there is nothing under it.
            out[who] = (all.filter { it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }.ifEmpty { all }).maxOf { it.postTime }
        Badges.set(this, out)
    }

    private fun soon() { main.removeCallbacks(look); main.postDelayed(look, 150) }
    override fun onListenerConnected() = soon()
    override fun onListenerDisconnected() { main.removeCallbacks(look); main.post { Badges.set(this, emptyMap()) } }
    override fun onNotificationPosted(n: StatusBarNotification?) { soon(); Hold.glance(this) }
    override fun onNotificationRemoved(n: StatusBarNotification?) = soon()
}
