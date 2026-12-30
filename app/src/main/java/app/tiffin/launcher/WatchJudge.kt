package app.tiffin.launcher

import java.time.Instant
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs

/** Decides what is news. It only compares what was seen with what was known, so the same look always comes to the same end. */
object WatchJudge {
    private const val HOUR = 3_600_000L

    // ---- conditions

    /** How far a value has to go back before crossing the line counts again, so that one that hovers around it isn't told over and over. */
    fun slack(kind: WatchKind, t: Rule.Test): Double = when {
        t.op == Op.UP || t.op == Op.DOWN || t.op == Op.CHANGE || t.op == Op.REACH -> 0.0
        t.field == "value" -> abs(t.a) * 0.002
        t.field == "rain" -> 10.0
        t.field == "high" || t.field == "low" -> 1.0
        t.field == "wind" -> 5.0
        t.field == "aqi" -> 10.0
        else -> 0.0
    }

    private fun test(t: Rule.Test, now: Map<String, Double>, first: Map<String, Double>, last: Map<String, Double>, give: Double): Boolean? {
        val v = now[t.field]?.takeIf { it.isFinite() } ?: return null
        return when (t.op) {
            Op.OVER -> v > t.a - give
            Op.LEAST -> v >= t.a - give
            Op.UNDER -> v < t.a + give
            Op.MOST -> v <= t.a + give
            Op.REACH -> { val f = first[t.field] ?: v; if (f < t.a) v >= t.a else v <= t.a }
            Op.IN -> v in t.a..t.b
            Op.OUT -> v !in t.a..t.b
            Op.UP -> { val f = first[t.field] ?: return false; f > 0 && (v - f) / f * 100 >= t.a - 1e-9 }
            Op.DOWN -> { val f = first[t.field] ?: return false; f > 0 && (f - v) / f * 100 >= t.a - 1e-9 }
            Op.CHANGE -> { val l = last[t.field] ?: return false; abs(v - l) > 1e-9 }
        }
    }

    /** Null when something it needs isn't known. */
    fun holds(kind: WatchKind, r: Rule, now: Map<String, Double>, first: Map<String, Double>, last: Map<String, Double>, loose: Boolean = false): Boolean? = when (r) {
        is Rule.Test -> test(r, now, first, last, if (loose) slack(kind, r) else 0.0)
        is Rule.Both -> r.all.map { holds(kind, it, now, first, last, loose) }.let { l -> if (false in l) false else if (null in l) null else true }
        is Rule.Either -> r.any.map { holds(kind, it, now, first, last, loose) }.let { l -> if (true in l) true else if (null in l) null else false }
    }

    // ---- one look

    /** Takes in what was seen, changes [s], and returns what is new. [w] is only changed when it is over. */
    fun step(w: Watch, s: WatchState, seen: Seen, now: Long): List<WatchNews> {
        s.tryAt = now
        // An answer from an older copy on the way here says nothing about now.
        if (!seen.same && s.at > 0 && seen.at < s.at) return emptyList()
        s.okAt = now; s.fails = 0; s.why = ""; s.trouble = ""
        if (seen.same) return emptyList()
        s.tag = seen.tag
        val new = s.at == 0L
        val out = if (w.kind.list) finds(w, s, seen, now, new) else if (w.kind == WatchKind.PAGE && w.rule == null) page(w, s, seen, now, new) else values(w, s, seen, now, new)
        s.at = seen.at
        if (out.isNotEmpty() && w.once) w.over = "met"
        return out
    }

    private fun values(w: Watch, s: WatchState, seen: Seen, now: Long, new: Boolean): List<WatchNews> {
        if (seen.values.isEmpty()) { s.texts = s.texts + seen.texts; return emptyList() }
        val rule = w.rule
        // A price that falls or jumps by this much is more often a mistake on the page than a bargain, so it is looked at twice.
        val p = seen.values["price"]; val was = s.last["price"]
        if (p != null && was != null && was > 0 && (p < was * 0.3 || p > was * 4) && abs(s.doubt - p) > 0.005) { s.doubt = p; return emptyList() }
        s.doubt = 0.0
        if (new) s.first = seen.values
        else s.first = seen.values + s.first
        val fire: Boolean
        // The weather is about a day. Another day starts from nothing.
        val day = seen.texts["day"] ?: ""
        if (day.isNotEmpty() && day != s.texts["day"]) { s.met = -1; s.armed = true; s.last = emptyMap(); s.before = emptyMap() }
        val holds = rule?.let { holds(w.kind, it, seen.values, s.first, s.last) }
        val change = rule?.tests()?.any { it.op == Op.CHANGE } == true
        if (change) fire = !new && holds == true
        else {
            fire = holds == true && s.armed && !new && (day.isEmpty() || s.firedFor != day)
            if (holds == true) s.armed = false
            // A stretch that moves along with the clock would cross the line again and again.
            else if (holds == false && rule != null && holds(w.kind, rule, seen.values, s.first, s.last, true) == false && (w.kind != WatchKind.SKY || day.isNotEmpty() || now - s.firedAt > 12 * HOUR)) s.armed = true
            // The user saw it when they started this, so there is nothing more to say about that day.
            if (new && holds == true && day.isNotEmpty()) s.firedFor = day
        }
        if (holds != null) s.met = if (holds) 1 else 0
        val moved = seen.values.filter { (k, v) -> s.last[k]?.let { abs(it - v) > 1e-9 } == true }
        if (moved.isNotEmpty()) s.before = s.before + moved.keys.associateWith { s.last.getValue(it) }
        val old = s.last
        s.last = seen.values; s.texts = seen.texts
        if (!fire) return emptyList()
        s.firedAt = now
        if (day.isNotEmpty()) s.firedFor = day
        val body = WatchWords.happened(w, seen, old, s.first)
        // The next few percent count from here.
        if (rule!!.tests().any { it.op == Op.UP || it.op == Op.DOWN }) { s.first = seen.values; s.armed = true; s.met = 0 }
        return listOf(WatchNews("v${seen.at}:${if (day.isNotEmpty()) day else seen.values.entries.joinToString(",") { "${it.key}=${it.value}" }}", w.id, now, w.name, body, w.url))
    }

    /** Titles that only differ in signs and case are the same story. */
    fun plain(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{Nd}]+"), " ").trim().take(120)

    fun fits(w: Watch, f: Find): Boolean {
        val t = " " + plain(f.title + " " + f.text) .plus(" ") + " " + (f.title + " " + f.text).lowercase()
        fun has(x: String) = plain(x).let { it.isNotEmpty() && t.contains(" $it") } || t.contains(x.lowercase())
        return (w.words.isEmpty() || w.words.any { has(it) }) && w.without.none { has(it) } && (w.kind != WatchKind.CODE || w.pre || f.from != "pre")
    }

    private fun finds(w: Watch, s: WatchState, seen: Seen, now: Long, new: Boolean): List<WatchNews> {
        val known = s.ids.toHashSet()
        val fit = seen.finds.filter { fits(w, it) }
        if (w.big) return stories(w, s, seen, fit, known, now, new)
        val fresh = if (new) emptyList() else fit.filter { f -> f.id !in known && "t:" + plain(f.title) !in known && (f.at == 0L || f.at > w.made - 12 * HOUR) }.distinctBy { plain(it.title) }
        s.ids = (seen.finds.flatMap { listOf(it.id, "t:" + plain(it.title)) } + s.ids).distinct().take(600)
        val top = fit.maxByOrNull { it.at } ?: fit.firstOrNull()
        val was = s.texts["title"]
        s.texts = seen.texts + (top?.let { mapOf("title" to it.title, "url" to it.url, "when" to "${it.at}") } ?: emptyMap()) + (if (was != null && was != top?.title) mapOf("was" to was) else s.texts["was"]?.let { mapOf("was" to it) } ?: emptyMap())
        if (fresh.isEmpty()) return emptyList()
        s.firedAt = now
        return fresh.sortedByDescending { it.at }.take(12).map { f -> WatchNews("f" + f.id, w.id, if (f.at in 1..now) f.at else now, f.title, if (w.kind == WatchKind.CODE) f.text.take(600) else f.from, f.url) }
    }

    private val dull = "the a an of to in on for and or with is are was be as at by from its it this that how why what new after over has have will says".split(' ').toSet()

    /** The same news in different papers has much the same words in its title. */
    fun groups(l: List<Find>, about: String): List<List<Find>> {
        val skip = dull + plain(about).split(' ')
        val out = ArrayList<Pair<HashSet<String>, ArrayList<Find>>>()
        for (f in l) {
            val w = plain(f.title).split(' ').filter { it.length > 1 && it !in skip }.toHashSet()
            val g = out.firstOrNull { (k, _) -> val both = k.count { it in w }; both >= 2 && both * 10 >= minOf(k.size, w.size) * 4 }
            if (g == null) out.add(w to arrayListOf(f)) else g.second.add(f)
        }
        return out.map { it.second }
    }

    /** Only what at least three papers write about, once per story. */
    private fun stories(w: Watch, s: WatchState, seen: Seen, fit: List<Find>, known: Set<String>, now: Long, new: Boolean): List<WatchNews> {
        val all = groups(fit, w.name).filter { g -> g.map { it.from }.distinct().size >= 3 }
        val fresh = if (new) emptyList() else all.filter { g -> g.none { it.id in known } }
        s.ids = (all.flatten().map { it.id } + s.ids).distinct().take(600)
        s.texts = seen.texts + (all.firstOrNull()?.first()?.let { mapOf("title" to it.title, "url" to it.url, "when" to "${it.at}") } ?: emptyMap())
        if (fresh.isEmpty()) return emptyList()
        s.firedAt = now
        return fresh.take(5).map { g -> val f = g.first(); WatchNews("f" + f.id, w.id, if (f.at in 1..now) f.at else now, f.title, "${g.map { it.from }.distinct().size} papers, such as ${g.map { it.from }.distinct().take(2).joinToString(" and ")}", f.url) }
    }

    // ---- pages

    private fun page(w: Watch, s: WatchState, seen: Seen, now: Long, new: Boolean): List<WatchNews> {
        if (seen.lines.isEmpty()) return emptyList()
        val old = s.lines
        s.texts = seen.texts
        val all = seen.lines.joinToString("\n").lowercase()
        if (w.words.isNotEmpty()) {
            val there = w.words.any { all.contains(it.lowercase()) }
            val holds = there != w.gone
            val fire = !new && holds && s.met == 0
            s.met = if (holds) 1 else 0; s.lines = seen.lines
            if (!fire) return emptyList()
            s.firedAt = now
            return listOf(WatchNews("p${seen.at}", w.id, now, w.name, if (w.gone) "“${w.words.first()}” is no longer on the page" else "“${w.words.first { all.contains(it.lowercase()) }}” is on the page now", w.url))
        }
        if (new || old.isEmpty()) { s.lines = seen.lines; return emptyList() }
        val (gone, come) = changes(old, seen.lines, s.noise.toHashSet())
        s.lines = seen.lines
        val moved = (gone + come).map { shape(it) }.distinct()
        s.noise = (s.noise + moved.filter { it in s.hot }).distinct().take(200); s.hot = moved.take(200)
        if (gone.isEmpty() && come.isEmpty()) return emptyList()
        s.firedAt = now
        val body = if (come.isNotEmpty()) "New: " + come.take(3).joinToString(" · ") { it.take(120) } else "Gone: " + gone.take(3).joinToString(" · ") { it.take(120) }
        return listOf(WatchNews("p${seen.at}:${(gone + come).hashCode()}", w.id, now, w.name, body + (if (gone.size == 1 && come.size == 1) "\nBefore: " + gone[0].take(160) else ""), w.url))
    }

    /** A line without its numbers, by which one that always moves is known. */
    fun shape(l: String) = l.lowercase().replace(Regex("\\d+"), "#").trim()

    /** What went and what came, apart from [noise] and lines that only moved. */
    fun changes(old: List<String>, new: List<String>, noise: Set<String>): Pair<List<String>, List<String>> {
        val a = old.toHashSet(); val b = new.toHashSet()
        return old.filter { it !in b && shape(it) !in noise } to new.filter { it !in a && shape(it) !in noise }
    }

    // ---- when to look again

    /** The time of the next look. [zone] is the phone's own. */
    fun next(w: Watch, s: WatchState, seen: Seen?, now: Long, zone: TimeZone = TimeZone.getDefault()): Long {
        if (w.pace == Watch.BY_HAND) return Long.MAX_VALUE
        if (s.doubt > 0) return now + HOUR / 2
        var min = when (w.pace) { Watch.SAVER -> w.kind.every * 2; Watch.OFTEN -> maxOf(w.kind.least, w.kind.every / 2); else -> w.kind.every }
        if (w.kind == WatchKind.SKY && w.pace != Watch.SAVER) try {
            // Close to the time it is about, the forecast says more.
            val z = w.zone(s); val n = Instant.ofEpochMilli(now).atZone(z)
            val d = w.span.next(n)?.let { it.first.toEpochSecond() - n.toEpochSecond() }
            if (w.span.day.isNotEmpty() && d != null) { if (d in 0..6 * 3600) min = 60 else if (d > 3 * 86_400) min = 12 * 60 }
        } catch (_: Exception) {}
        var at = now + min * 60_000L
        // There is no point in asking before the source has something new.
        val fresh = seen?.next ?: 0L
        if (w.kind == WatchKind.RATE && fresh > now) at = (if (w.pace == Watch.SAVER) maxOf(at, fresh) else fresh) + 5 * 60_000L
        if (w.kind != WatchKind.RATE && w.kind != WatchKind.SKY && w.kind != WatchKind.AIR) at = night(at, zone)
        return at
    }

    /** Nobody needs a shop looked at while they sleep. */
    fun night(at: Long, zone: TimeZone): Long {
        val c = Calendar.getInstance(zone).apply { timeInMillis = at }
        if (c.get(Calendar.HOUR_OF_DAY) >= 6) return at
        c.set(Calendar.HOUR_OF_DAY, 6); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0)
        return c.timeInMillis
    }

    /** It didn't work. What was known stays as it is. */
    fun fail(w: Watch, s: WatchState, t: Trouble, now: Long) {
        s.tryAt = now; s.fails++; s.why = t.why.name; s.trouble = t.say(w)
        val wait = maxOf(t.retry, if (t.why == Why.OFFLINE) HOUR / 4 else (HOUR / 2) shl minOf(s.fails - 1, 5))
        s.next = if (w.pace == Watch.BY_HAND) Long.MAX_VALUE else now + minOf(wait, 24 * HOUR)
    }

    /** True once its time is over, however it went. */
    fun past(w: Watch, s: WatchState, now: Long): Boolean {
        if (w.until in 1..now) return true
        if (w.kind != WatchKind.SKY || w.span.day.isEmpty() || w.span.again) return false
        return w.span.next(Instant.ofEpochMilli(now).atZone(w.zone(s))) == null
    }

    enum class Mood { NEW, STARTING, FINE, MET, OLD, OFFLINE, HELP, PAUSED, DONE, PAST, OTHER }

    /** How a watch is doing, in one word. */
    fun mood(w: Watch, s: WatchState, unread: Int, now: Long): Mood = when {
        w.other -> Mood.OTHER
        w.over == "past" -> Mood.PAST
        unread > 0 && !w.paused -> Mood.NEW
        w.over.isNotEmpty() -> Mood.DONE
        w.paused -> Mood.PAUSED
        s.why.isNotEmpty() && Why.of(s.why).let { it != null && it.needsUser } || s.fails >= 4 && s.why != Why.OFFLINE.name -> Mood.HELP
        s.okAt == 0L && s.why.isEmpty() -> Mood.STARTING
        s.why == Why.OFFLINE.name -> Mood.OFFLINE
        s.fails > 0 || (w.pace != Watch.BY_HAND && now - s.okAt > maxOf(3L * w.kind.every * 60_000L, 26 * HOUR)) -> Mood.OLD
        s.met == 1 -> Mood.MET
        else -> Mood.FINE
    }
}
