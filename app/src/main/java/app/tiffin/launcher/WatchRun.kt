package app.tiffin.launcher

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Looks at everything that is due, in one go, and asks Android for the next time. There is one plan for all watches and none without them. */
object WatchRun {
    private const val LOOK = 4110; private const val LOOK2 = 4111; const val TELL = 4112; private const val WIFI = 4113; private const val WIFI2 = 4114
    /** What would be due soon anyway comes along, so the phone wakes up less. */
    private const val SOON = 25 * 60_000L
    private const val GAP = 15 * 60_000L
    /** The number of the job at work. Asking Android for a job with that number again would end it. */
    @Volatile var running = 0
    @Volatile var cut = false
    private val one = Any()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("watch", Context.MODE_PRIVATE)
    fun lastRun(ctx: Context) = prefs(ctx).getLong("run", 0)
    fun nextRun(ctx: Context) = prefs(ctx).getLong("next", 0)
    /** For the diagnostics: how the last round went. */
    fun lastWord(ctx: Context) = prefs(ctx).getString("word", "") ?: ""

    /** Looks at what is due, or at [only] because the user asked. Never on the main thread. Returns why nothing was done, or null. */
    fun go(ctx: Context, only: Collection<String>? = null): String? = synchronized(one) {
        val app = ctx.applicationContext; val store = Store.get(app); val base = Watches.base(app); val now = System.currentTimeMillis()
        if (!store.watchOn && only == null) return null
        for (w in Watches.all(store)) if (w.live && WatchJudge.past(w, base.state(w.id), now)) { Watches.change(app, w.id) { it.over = "past" } }
        val all = Watches.all(store).filter { it.live && (only == null || it.id in only) }.map { it.copy() to base.state(it.id) }
        for ((_, s) in all) if (s.at > now + 3_600_000L) s.at = 0 // The clock was put back.
        val metered = try { app.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered } catch (_: Exception) { false }
        var why: String? = null
        val due = all.filter { (w, s) ->
            if (only != null) when {
                s.why == Why.LIMIT.name && s.next > now -> { why = s.trouble; false }
                now - s.tryAt < 60_000L -> { why = "It was looked at a moment ago"; false }
                else -> true
            } else s.next <= now + SOON && !(metered && !store.watchHeavy && heavy(w))
        }
        if (due.isNotEmpty()) {
            var good = 0
            // One site after another, so none is asked twice at the same time.
            val hosts = due.groupBy { (w, s) -> WatchSource.of(w.kind).address(w, s, now) }.entries.groupBy { Guard.host(it.key) }.values
            val pool = Executors.newFixedThreadPool(minOf(4, hosts.size))
            for (h in hosts) pool.execute { for ((url, l) in h) if (!cut) { val ok = look(app, store, base, url, l, now); synchronized(hosts) { good += ok } } }
            pool.shutdown(); pool.awaitTermination(8, TimeUnit.MINUTES)
            prefs(app).edit().putLong("run", System.currentTimeMillis()).putString("word", if (good == due.size) "$good looked at" else "$good of ${due.size} looked at").apply()
            Log.i("AI Watch", "looked at $good of ${due.size} in ${System.currentTimeMillis() - now} ms")
        }
        WatchTell.flush(app)
        plan(app)
        why.takeIf { due.isEmpty() }
    }

    /** One address, for everyone who wants to know. Returns how many got an answer. */
    private fun look(app: Context, store: Store, base: WatchBase, url: String, l: List<Pair<Watch, WatchState>>, began: Long): Int {
        val src = WatchSource.of(l[0].first.kind)
        var ok = 0
        val page = try { fetch(app, src, url, l.map { it.second }) } catch (e: Exception) {
            for ((w, s) in l) failed(app, store, base, w, s, e as? Trouble ?: Trouble(Why.BAD)); return 0
        }
        for ((w, s) in l) try {
            val now = System.currentTimeMillis()
            var seen = if (page.same) Seen(now, same = true) else src.read(w, s, page, now)
            // Projects without releases may have tags.
            if (w.kind == WatchKind.CODE && !page.same && seen.finds.isEmpty()) seen = src.read(w, s, Web.get(CodeSource.tags(w), accept = src.accept), now)
            val news = WatchJudge.step(w, s, seen, now)
            s.next = WatchJudge.next(w, s, seen, now)
            commit(app, store, base, w, s, Watches.point(w, s, seen), news); ok++
        } catch (e: Exception) { if (e !is Trouble) Log.w("AI Watch", "couldn't read a ${w.kind.id}", e); failed(app, store, base, w, s, e as? Trouble ?: Trouble(Why.BAD)) }
        return ok
    }

    fun fetch(app: Context, src: WatchSource, url: String, l: List<WatchState>): Web.Page {
        if (src.lasts) Rates.kept(app)?.let { return Web.Page(url, it, "", false) }
        // "Nothing new" is only an answer for those who all saw the same version.
        val tag = l.map { it.tag }.distinct().singleOrNull()?.takeIf { l.none { s -> s.at == 0L } } ?: ""
        // A connection that breaks off once is common on the move, and a second try is cheaper than another round.
        val p = try { Web.get(url, tag, src.most, src.accept) } catch (e: Trouble) { if (e.why != Why.OFFLINE) throw e; Thread.sleep(1200); Web.get(url, tag, src.most, src.accept) }
        if (src.lasts) try { Rates.keep(app, p.body) } catch (_: Exception) {}
        return p
    }

    private fun failed(app: Context, store: Store, base: WatchBase, w: Watch, s: WatchState, t: Trouble) { WatchJudge.fail(w, s, t, System.currentTimeMillis()); commit(app, store, base, w, s, null, emptyList()) }

    private fun commit(app: Context, store: Store, base: WatchBase, w: Watch, s: WatchState, p: Pair<Long, Double>?, news: List<WatchNews>) {
        // The user may have changed or removed it in the meantime. Theirs counts.
        val now = Watches.find(store, w.id) ?: return
        val was = w.over; w.over = now.over
        if (w.toJson().toString() != now.toJson().toString()) return
        s.quietUntil = base.state(w.id).quietUntil
        base.save(w.id, s, p, news, store.watchKeep, System.currentTimeMillis())
        if (was != now.over) Watches.change(app, w.id) { it.over = was }
        Watches.load(app, w.id); Watches.changed()
    }

    // ---- when

    /** Asks Android for the next round. Big pages that wait for Wi-Fi have a round of their own, or they would wake the phone for nothing. */
    fun plan(ctx: Context) {
        val app = ctx.applicationContext; val store = Store.get(app)
        val l = if (store.watchOn) Watches.all(store).filter { it.live } else emptyList()
        val (big, rest) = l.partition { store.watchMobile && !store.watchHeavy && heavy(it) }
        val a = plan(app, store, rest, LOOK, LOOK2, if (store.watchMobile) JobInfo.NETWORK_TYPE_ANY else JobInfo.NETWORK_TYPE_UNMETERED)
        val b = plan(app, store, big, WIFI, WIFI2, JobInfo.NETWORK_TYPE_UNMETERED)
        prefs(app).edit().putLong("next", minOf(a, b).let { if (it == Long.MAX_VALUE) 0 else it }).apply()
    }
    private fun heavy(w: Watch) = w.kind == WatchKind.SHOP || w.kind == WatchKind.PAGE

    /** When to look next at one of [l], but not sooner than a while after the last round, and never so far off that a clock set wrong would matter. */
    fun soonest(l: List<Pair<Watch, WatchState>>, last: Long, now: Long): Long {
        val at = l.minOfOrNull { (w, s) -> minOf(if (s.next == 0L) now else s.next, if (w.until > 0) w.until else Long.MAX_VALUE) } ?: Long.MAX_VALUE
        return if (at == Long.MAX_VALUE) at else at.coerceIn(minOf(maxOf(now, last + GAP), now + GAP), now + 86_400_000L)
    }

    private fun plan(app: Context, store: Store, l: List<Watch>, one: Int, two: Int, net: Int): Long {
        val js = app.getSystemService(JobScheduler::class.java); val now = System.currentTimeMillis()
        val t = soonest(l.map { it to (Watches.live(it.id)?.state ?: Watches.base(app).state(it.id)) }, lastRun(app), now)
        for (i in listOf(one, two)) if (i != running) js.cancel(i)
        if (t == Long.MAX_VALUE) return t
        try { js.schedule(JobInfo.Builder(if (running == one) two else one, ComponentName(app, WatchJob::class.java)).setRequiredNetworkType(net).setMinimumLatency(t - now).setRequiresBatteryNotLow(store.watchSaver).build()) } catch (e: Exception) { Log.w("AI Watch", "couldn't plan", e) }
        return t
    }

    /** For telling later, which needs no network. */
    fun tellAt(ctx: Context, at: Long) {
        val js = ctx.getSystemService(JobScheduler::class.java)
        if (at == Long.MAX_VALUE) { if (running != TELL) js.cancel(TELL); return }
        if (running == TELL) return // [WatchJob] asks again when it is done.
        try { js.schedule(JobInfo.Builder(TELL, ComponentName(ctx, WatchJob::class.java)).setMinimumLatency((at - System.currentTimeMillis()).coerceAtLeast(0)).setOverrideDeadline((at - System.currentTimeMillis()).coerceAtLeast(0) + 20 * 60_000L).build()) } catch (_: Exception) {}
    }
}

/** Android runs this when the time has come and there is a connection. */
class WatchJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        val app = applicationContext
        if (App.locked(app)) return false
        Thread {
            WatchRun.running = p.jobId; WatchRun.cut = false
            try { if (p.jobId == WatchRun.TELL) WatchTell.flush(app) else WatchRun.go(app) } catch (e: Exception) { Log.w("AI Watch", "round failed", e) }
            finally { WatchRun.running = 0; jobFinished(p, false) }
            if (p.jobId == WatchRun.TELL) try { WatchTell.flush(app) } catch (_: Exception) {}
        }.start()
        return true
    }
    /** The connection went or the phone needs rest. What was done is kept, and the rest is asked for again. */
    override fun onStopJob(p: JobParameters): Boolean { WatchRun.cut = true; return p.jobId != WatchRun.TELL }
}
