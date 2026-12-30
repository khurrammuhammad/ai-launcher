package app.tiffin.launcher

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import java.util.Calendar
import kotlin.math.max

/** Ranks home screen apps by how much they are used today, and resets the layout each morning. */
object Rank {
    const val HOUR = 3_600_000L

    /** The "day" starts at 4 AM: 03:59 still belongs to yesterday. */
    fun dayKey(now: Long): String {
        val c = Calendar.getInstance()
        c.timeInMillis = now - 4 * HOUR
        return "${c.get(Calendar.YEAR)}-${c.get(Calendar.DAY_OF_YEAR)}"
    }

    fun hasUsageAccess(ctx: Context): Boolean = try {
        val ops = ctx.getSystemService(AppOpsManager::class.java)
        ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName) == AppOpsManager.MODE_ALLOWED
    } catch (_: Exception) {
        false
    }

    private var cacheSince = -1L
    private var cacheAt = 0L
    private var cache: Map<String, Long> = emptyMap()

    /** Foreground time per package since [since], from Android's usage events. */
    @Synchronized fun usage(ctx: Context, since: Long): Map<String, Long> {
        val now = System.currentTimeMillis()
        if (since == cacheSince && now - cacheAt < 15_000L) return cache
        val out = HashMap<String, Long>()
        try {
            val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val ev = usm.queryEvents(since, now)
            val e = UsageEvents.Event()
            val started = HashMap<String, Long>()
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e)
                val pkg = e.packageName ?: continue
                when (e.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED -> if (pkg !in started) started[pkg] = e.timeStamp
                    UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> started.remove(pkg)?.let {
                        out[pkg] = (out[pkg] ?: 0L) + max(0L, e.timeStamp - it)
                    }
                    UsageEvents.Event.SCREEN_NON_INTERACTIVE -> {
                        for ((p, s) in started) out[p] = (out[p] ?: 0L) + max(0L, e.timeStamp - s)
                        started.clear()
                    }
                }
            }
            for ((p, s) in started) out[p] = (out[p] ?: 0L) + max(0L, now - s)
        } catch (_: Exception) {
        }
        cacheSince = since; cacheAt = now; cache = out
        return out
    }

    private var opensAt = 0L
    private var opensCache: Map<String, Int> = emptyMap()

    /** How many times each app was brought to the front in the past week, from anywhere on the phone. Call it off the main thread. */
    @Synchronized fun weekOpens(ctx: Context): Map<String, Int> {
        val now = System.currentTimeMillis()
        if (now - opensAt < 10 * 60_000L) return opensCache
        val out = HashMap<String, Int>()
        try {
            val ev = (ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager).queryEvents(now - 7 * 24 * HOUR, now)
            val e = UsageEvents.Event()
            var front: String? = null
            var since = 0L
            // Something that only flashed by, such as an assistant behind a button, wasn't opened by the user.
            // Coming back within a minute, say after a permission question or a glance at a message, is still the same visit.
            val gone = HashMap<String, Long>()
            fun left(at: Long) { front?.let { if (at - since > 3_000 && since - (gone[it] ?: 0L) > 60_000) out[it] = (out[it] ?: 0) + 1; gone[it] = at } }
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e)
                if (e.eventType == UsageEvents.Event.SCREEN_NON_INTERACTIVE) { left(e.timeStamp); front = null }
                if (e.eventType != UsageEvents.Event.ACTIVITY_RESUMED) continue
                val p = e.packageName ?: continue
                if (p != front) { left(e.timeStamp); front = p; since = e.timeStamp }
            }
            left(now)
        } catch (_: Exception) {}
        opensAt = now; opensCache = out
        return out
    }

    /** When each of these apps was last on screen, if that was after [since]. */
    fun lastOpened(ctx: Context, pkgs: Set<String>, since: Long): Map<String, Long> {
        val out = HashMap<String, Long>()
        if (pkgs.isEmpty() || !hasUsageAccess(ctx)) return out
        try {
            val ev = (ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager).queryEvents(since, System.currentTimeMillis())
            val e = UsageEvents.Event()
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e)
                if ((e.eventType == UsageEvents.Event.ACTIVITY_RESUMED || e.eventType == UsageEvents.Event.ACTIVITY_PAUSED) && e.packageName in pkgs) out[e.packageName] = e.timeStamp
            }
        } catch (_: Exception) {}
        return out
    }

    /** The apps used last today, the newest first. Call it off the main thread. */
    fun recent(ctx: Context, but: Set<String>, count: Int): List<String> {
        val at = HashMap<String, Long>()
        if (!hasUsageAccess(ctx)) return emptyList()
        try {
            val now = System.currentTimeMillis()
            val ev = (ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager).queryEvents(now - 24 * HOUR, now)
            val e = UsageEvents.Event()
            while (ev.hasNextEvent()) { ev.getNextEvent(e); if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) at[e.packageName ?: continue] = e.timeStamp }
        } catch (_: Exception) {}
        return at.entries.filter { it.key !in but }.sortedByDescending { it.value }.take(count).map { it.key }
    }

    /** Drops the cached usage so the next read asks Android again. */
    @Synchronized fun invalidate() { cacheSince = -1L }

    /** The most recent 4 AM: today's screen time counts from here. */
    fun dayStart(now: Long = System.currentTimeMillis()): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = now
        c.set(Calendar.HOUR_OF_DAY, 4); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        if (c.timeInMillis > now) c.add(Calendar.DAY_OF_YEAR, -1)
        return c.timeInMillis
    }

    fun windowStart(@Suppress("UNUSED_PARAMETER") store: Store) = dayStart()

    /** Today's screen time when usage access is granted; otherwise how often the app was opened from here. */
    fun score(ctx: Context, store: Store, pkg: String?): Long {
        pkg ?: return 0L
        return if (hasUsageAccess(ctx)) usage(ctx, windowStart(store))[pkg] ?: 0L else store.launchCount(pkg).toLong()
    }

    /** Android doesn't say how long work apps were used, so those are never given another app's time. */
    private fun score(ctx: Context, store: Store, i: Item): Long =
        if (i.user == AppRepo.serialOfMe(ctx)) score(ctx, store, i.pkg) else if (hasUsageAccess(ctx)) 0L else store.launchCount("${i.pkg}@${i.user}").toLong()

    fun usageText(ctx: Context, store: Store, i: Item): String = if (i.user == AppRepo.serialOfMe(ctx)) usageText(ctx, store, i.pkg) else AppRepo.apps.firstOrNull { it.pkg == i.pkg && it.serial == i.user }.let { if (it?.twin == true) "Clone" else "Work" }

    /** "2h 14m" for screen time, "12 opens" for the fallback count. */
    fun usageText(ctx: Context, store: Store, pkg: String?): String {
        pkg ?: return ""
        if (hasUsageAccess(ctx)) {
            val m = (usage(ctx, windowStart(store))[pkg] ?: 0L) / 60_000L
            return if (m >= 60) "${m / 60}h ${(m % 60).toString().padStart(2, '0')}m" else "${m}m"
        }
        val n = store.launchCount(pkg)
        return if (n == 1) "1 open" else "$n opens"
    }

    /** Foreground time per package over the past week. Call it off the main thread. */
    fun week(ctx: Context): Map<String, Long> {
        if (!hasUsageAccess(ctx)) return emptyMap()
        return try {
            val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val now = System.currentTimeMillis()
            usm.queryAndAggregateUsageStats(now - 7 * 24 * HOUR, now).mapValues { it.value.totalTimeInForeground }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    /**
     * Hands out the big (2) and medium (1) tiles in the given order. The counts are always the ones from Launcher
     * settings, so extra apps join as small tiles. Pinned tiles keep their size. Returns true if anything changed.
     */
    private fun assign(store: Store, order: Comparator<Item>): Boolean {
        if (store.arranged) return false
        val apps = store.rankedApps()
        val pinned = apps.filter { it.pinned }
        val bigSlots = max(0, store.bigCount - pinned.count { it.tier == 2 })
        val medSlots = max(0, store.medCount - pinned.count { it.tier == 1 })
        var changed = false
        apps.filter { !it.pinned }.sortedWith(order).forEachIndexed { i, it ->
            val t = when {
                i < bigSlots -> 2
                i < bigSlots + medSlots -> 1
                else -> 0
            }
            if (it.tier != t) { it.tier = t; changed = true }
        }
        return changed
    }

    /** Ranks the tiles by today's use. Returns true if any tile changed size. */
    fun rerank(ctx: Context, store: Store): Boolean {
        val scores = store.rankedApps().associateWith { score(ctx, store, it) }
        val changed = assign(store, compareByDescending<Item> { scores[it] ?: 0L }.thenByDescending { it.tier }.thenBy { it.id })
        store.rankTs = System.currentTimeMillis()
        if (changed) store.save()
        return changed
    }

    /** Lets go of the newest pins when a tile count is set below the number of tiles pinned to that size. */
    fun trimPins(store: Store) {
        if (store.arranged) return
        var changed = false
        for ((tier, count) in listOf(2 to store.bigCount, 1 to store.medCount)) {
            for (it in store.rankedApps().filter { it.pinned && it.tier == tier }.drop(count)) { it.pinned = false; changed = true }
        }
        if (changed) store.save()
    }

    /** Fills the configured number of big and medium tiles while keeping the current sizes where it can. */
    fun fillCounts(ctx: Context, store: Store): Boolean {
        val scores = store.rankedApps().associateWith { score(ctx, store, it) }
        val changed = assign(store, compareByDescending<Item> { it.tier }.thenByDescending { scores[it] ?: 0L }.thenBy { it.id })
        if (changed) store.save()
        return changed
    }

    /**
     * First unlock after 4 AM: unpinned tiles go back to the starting layout and counting starts from zero.
     * Returns true if a reset happened.
     */
    fun morningReset(store: Store, now: Long = System.currentTimeMillis()): Boolean {
        if (store.layoutGen < 2) return false
        val key = dayKey(now)
        if (key == store.resetDay) return false
        val changed = assign(store, compareByDescending<Item> { it.base }.thenByDescending { it.tier }.thenBy { it.id })
        store.clearLaunchCounts()
        store.fadeOpens()
        store.resetTs = now; store.rankTs = now; store.resetDay = key
        invalidate()
        if (changed) store.save()
        return true
    }
}
