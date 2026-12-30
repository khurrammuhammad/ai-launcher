package app.tiffin.launcher

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.net.InetAddress

class WatchNetTest {
    private lateinit var s: java.net.ServerSocket
    private var asked: String? = null
    private val base get() = "http://127.0.0.1:${s.localPort}"
    private val pages = HashMap<String, Triple<Int, String, List<String>>>()
    /** A web server just big enough for these. */
    @Before fun start() {
        fun on(p: String, code: Int, body: String, vararg h: String) { pages[p] = Triple(code, body, h.toList()) }
        on("/ok", 200, "hello", "ETag: \"1\""); on("/gone", 404, "x"); on("/busy", 429, "x", "Retry-After: 120"); on("/bad", 503, "x"); on("/no", 403, "x")
        on("/spent", 403, "x", "x-ratelimit-remaining: 0", "x-ratelimit-reset: ${System.currentTimeMillis() / 1000 + 600}"); on("/in", 401, "x")
        on("/move", 302, "", "Location: /ok"); on("/loop", 302, "", "Location: /loop"); on("/big", 200, "a".repeat(5000))
        s = java.net.ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
        Thread { try { while (true) s.accept().use { c ->
            val r = c.getInputStream().bufferedReader(); val path = r.readLine()?.split(' ')?.get(1); asked = null
            while (true) { val l = r.readLine() ?: break; if (l.isEmpty()) break; if (l.startsWith("If-None-Match:", true)) asked = l.substringAfter(':').trim() }
            val (code, body, h) = pages[path] ?: Triple(404, "", emptyList())
            val same = code == 200 && asked == "\"1\""
            c.getOutputStream().write((listOf("HTTP/1.1 ${if (same) 304 else code} X", "Connection: close", "Content-Length: ${if (same) 0 else body.length}") + h).joinToString("\r\n", postfix = "\r\n\r\n${if (same) "" else body}").toByteArray())
        } } catch (_: java.io.IOException) {} }.apply { isDaemon = true; start() }
    }
    @After fun stop() = s.close()
    private fun get(p: String, tag: String = "", most: Int = 4000) = Web.get(base + p, tag, most, guard = false)
    private fun fails(p: String) = try { get(p); null } catch (e: Trouble) { e }

    @Test fun answers() {
        get("/ok").let { assertEquals("hello", it.body); assertEquals("\"1\"", it.tag); assertFalse(it.same) }
        get("/ok", "\"1\"").let { assertTrue(it.same); assertEquals("\"1\"", asked) }
        assertEquals("hello", get("/move").body)
    }
    /** A link that leads somewhere else than last time brings a new page, even if both pages carry the same mark. */
    @Test fun movedElsewhere() {
        val t = get("/move").tag; assertTrue(get("/move", t).same)
        pages["/new"] = Triple(200, "other", listOf("ETag: \"1\"")); pages["/move"] = Triple(302, "", listOf("Location: /new"))
        get("/move", t).let { assertFalse(it.same); assertEquals("other", it.body) }
    }
    @Test fun refusals() {
        assertEquals(Why.GONE, fails("/gone")!!.why); assertEquals(Why.SERVER, fails("/bad")!!.why); assertEquals(Why.BLOCKED, fails("/no")!!.why); assertEquals(Why.LOGIN, fails("/in")!!.why)
        fails("/busy")!!.let { assertEquals(Why.LIMIT, it.why); assertEquals(120_000L, it.retry) }
        fails("/spent")!!.let { assertEquals(Why.LIMIT, it.why); assertTrue(it.retry in 590_000L..600_000L) }
        assertEquals(Why.BIG, fails("/big")!!.why); assertEquals(Why.BAD, fails("/loop")!!.why)
        val port = s.localPort; s.close(); assertEquals(Why.OFFLINE, try { Web.get("http://127.0.0.1:$port/ok", guard = false); null } catch (e: Trouble) { e.why })
    }

    @Test fun onlyThePublicWeb() {
        for (u in listOf("http://example.com", "file:///etc/passwd", "https://localhost/x", "https://127.0.0.1/", "https://192.168.0.1/", "https://2130706433/", "https://0x7f.1/", "https://[::1]/", "https://user:pw@example.com/", "https://router.lan/", "https://example.com:8443/", "content://x/y", "javascript:alert(1)", "https://printer/")) assertNotNull(u, Guard.why(u))
        for (u in listOf("https://example.com", "https://au.store.example.com/p/1?a=b")) assertNull(u, Guard.why(u))
        for (a in listOf("10.1.2.3", "172.16.0.1", "172.31.255.255", "192.168.1.1", "127.0.0.1", "169.254.169.254", "0.0.0.0", "100.64.0.1", "224.0.0.1", "255.255.255.255", "::1", "::", "fe80::1", "fc00::1", "fd12::1", "::ffff:10.0.0.1", "64:ff9b::a00:1", "2002:a00:1::")) assertFalse(a, Guard.open(InetAddress.getByName(a)))
        for (a in listOf("1.1.1.1", "172.32.0.1", "8.8.8.8", "2606:4700:4700::1111", "64:ff9b::101:101")) assertTrue(a, Guard.open(InetAddress.getByName(a)))
        assertEquals(Why.PRIVATE, try { Web.get("https://127.0.0.1/"); null } catch (e: Trouble) { e.why })
    }

    @Test fun cleanAddresses() {
        assertEquals("https://a.example/p?id=1", Guard.clean("http://a.example/p?utm_source=x&id=1&fbclid=3#top")); assertEquals("https://a.example/p", Guard.clean("a.example/p?gclid=1"))
    }
}
