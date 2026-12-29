package app.tiffin.launcher

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.RSAPublicKey

/** Signing in, against a pretend service that follows the documentation of the real ones. */
class AccountsTest {
    private lateinit var web: ServerSocket
    private val base get() = "http://127.0.0.1:${web.localPort}"
    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val forms = ArrayList<Pair<String, Map<String, String>>>()
    private var reply: (Map<String, String>) -> Pair<Int, String> = { 500 to "" }

    @Before fun open() {
        web = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        Thread { while (true) { val s = try { web.accept() } catch (_: Exception) { break }; s.use { serve(it) } } }.apply { isDaemon = true }.start()
    }
    @After fun close() = web.close()

    private fun serve(s: Socket) {
        val i = s.getInputStream().buffered()
        fun line(): String { val b = StringBuilder(); while (true) { val c = i.read(); if (c < 0 || c == 10) break; if (c != 13) b.append(c.toChar()) }; return b.toString() }
        val path = line().split(' ')[1]; var n = 0
        while (true) { val l = line(); if (l.isEmpty()) break; if (l.lowercase().startsWith("content-length:")) n = l.substringAfter(':').trim().toInt() }
        val q = Accounts.query(i.readNBytes(n).decodeToString())
        val (code, text) = if (path == "/keys") 200 to jwks() else { forms.add(path to q); reply(q) }
        s.getOutputStream().apply { write("HTTP/1.1 $code X\r\nContent-Length: ${text.toByteArray().size}\r\nConnection: close\r\n\r\n$text".toByteArray()); flush() }
    }

    private fun jwks(): String {
        val k = pair.public as RSAPublicKey
        return JSONObject().put("keys", JSONArray().put(JSONObject().put("kty", "RSA").put("kid", "k1").put("n", SignIn.b64(k.modulus.toByteArray())).put("e", SignIn.b64(k.publicExponent.toByteArray())))).toString()
    }
    private fun jwt(nonce: String, sub: String = "u1", aud: String = "oaiapp_1", iss: String = "https://issuer", exp: Long = System.currentTimeMillis() / 1000 + 3600): String {
        val s = SignIn.b64("""{"alg":"RS256","kid":"k1"}""".toByteArray()) + "." + SignIn.b64(JSONObject().put("iss", iss).put("aud", aud).put("sub", sub).put("nonce", nonce).put("exp", exp).put("email", "a@b.c").toString().toByteArray())
        return s + "." + SignIn.b64(Signature.getInstance("SHA256withRSA").run { initSign(pair.private); update(s.toByteArray()); sign() })
    }
    private fun door() = Door(Service.OPENAI, "https://auth/authorize", "$base/token", "openid chatgpt.tokens.use.direct", "127.0.0.1", "/auth/callback", "https://issuer", "$base/keys", "", "https://api/v1", "dynamic", "chatgpt.tokens.use.direct")
    private fun tokens(id: String, scope: String = "openid chatgpt.tokens.use.direct") = 200 to JSONObject().put("access_token", "acc").put("refresh_token", "ref").put("id_token", id).put("expires_in", 3600).put("scope", scope).toString()

    private fun visit(u: String): Int = (URL(u).openConnection() as HttpURLConnection).run { connectTimeout = 3000; readTimeout = 5000; responseCode }
    /** Starts [s], comes back the way a browser would, and gives the result or what went wrong. */
    private fun run(s: SignIn, extra: (Map<String, String>) -> String): Pair<Login?, String?> {
        var l: Login? = null; var e: String? = null
        val t = Thread { try { l = s.finish() } catch (x: Exception) { e = x.message } }.apply { start() }
        val q = Accounts.query(s.url.substringAfter('?'))
        visit(q.getValue("redirect_uri") + "?" + extra(q)); t.join(8000)
        return l to e
    }

    @Test fun firstSignIn() {
        val s = SignIn(door(), "dynamic", phone = "urn:uuid:1", port = 0)
        val q = Accounts.query(s.url.substringAfter('?'))
        assertEquals("AI Launcher", q["agent_name_hint"]); assertEquals("urn:uuid:1", q["ext_agent_host_id"]); assertEquals("S256", q["code_challenge_method"]); assertEquals("https://api/v1", q["resource"])
        assertTrue(q["redirect_uri"]!!.matches(Regex("http://127\\.0\\.0\\.1:\\d+/auth/callback")))
        reply = { tokens(jwt(q["nonce"]!!)) }
        val (l, e) = run(s) { "code=abc&state=${it["state"]}&client_id=oaiapp_1" }
        assertNull(e); assertEquals("acc", l!!.access); assertEquals("ref", l.refresh); assertEquals("oaiapp_1", l.client); assertEquals("a@b.c", l.who); assertEquals("u1", l.sub)
        val f = forms.single().second
        assertEquals("authorization_code", f["grant_type"]); assertEquals("oaiapp_1", f["client_id"]); assertEquals(q["redirect_uri"], f["redirect_uri"])
        assertEquals(q["code_challenge"], SignIn.b64(MessageDigest.getInstance("SHA-256").digest(f["code_verifier"]!!.toByteArray())))
        val back = Login.from(JSONObject(l.toJson().toString()))
        assertEquals(l.access + l.refresh + l.until + l.client + l.id, back.access + back.refresh + back.until + back.client + back.id)
    }

    @Test fun strangersAreIgnored() {
        val s = SignIn(door(), "dynamic", port = 0); val q = Accounts.query(s.url.substringAfter('?'))
        reply = { tokens(jwt(q["nonce"]!!)) }
        var l: Login? = null
        val t = Thread { l = s.finish() }.apply { start() }
        val at = q["redirect_uri"]!!
        assertEquals(404, visit("$at?code=x&state=wrong&client_id=oaiapp_9")); assertEquals(404, visit(at.replace("/auth/callback", "/favicon.ico")))
        assertEquals(200, visit("$at?code=x&state=${q["state"]}&client_id=oaiapp_1")); t.join(8000)
        assertEquals("oaiapp_1", l!!.client); assertEquals(1, forms.size)
    }

    @Test fun whatGoesWrong() {
        fun go(client: String = "dynamic", expect: String = "", id: (String) -> String = { jwt(it) }, scope: String = "openid chatgpt.tokens.use.direct", back: String = "code=abc&client_id=oaiapp_1"): String {
            val s = SignIn(door(), client, expect = expect, port = 0)
            val n = Accounts.query(s.url.substringAfter('?')).getValue("nonce"); reply = { tokens(id(n), scope) }
            val (l, e) = run(s) { "$back&state=${it["state"]}" }
            assertNull(l); return e!!
        }
        assertTrue(go(back = "error=access_denied").contains("didn't allow"))
        assertTrue(go(back = "code=abc").contains("didn't finish"))
        assertTrue(go(client = "oaiapp_2").contains("another sign-in"))
        assertTrue(go(expect = "u2").contains("another ChatGPT account"))
        assertTrue(go(scope = "openid").contains("use your plan"))
        assertTrue(go(back = "code=abc&client_id=oaiapp_1&iss=https%3A%2F%2Fevil").contains("didn't come from"))
        for (bad in listOf<(String) -> String>({ jwt("other") }, { jwt(it, aud = "x") }, { jwt(it, iss = "x") }, { jwt(it, exp = 1000) }, { jwt(it).dropLast(8) + "AAAAAAAA" })) assertTrue(go(id = bad).contains("couldn't be checked"))
    }

    @Test fun cancelling() {
        val s = SignIn(door(), "dynamic", port = 0); var e: String? = null
        val t = Thread { try { s.finish() } catch (x: Exception) { e = x.message } }.apply { start() }
        Thread.sleep(100); s.cancel(); t.join(3000); assertEquals("", e)
    }

    @Test fun renewing() {
        val old = Login("a", "r-very-long-refresh-token", 0, "oaiapp_1", "", "a@b.c", "u1", "id"); var kept: Login? = null; var times = 0
        val keep = { l: Login? -> kept = l; times++; Unit }
        reply = { 200 to """{"access_token":"a2","refresh_token":"r2","expires_in":3600}""" }
        assertEquals("a2", Accounts.renew(door(), old, keep).access); assertEquals("r2", kept!!.refresh); assertEquals("id", kept!!.id)
        forms.single().second.let { assertEquals("refresh_token", it["grant_type"]); assertEquals("oaiapp_1", it["client_id"]); assertEquals("https://api/v1", it["resource"]) }
        reply = { 503 to "" }
        try { Accounts.renew(door(), old, keep); fail() } catch (e: AiError) { assertEquals(1, times) }
        reply = { 400 to """{"error":"invalid_grant","error_description":"No r-very-long-refresh-token"}""" }
        try { Accounts.renew(door(), old, keep); fail() } catch (e: AiError) { assertEquals(2, times); assertNull(kept); assertTrue(e.message!!.contains("Sign in again")) }
        reply = { 400 to """{"error":"other","error_description":"No r-very-long-refresh-token"}""" }
        try { Accounts.renew(door(), old, keep); fail() } catch (e: AiError) { assertFalse(e.message!!.contains("r-very")) }
    }

    @Test fun microsoft() {
        val d = Door.microsoft("")
        assertTrue(d.authorize.startsWith("https://login.microsoftonline.com/organizations/oauth2/v2.0/")); assertEquals(7, d.scopes.split(' ').count { it.startsWith("https://graph.microsoft.com/") })
        val s = SignIn(Door(Service.COPILOT, d.authorize, "$base/token", d.scopes, "localhost", "/"), "app-1", port = 0)
        val q = Accounts.query(s.url.substringAfter('?')); assertTrue(q["redirect_uri"]!!.matches(Regex("http://localhost:\\d+"))); assertNull(q["agent_name_hint"])
        reply = { tokens(jwt(q["nonce"]!!, aud = "app-1"), "") }
        var l: Login? = null; val t = Thread { l = s.finish() }.apply { start() }
        visit(q["redirect_uri"]!!.replace("localhost", "127.0.0.1") + "/?code=x&state=${q["state"]}&session_state=1"); t.join(8000)
        assertEquals("app-1", l!!.client)
    }
}
