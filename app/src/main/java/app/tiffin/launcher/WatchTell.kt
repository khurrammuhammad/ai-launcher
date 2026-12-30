package app.tiffin.launcher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.time.Instant
import java.time.ZoneId

/** Tells the user what is new: at once, in a summary, or only on the pages of AI Launcher. */
object WatchTell {
    private const val CHANNEL = "watch"; private const val NOTE = 4103; private const val SUM = "summary"

    class Times(val quiet: Boolean, val from: Int, val to: Int, val morning: Int, val evening: Int)
    fun times(s: Store) = Times(s.watchQuiet, s.watchQuietFrom, s.watchQuietTo, s.watchMorning, s.watchEvening)

    /** The first moment after [at] with this many minutes past midnight. */
    fun coming(at: Long, min: Int, z: ZoneId): Long {
        val d = Instant.ofEpochMilli(at).atZone(z)
        val x = d.toLocalDate().atTime(min / 60 % 24, min % 60).atZone(z)
        return (if (x > d) x else x.plusDays(1)).toInstant().toEpochMilli()
    }

    /** When something that was found at [at] may be told. */
    fun due(w: Watch, s: WatchState, at: Long, t: Times, z: ZoneId): Long {
        var x = when { w.tell == Watch.MORNING -> coming(at, t.morning, z); w.tell == Watch.EVENING -> coming(at, t.evening, z); else -> at }
        x = maxOf(x, s.quietUntil)
        val m = Instant.ofEpochMilli(x).atZone(z).let { it.hour * 60 + it.minute }
        val still = t.quiet && t.from != t.to && if (t.from < t.to) m in t.from until t.to else m >= t.from || m < t.to
        return if (still && w.tell != Watch.MORNING && w.tell != Watch.EVENING) coming(x, t.to, z) else x
    }

    /** Tells what is due and asks to be woken for the rest. Safe to call at any time: everything is told once. */
    @Synchronized fun flush(ctx: Context) {
        val app = ctx.applicationContext; val store = Store.get(app); val base = Watches.base(app); val now = System.currentTimeMillis(); val z = ZoneId.systemDefault(); val t = times(store)
        val new = base.news("told=0", most = 400)
        if (new.isEmpty()) { WatchRun.tellAt(app, Long.MAX_VALUE); return }
        val all = Watches.all(store).associateBy { it.id }; var next = Long.MAX_VALUE
        val done = ArrayList<WatchNews>(); val sum = ArrayList<Pair<Watch, List<WatchNews>>>(); var last = 0
        val may = Hold.mayTell(app)
        for ((id, l) in new.groupBy { it.watch }) {
            val w = all[id]
            // Without a way to tell, it is on the page and on the card, and not saved up for later.
            if (w == null || !may || w.tell == Watch.SILENT || w.paused) { done.addAll(l); continue }
            val s = base.state(id); val (ripe, wait) = l.partition { due(w, s, it.found, t, z) <= now }
            wait.minOfOrNull { due(w, s, it.found, t, z) }?.let { next = minOf(next, it) }
            if (ripe.isEmpty()) continue
            done.addAll(ripe)
            if (w.tell == Watch.NOW) one(app, w, ripe) else { sum.add(w to ripe); last = w.tell }
        }
        if (sum.isNotEmpty()) summary(app, sum, last)
        if (done.isNotEmpty()) base.told(done)
        WatchRun.tellAt(app, next)
    }

    private fun open(app: Context, id: String?) = PendingIntent.getActivity(app, 0, WatchActivity.of(app, id).setData(Uri.parse("ailauncher:watch/${id ?: SUM}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private fun act(app: Context, id: String, what: String) = PendingIntent.getBroadcast(app, 0, Intent(app, Answer::class.java).setAction(what).setData(Uri.parse("ailauncher:watch/$id")), PendingIntent.FLAG_IMMUTABLE)

    private fun builder(app: Context): Notification.Builder {
        app.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "AI Watch", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "When something you watch changes" })
        return Notification.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_launcher_mono).setAutoCancel(true).setShowWhen(true).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(Notification.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_launcher_mono).setContentTitle("AI Launcher").setContentText("Something you watch has news").build())
    }

    private fun one(app: Context, w: Watch, l: List<WatchNews>) {
        val n = l.first(); val b = builder(app).setContentIntent(open(app, w.id)).setWhen(n.found)
        if (l.size == 1 && w.kind.list) b.setContentTitle(if (w.kind == WatchKind.CODE) "${w.name}: ${n.title}" else n.title).setContentText(n.body.lines().first()).setSubText(if (w.kind == WatchKind.CODE) null else w.name).setStyle(Notification.BigTextStyle().bigText(n.body.take(400)))
        else if (l.size == 1) b.setContentTitle(n.title).setContentText(n.body.lines().first()).setStyle(Notification.BigTextStyle().bigText(n.body))
        else b.setContentTitle("${w.name}: ${l.size} new").setContentText(n.title.takeIf { w.kind.list } ?: n.body).setStyle(Notification.InboxStyle().also { i -> l.take(5).forEach { x -> i.addLine(if (w.kind.list) x.title else x.body.lines().first()) } })
        b.addAction(Notification.Action.Builder(null, "Quiet for a day", act(app, w.id, SNOOZE)).build()).addAction(Notification.Action.Builder(null, "Stop watching", act(app, w.id, STOP)).build())
        app.getSystemService(NotificationManager::class.java).notify(w.id, NOTE, b.build())
    }

    private fun summary(app: Context, l: List<Pair<Watch, List<WatchNews>>>, which: Int) {
        val n = l.sumOf { it.second.size }; val lines = l.flatMap { (w, x) -> x.take(3).map { if (w.kind.list) it.title else "${w.name}: ${it.body.lines().first()}" } }
        val b = builder(app).setContentIntent(open(app, l.singleOrNull()?.first?.id)).setContentTitle((if (which == Watch.EVENING) "This evening" else "This morning") + ": " + (if (l.size == 1) "$n new about ${l[0].first.name}" else "$n new from ${l.size} watches")).setContentText(lines.first())
            .setStyle(Notification.InboxStyle().also { i -> lines.take(6).forEach { i.addLine(it) } })
        app.getSystemService(NotificationManager::class.java).notify(SUM, NOTE, b.build())
    }

    /** The list says everything a summary does. */
    fun seen(ctx: Context) = clear(ctx, SUM)
    fun clear(ctx: Context, id: String) = try { ctx.getSystemService(NotificationManager::class.java).cancel(id, NOTE) } catch (_: Exception) {}

    private const val SNOOZE = "snooze"; private const val STOP = "stop"
    fun snooze(ctx: Context, id: String) { val b = Watches.base(ctx); val s = b.state(id); s.quietUntil = System.currentTimeMillis() + 86_400_000L; b.save(id, s, null, emptyList(), Store.get(ctx).watchKeep, System.currentTimeMillis()); clear(ctx, id); Watches.load(ctx, id); Watches.changed() }
    /** Ends a quiet day. What came in meanwhile is told now. */
    fun loud(ctx: Context, id: String) { val b = Watches.base(ctx); val s = b.state(id); s.quietUntil = 0L; b.save(id, s, null, emptyList(), Store.get(ctx).watchKeep, System.currentTimeMillis()); flush(ctx); Watches.load(ctx, id); Watches.changed() }

    /** The buttons on a notification. */
    class Answer : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val id = i.data?.schemeSpecificPart?.substringAfter('/') ?: return; val done = goAsync()
            Thread { try { if (i.action == SNOOZE) snooze(c, id) else if (i.action == STOP) Watches.end(c, id) } catch (_: Exception) {} finally { done.finish() } }.start()
        }
    }
}
