package app.tiffin.launcher

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import org.json.JSONObject
import java.text.Normalizer
import java.util.Currency
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow

/** One line in the drawer's search results. */
sealed class Hit {
    /** An answer to a sum or a currency question. [copy] is what goes on the clipboard. */
    class Answer(val title: String, val sub: String, val copy: String) : Hit()
    class App(val e: AppEntry, val shelf: String) : Hit()
    class ShelfHit(val ui: ShelfUi) : Hit()
    class Person(val name: String, val uri: Uri, val photo: Uri?) : Hit()
    class Nothing(val query: String) : Hit()
    /** Hand the words over to the user's AI assistant. */
    class Ask(val query: String, val name: String) : Hit()
    /** Hand the search over to Google or the Play Store. */
    class Web(val query: String, val play: Boolean) : Hit()
    /** Something inside an app that it offers itself, such as a new message or a playlist. */
    class Shortcut(val s: android.content.pm.ShortcutInfo, val app: String) : Hit()
    /** A page of the phone's settings, or of AI Launcher's. */
    class Setting(val title: String, val sub: String, val glyph: String, val go: (HomeActivity) -> Unit) : Hit()
    /** A sentence AI Launcher understood: a card, a folder or a setting. */
    class Make(val plan: Plan, val title: String, val sub: String, val glyph: String) : Hit()
    /** A sentence about the home screen that needs a closer look. */
    class Create(val query: String) : Hit()
    /** Something to keep an eye on. */
    class Look(val heard: WatchSay.Heard) : Hit()
    /** A timer, an alarm, an event or a switch. */
    class Do(val c: Say.Command) : Hit()
}

/** Works out sums such as "15% of 4500", "1,250 / 4" or "(3 + 4) x 2". */
object Maths {
    fun answer(q: String): Double? {
        val s = clean(q)
        if (s.none { it.isDigit() } || !s.contains(Regex("[+*/^%]|of|(?<=[\\d)% ])-"))) return null
        eval(s)?.let { return it }
        // Still typing: "1250 / " gives no answer yet, "1250 / 4 +" keeps the last good one.
        val cut = s.trimEnd().trimEnd('+', '-', '*', '/', '^', '(', '.').trimEnd()
        return if (cut != s.trimEnd() && cut.contains(Regex("[+*/^%]|(?<=\\d)\\s*-"))) eval(cut) else null
    }

    /** A plain number or a sum. */
    fun value(q: String): Double? = eval(clean(q))

    private fun clean(q: String) = q.lowercase().replace(Regex("(?<=\\d),(?=\\d{3})"), "").replace('×', '*').replace('÷', '/')
        .replace('−', '-').replace(Regex("(?<=[\\d)%\\s])x(?=[\\d(\\s])"), "*").trimEnd('=', ' ')

    private fun eval(s: String): Double? = try {
        val p = Parser(s); val v = p.sum(); if (p.done() && v.isFinite()) v else null
    } catch (_: Exception) { null }

    private class Parser(val s: String) {
        var i = 0
        /** True when the last factor was a percentage, so "200 + 10%" adds 10% of 200. */
        var percent = false
        fun ws() { while (i < s.length && s[i] == ' ') i++ }
        fun done(): Boolean { ws(); return i == s.length }
        fun take(c: Char): Boolean { ws(); if (i < s.length && s[i] == c) { i++; return true }; return false }
        fun sum(): Double {
            var v = product()
            while (true) {
                val sign = if (take('+')) 1 else if (take('-')) -1 else return v
                percent = false
                val r = product()
                v += sign * (if (percent) v * r else r)
                percent = false
            }
        }
        fun product(): Double {
            var v = power()
            while (true) {
                ws()
                if (take('*')) { v *= power(); percent = false }
                else if (take('/')) { val r = power(); v /= r; percent = false }
                else if (s.startsWith("of", i)) { i += 2; v *= power(); percent = false }
                else return v
            }
        }
        fun power(): Double {
            val b = unary()
            return if (take('^')) b.pow(power()) else b
        }
        fun unary(): Double {
            if (take('-')) return -unary()
            if (take('+')) return unary()
            var v: Double
            if (take('(')) { v = sum(); take(')'); percent = false } else {
                ws(); val a = i
                while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
                v = s.substring(a, i).toDouble()
            }
            while (take('%')) { v /= 100; percent = true }
            return v
        }
    }

    fun format(v: Double): String {
        val a = abs(v)
        if (a != 0.0 && (a >= 1e15 || a < 1e-6)) return String.format(Locale.US, "%.6g", v)
        val dec = when { a >= 1e9 -> 2; a >= 1e6 -> 4; else -> 8 }
        val s = String.format(Locale.US, "%,.${dec}f", v)
        return s.trimEnd('0').trimEnd('.').ifEmpty { "0" }.let { if (it == "-0") "0" else it }
    }
}

/** Currency names, symbols and conversion with the launcher's own exchange rates (per US dollar). */
object Money {
    val symbols = mapOf("USD" to "$", "EUR" to "€", "GBP" to "£", "JPY" to "¥", "NGN" to "₦", "INR" to "₹", "KRW" to "₩", "CNY" to "¥",
        "GHS" to "₵", "KES" to "KSh ", "TRY" to "₺", "ILS" to "₪", "VND" to "₫", "PHP" to "₱", "UAH" to "₴", "RUB" to "₽",
        "AUD" to "A$", "NZD" to "NZ$", "CAD" to "C$", "HKD" to "HK$", "SGD" to "S$")

    private val words = mapOf("naira" to "NGN", "nairas" to "NGN", "dollar" to "USD", "dollars" to "USD", "bucks" to "USD", "euro" to "EUR", "euros" to "EUR",
        "pound" to "GBP", "pounds" to "GBP", "quid" to "GBP", "yen" to "JPY", "yuan" to "CNY", "rmb" to "CNY", "rupee" to "INR", "rupees" to "INR",
        "cedi" to "GHS", "cedis" to "GHS", "rand" to "ZAR", "dirham" to "AED", "dirhams" to "AED", "riyal" to "SAR", "riyals" to "SAR",
        "lira" to "TRY", "won" to "KRW", "franc" to "CHF", "francs" to "CHF", "$" to "USD", "€" to "EUR", "£" to "GBP", "¥" to "JPY", "₦" to "NGN", "₹" to "INR")

    /** Codes Java has no name for. */
    private val extra = mapOf("GGP" to "Guernsey pound", "IMP" to "Isle of Man pound", "JEP" to "Jersey pound", "FOK" to "Faroese króna",
        "KID" to "Kiribati dollar", "TVD" to "Tuvaluan dollar", "SLE" to "Sierra Leonean leone", "VES" to "Venezuelan bolívar",
        "ZWL" to "Zimbabwean dollar", "ZWG" to "Zimbabwe gold", "CNH" to "Chinese yuan (offshore)", "XCG" to "Caribbean guilder", "CLF" to "Chilean unit of account")

    fun name(code: String): String {
        extra[code]?.let { return it }
        val n = try { Currency.getInstance(code).getDisplayName(Locale.UK) } catch (_: Exception) { code }
        return n
    }

    fun rates(store: Store): JSONObject? = try { store.ratesJson?.let { JSONObject(it) } } catch (_: Exception) { null }

    /** Every currency the rates source offers. */
    fun codes(store: Store): List<String> = rates(store)?.keys()?.asSequence()?.sorted()?.toList() ?: emptyList()

    fun amount(v: Double): String {
        val a = abs(v)
        val s = if (a == 0.0 || a >= 0.1) String.format(Locale.US, "%,.2f", v) else String.format(Locale.US, "%.5f", v)
        return if (s.contains('.') && s.endsWith("00") && a >= 0.1) s.dropLast(3) else s
    }

    fun show(code: String, v: Double) = (symbols[code] ?: "$code ") + amount(v)

    /** How much of [code] one unit of [base] buys. */
    fun rate(rates: JSONObject, base: String, code: String): Double {
        fun usd(c: String) = if (c == "USD") rates.optDouble("USD", 1.0) else rates.optDouble(c, Double.NaN)
        return usd(code) / usd(base)
    }

    fun code(w: String, rates: JSONObject): String? {
        words[w]?.let { return it }
        val up = w.uppercase()
        return if (up.length == 3 && (rates.has(up) || up == "USD")) up else null
    }

    private val shape = Regex("^([$€£¥₦₹])?\\s*([\\d.,+\\-*/()% ]*?\\d[\\d.,)% ]*?)?\\s*([km])?\\s*([$€£¥₦₹]|[a-z]{3,7})?(?:\\s+(?:to|in|into|as)(?:\\s+([$€£¥₦₹]|[a-z]*))?)?$")

    fun answers(store: Store, q: String): List<Hit.Answer> {
        val rates = rates(store) ?: return emptyList()
        val t = q.trim().lowercase()
        val m = shape.find(t) ?: return emptyList()
        val (sign, num, mult, unit, target) = m.destructured
        val from = (if (sign.isNotEmpty()) code(sign, rates) else null) ?: (if (unit.isNotEmpty()) code(unit, rates) else null) ?: return emptyList()
        val hasTo = Regex("\\s(to|in|into|as)(\\s|$)").containsMatchIn(t)
        if (num.isEmpty() && !hasTo) return emptyList()
        var n = if (num.isEmpty()) 1.0 else Maths.value(num.trim()) ?: return emptyList()
        if (mult == "k") n *= 1_000.0 else if (mult == "m") n *= 1_000_000.0
        fun rate(c: String) = if (c == "USD") rates.optDouble("USD", 1.0) else rates.optDouble(c, Double.NaN)
        val base = rate(from)
        if (base.isNaN() || base == 0.0) return emptyList()
        val to = if (target.isNotEmpty()) code(target, rates) else null
        val list = if (to != null) listOf(to) else (listOf(store.baseCurrency) + store.currencies).distinct().filter { it != from }.ifEmpty { listOf(if (from == "USD") "EUR" else "USD") }
        return list.mapNotNull { c ->
            val r = rate(c); if (r.isNaN()) return@mapNotNull null
            val v = n / base * r
            Hit.Answer(show(c, v), "${show(from, n)} in ${name(c)}  ·  1 $from = ${amount(r / base)} $c", amount(v))
        }
    }
}

object Search {
    private val ABOUT_HOME = Regex("^(add|make|create|build|set up|organi[sz]e|tidy|put|new)\\b.* |\\b(widget|card|home screen|folder|checklist|countdown)\\b")
    private val marks = Regex("\\p{Mn}+")
    fun fold(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD).replace(marks, "").lowercase().trim()

    /** 5 same, 4 starts with, 3 a word starts with, 2 contains, 1 close enough (typos), 0 no match. */
    fun match(name: String, q: String): Int {
        val n = fold(name)
        if (n == q) return 5
        if (n.startsWith(q)) return 4
        val words = n.split(Regex("[^\\p{L}\\p{Nd}]+")).filter { it.isNotEmpty() }
        if (words.any { it.startsWith(q) } || n.contains(" $q")) return 3
        if (n.replace(" ", "").startsWith(q.replace(" ", ""))) return 3
        if (q.length >= 2 && n.contains(q)) return 2
        val allowed = when { q.length >= 6 -> 2; q.length >= 4 -> 1; else -> return 0 }
        for (w in words + n) {
            // Someone still typing has only entered the start of the word.
            for (len in q.length - allowed..q.length + allowed) {
                if (len < 2) continue
                if (distance(w.take(len), q) <= allowed && w.take(1) == q.take(1)) return 1
                if (len >= w.length) break
            }
            if (allowed > 0 && abs(w.length - q.length) <= 1 && q.length >= 4 && distance(w, q) <= 1) return 1
        }
        return 0
    }

    /** Edits between two words, counting a swap of neighbours as one. */
    private fun distance(a: String, b: String): Int {
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length) {
            val c = if (a[i - 1] == b[j - 1]) 0 else 1
            var v = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + c)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) v = minOf(v, d[i - 2][j - 2] + 1)
            d[i][j] = v
        }
        return d[a.length][b.length]
    }

    /** Everything except contacts, which need a lookup off the main thread. */
    fun local(store: Store, model: ShelfModel, shelves: List<ShelfUi>, usage: UsageSnapshot, query: String): List<Hit> {
        val q = fold(query)
        if (q.isEmpty()) return emptyList()
        val out = ArrayList<Hit>()
        val money = Money.answers(store, query)
        out.addAll(money)
        if (money.isEmpty()) Maths.answer(query)?.let { out.add(Hit.Answer(Maths.format(it), query.trim().trimEnd('=').trim(), Maths.format(it))) }
        val h24 = android.text.format.DateFormat.is24HourFormat(store.ctx)
        if (out.isEmpty()) try { (Say.convert(query) ?: Say.timeIn(query, h24) ?: Say.dayMaths(query))?.let { out.add(it) } } catch (_: Exception) {}
        try { Say.command(query, h24)?.let { out.add(Hit.Do(it)) } } catch (_: Exception) {}
        val apps = AppRepo.visible(store).map { it to max(match(it.label, q), if (it.own == it.label) 0 else match(it.own, q)) }.filter { it.second > 0 }
        val rows = shelves.map { it to match(it.shelf.name, q) }
        // Guesses at typos only show when nothing was spelled right.
        val sure = apps.any { it.second > 1 } || rows.any { it.second > 1 }
        apps.filter { !sure || it.second > 1 }
            .sortedWith(compareByDescending<Pair<AppEntry, Int>> { if (it.second in 3..4) 3 else it.second }
                .thenByDescending { usage.rank(it.first.pkg) }.thenByDescending { it.second }.thenBy { it.first.label.lowercase() })
            .take(12).forEach { out.add(Hit.App(it.first, model.shelf(model.shelfOf(it.first))?.name.let { s -> (it.first.home?.let { h -> "$h, " } ?: "") + (s ?: "Utilities") })) }
        rows.filter { it.second > (if (sure) 1 else 0) }
            .sortedByDescending { it.second }.forEach { out.add(Hit.ShelfHit(it.first)) }
        out.addAll(Found.shortcuts(store, q))
        out.addAll(Found.settings(store.ctx, q))
        val look = if (out.any { it is Hit.Do }) null else Found.look(store, query)
        val make = if (look != null || out.any { it is Hit.Do }) null else Found.make(store, model, query)
        // An app that is called just that comes first, and so does an answer.
        if (look != null) out.add(0, look)
        // A rate that was just worked out is one the user may want to know about later.
        else if (money.isNotEmpty() && store.watchHints) Found.look(store, "tell me when $query")?.takeIf { it.heard.watch.kind == WatchKind.RATE && it.heard.ask == null }?.let { out.add(money.size, it) }
        else if (make != null) { if (sure) out.add(make) else out.add(out.count { it is Hit.Answer }, make) }
        else if (ABOUT_HOME.containsMatchIn(q) && q.length >= 8 && out.none { it is Hit.Do || it is Hit.Answer }) out.add(Hit.Create(query.trim()))
        return out
    }

    fun canReadContacts(ctx: Context) = ctx.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** Contacts whose name matches. Call it off the main thread. */
    fun contacts(ctx: Context, query: String): List<Hit.Person> {
        if (query.isBlank() || !canReadContacts(ctx)) return emptyList()
        return try {
            val uri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_FILTER_URI, Uri.encode(query.trim()))
            val cols = arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.LOOKUP_KEY,
                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY, ContactsContract.Contacts.PHOTO_THUMBNAIL_URI)
            val out = ArrayList<Hit.Person>()
            ctx.contentResolver.query(uri, cols, null, null, null)?.use { c ->
                while (c.moveToNext() && out.size < 6) {
                    val name = c.getString(2) ?: continue
                    out.add(Hit.Person(name, ContactsContract.Contacts.getLookupUri(c.getLong(0), c.getString(1)), c.getString(3)?.let { Uri.parse(it) }))
                }
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }
}
