package app.tiffin.launcher

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory

/** What can go wrong with a look. Those with [needsUser] won't get better by waiting. */
enum class Why(val needsUser: Boolean = false) {
    OFFLINE, SLOW, SERVER, LIMIT, BAD, GONE(true), LOGIN(true), BLOCKED(true), SCRIPT(true), NO_PRICE(true), LOST(true), BIG(true), PRIVATE(true);
    companion object { fun of(s: String) = entries.firstOrNull { it.name == s } }
}

/** A look that didn't work. [retry] is how long the source asks to be left alone, in ms. */
class Trouble(val why: Why, val note: String = "", val retry: Long = 0L) : IOException("$why $note") {
    fun say(w: Watch): String = note.ifEmpty {
        val who = when (w.kind) { WatchKind.RATE -> "The exchange rate service"; WatchKind.SKY -> "The weather service"; WatchKind.AIR -> "The air quality service"; WatchKind.CODE -> "GitHub"; WatchKind.FEED -> "The news source"; else -> Guard.host(w.url).ifEmpty { "The site" } }
        when (why) {
            Why.OFFLINE -> "Couldn't connect. The last good value stays here"
            Why.SLOW -> "$who took too long to answer"
            Why.SERVER -> "$who has a problem right now"
            Why.LIMIT -> "$who asked for a break. The next look is later"
            Why.BAD -> "$who sent something that can't be read"
            Why.GONE -> if (w.kind == WatchKind.CODE) "There is no such project on GitHub, or it is private" else "The page is no longer there"
            Why.LOGIN -> "$who wants you to sign in, so this can't be watched"
            Why.BLOCKED -> "$who doesn't let apps read this page"
            Why.SCRIPT -> "This page only shows up in a browser, so there is nothing to read here"
            Why.NO_PRICE -> "There is no price on the page that can be read for certain"
            Why.LOST -> "What you chose is no longer on the page"
            Why.BIG -> "The page is too big to watch"
            Why.PRIVATE -> "Only public https addresses can be watched"
        }
    }
}

/** Keeps watches on the public web. A page or an AI can suggest an address, but it is this that lets it through. */
object Guard {
    /** Why [url] can't be used, or null. Doesn't go online. */
    fun why(url: String): String? {
        val u = try { URI(url) } catch (_: Exception) { return "That isn't a full web address" }
        val h = u.host?.lowercase()?.trimEnd('.')
        return when {
            u.scheme?.lowercase() != "https" -> "Only addresses that start with https can be watched"
            h.isNullOrEmpty() -> "That isn't a full web address"
            u.userInfo != null -> "An address with a password in it can't be watched"
            u.port != -1 && u.port != 443 -> "Only ordinary web addresses can be watched"
            !h.contains('.') || h.contains(':') || h.matches(Regex("[0-9.]+|0x[0-9a-f.x]+")) || h.endsWith(".local") || h.endsWith(".internal") || h.endsWith(".localhost") || h.endsWith(".lan") || h.endsWith(".home.arpa") || h.endsWith(".onion") -> "Addresses in your own network can't be watched"
            else -> null
        }
    }

    /** False for anything inside a network or a phone. */
    fun open(a: InetAddress): Boolean {
        if (a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress) return false
        val b = a.address.map { it.toInt() and 0xFF }
        if (b.size == 4) return !(b[0] == 0 || b[0] == 10 || b[0] == 127 || b[0] >= 224 || (b[0] == 100 && b[1] in 64..127) || (b[0] == 169 && b[1] == 254) || (b[0] == 172 && b[1] in 16..31) || (b[0] == 192 && b[1] == 168) || (b[0] == 192 && b[1] == 0 && b[2] == 0))
        if (b[0] and 0xFE == 0xFC) return false
        // An older address wrapped in a newer one: the mapped, translated and tunnelled kinds.
        val old = when {
            b.take(10).all { it == 0 } && b[10] == 0xFF && b[11] == 0xFF || b.take(12).all { it == 0 } || (b[0] == 0 && b[1] == 0x64 && b[2] == 0xFF && b[3] == 0x9B) -> b.takeLast(4)
            b[0] == 0x20 && b[1] == 0x02 -> b.subList(2, 6)
            else -> return true
        }
        return open(InetAddress.getByAddress(ByteArray(4) { old[it].toByte() }))
    }

    fun host(url: String): String = try { URI(url).host?.removePrefix("www.") ?: "" } catch (_: Exception) { "" }

    private val track = Regex("^(utm_.*|gclid|gbraid|wbraid|fbclid|msclkid|mc_[ce]id|igshid|srsltid|ref_src|_ga|_gl|yclid|spm|scm|sessionid|jsessionid|phpsessid|sid)$", RegexOption.IGNORE_CASE)

    /** The address without what only tells where someone came from. Adds https when it is left out. */
    fun clean(s: String): String {
        var u = s.trim().trimEnd('.', ',', ')', '"', '\'')
        if (u.startsWith("http://", true)) u = "https://" + u.substring(7) else if (!u.contains("://")) u = "https://$u"
        u = u.substringBefore('#')
        val q = u.substringAfter('?', "")
        if (q.isEmpty()) return u.trimEnd('?')
        val keep = q.split('&').filter { it.isNotEmpty() && !track.matches(it.substringBefore('=')) }
        return u.substringBefore('?') + (if (keep.isEmpty()) "" else "?" + keep.joinToString("&"))
    }
}

/** Fetches public pages: no cookies, no scripts, no signing in, and never more than a set size. */
object Web {
    class Page(val url: String, val body: String, val tag: String, val same: Boolean)
    private const val HOPS = 5

    /** Looks once more at who really answered, before anything is sent. A name can lead somewhere else than it did a moment ago. */
    private class Checked(private val by: SSLSocketFactory) : SSLSocketFactory() {
        private fun ok(s: Socket): Socket { val a = s.inetAddress; if (a != null && !Guard.open(a)) { s.close(); throw Trouble(Why.PRIVATE) }; return s }
        override fun createSocket(s: Socket, host: String?, port: Int, close: Boolean): Socket = by.createSocket(ok(s), host, port, close)
        override fun createSocket(host: String?, port: Int): Socket = ok(by.createSocket(host, port))
        override fun createSocket(host: String?, port: Int, l: InetAddress?, lp: Int): Socket = ok(by.createSocket(host, port, l, lp))
        override fun createSocket(a: InetAddress?, port: Int): Socket = ok(by.createSocket(a, port))
        override fun createSocket(a: InetAddress?, port: Int, l: InetAddress?, lp: Int): Socket = ok(by.createSocket(a, port, l, lp))
        override fun getDefaultCipherSuites(): Array<String> = by.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = by.supportedCipherSuites
    }
    private val safe by lazy { Checked(HttpsURLConnection.getDefaultSSLSocketFactory()) }

    /** [tag] is what an earlier answer was called; the server then only sends something newer. Throws [Trouble]. [guard] is only ever false in tests. */
    fun get(url: String, tag: String = "", most: Int = 3_000_000, accept: String = "*/*", guard: Boolean = true): Page {
        var at = url
        // A link can lead to another page than last time. Whether that one is newer says nothing, so it is only asked of the page the tag is from.
        val mark = tag.substringBefore('\n'); val from = tag.substringAfter('\n', url)
        try {
            for (hop in 0..HOPS) {
                if (guard) {
                    Guard.why(at)?.let { throw Trouble(Why.PRIVATE) }
                    if (InetAddress.getAllByName(URL(at).host).let { it.isEmpty() || it.any { a -> !Guard.open(a) } }) throw Trouble(Why.PRIVATE)
                }
                val c = URL(at).openConnection() as HttpURLConnection
                try {
                    if (guard && c is HttpsURLConnection && System.getProperty("https.proxyHost").isNullOrEmpty()) c.sslSocketFactory = safe
                    c.connectTimeout = 12_000; c.readTimeout = 15_000; c.instanceFollowRedirects = false; c.useCaches = false
                    c.setRequestProperty("User-Agent", "AI-Launcher/1.0"); c.setRequestProperty("Accept", accept)
                    if (at == from) { if (mark.startsWith("m:")) c.setRequestProperty("If-Modified-Since", mark.drop(2)) else if (mark.isNotEmpty()) c.setRequestProperty("If-None-Match", mark) }
                    val code = c.responseCode
                    if (code == 304) return Page(at, "", tag, true)
                    if (code in listOf(301, 302, 303, 307, 308)) {
                        val to = c.getHeaderField("Location") ?: throw Trouble(Why.BAD)
                        at = URL(URL(at), to).toString().let { if (guard && it.startsWith("http://")) "https://" + it.substring(7) else it }
                        continue
                    }
                    if (code !in 200..299) throw refused(c, code)
                    val now = c.getHeaderField("ETag") ?: c.getHeaderField("Last-Modified")?.let { "m:$it" } ?: ""
                    val name = if (now.isEmpty() || at == url) now else "$now\n$at"
                    if (c.contentLengthLong > most) throw Trouble(Why.BIG)
                    val out = ByteArrayOutputStream(); val buf = ByteArray(16_384); val end = System.nanoTime() + 40_000_000_000L
                    c.inputStream.use { i -> while (true) { val n = i.read(buf); if (n < 0) break; out.write(buf, 0, n); if (out.size() > most) throw Trouble(Why.BIG); if (System.nanoTime() > end) throw Trouble(Why.SLOW) } }
                    val set = Regex("charset=\"?([\\w-]+)", RegexOption.IGNORE_CASE).find(c.contentType ?: "")?.groupValues?.get(1)
                    val cs = try { charset(set ?: "UTF-8") } catch (_: Exception) { Charsets.UTF_8 }
                    return Page(at, String(out.toByteArray(), cs), name, false)
                } finally { c.disconnect() }
            }
            throw Trouble(Why.BAD, "The address keeps sending visitors on")
        } catch (e: Trouble) { throw e
        } catch (_: java.net.SocketTimeoutException) { throw Trouble(Why.SLOW)
        } catch (_: java.net.UnknownHostException) { throw Trouble(Why.OFFLINE)
        } catch (_: java.net.ConnectException) { throw Trouble(Why.OFFLINE)
        } catch (_: java.net.SocketException) { throw Trouble(Why.OFFLINE)
        } catch (_: java.net.MalformedURLException) { throw Trouble(Why.PRIVATE)
        } catch (e: IOException) { throw Trouble(if (e is javax.net.ssl.SSLException) Why.SERVER else Why.OFFLINE) }
    }

    private fun refused(c: HttpURLConnection, code: Int): Trouble {
        val now = System.currentTimeMillis()
        val after = c.getHeaderField("Retry-After")?.trim()?.let { r -> r.toLongOrNull()?.times(1000) ?: c.getHeaderFieldDate("Retry-After", 0L).let { if (it > now) it - now else null } }
        val spent = c.getHeaderField("x-ratelimit-remaining") == "0"
        val reset = c.getHeaderField("x-ratelimit-reset")?.toLongOrNull()?.let { it * 1000 - now }?.takeIf { it > 0 }
        return when {
            code == 429 || (code == 403 && (spent || after != null)) -> Trouble(Why.LIMIT, retry = (after ?: reset ?: 3_600_000L).coerceIn(60_000L, 86_400_000L))
            code == 404 || code == 410 -> Trouble(Why.GONE)
            code == 401 || code == 407 -> Trouble(Why.LOGIN)
            code == 403 || code == 451 -> Trouble(Why.BLOCKED)
            code >= 500 -> Trouble(Why.SERVER, retry = after ?: 0L)
            else -> Trouble(Why.BAD)
        }
    }
}
