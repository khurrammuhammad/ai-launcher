package app.tiffin.launcher

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.IOException
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

/** Where a service lets people sign in. [client] is the app's own number there, or what a first sign-in uses until it is given one. */
class Door(val service: Service, val authorize: String, val token: String, val scopes: String, val host: String, val path: String,
    val issuer: String = "", val keys: String = "", val revoke: String = "", val resource: String = "", val client: String = "", val must: String = "") {
    companion object {
        /** Sign in with ChatGPT for open-source apps: developers.openai.com/siwc/token-sharing-open-source */
        val chatGpt = Door(Service.OPENAI, "https://auth.openai.com/api/accounts/authorize", "https://auth.openai.com/api/accounts/oauth/token",
            "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct", "127.0.0.1", "/auth/callback",
            "https://auth.openai.com", "https://auth.openai.com/.well-known/jwks.json", "https://auth.openai.com/api/accounts/oauth/revoke", "https://api.openai.com/v1", "dynamic_agent_client", "chatgpt.tokens.use.direct")

        /** Microsoft Entra, for an app the user's own organisation has registered. The Copilot chat API asks for all seven of these. */
        fun microsoft(tenant: String): Door {
            val t = "https://login.microsoftonline.com/${tenant.ifEmpty { "organizations" }}/oauth2/v2.0"
            return Door(Service.COPILOT, "$t/authorize", "$t/token", "openid profile offline_access " + listOf("Sites.Read.All", "Mail.Read", "People.Read.All", "OnlineMeetingTranscript.Read.All", "Chat.Read", "ChannelMessage.Read.All", "ExternalItem.Read.All")
                .joinToString(" ") { "https://graph.microsoft.com/$it" }, "localhost", "/")
        }
    }
}

/** What a sign-in left behind. [sub] is the account's own number, [id] the token that says who it is. */
class Login(val access: String, val refresh: String, val until: Long, val client: String, val tenant: String, val who: String, val sub: String, val id: String) {
    fun toJson(): JSONObject = JSONObject().put("a", access).put("r", refresh).put("u", until).put("c", client).put("t", tenant).put("w", who).put("s", sub).put("i", id)
    companion object { fun from(o: JSONObject) = Login(o.getString("a"), o.optString("r"), o.optLong("u"), o.getString("c"), o.optString("t"), o.optString("w"), o.optString("s"), o.optString("i")) }
}

/** One try at signing in. The browser comes back to a small server that only this phone can reach, and only while this is waiting. */
class SignIn(private val door: Door, private val client: String, private val tenant: String = "", private val phone: String = "", private val expect: String = "", private val idHint: String = "", port: Int = 1455) {
    private val state = random(); private val nonce = random(); private val verifier = random()
    private val web = try { listen(port) } catch (_: IOException) { listen(0) }
    private val back = "http://${door.host}:${web.localPort}${door.path}".removeSuffix("/")
    @Volatile var cancelled = false
        private set

    private fun listen(p: Int) = ServerSocket(p, 20, InetAddress.getByName("127.0.0.1"))

    val url: String get() {
        val q = linkedMapOf("client_id" to client, "response_type" to "code", "redirect_uri" to back, "scope" to door.scopes, "state" to state, "nonce" to nonce,
            "code_challenge_method" to "S256", "code_challenge" to b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())))
        if (door.resource.isNotEmpty()) q["resource"] = door.resource
        if (phone.isNotEmpty()) q["ext_agent_host_id"] = phone
        if (door.client.isNotEmpty() && client == door.client) q["agent_name_hint"] = "AI Launcher"
        if (idHint.isNotEmpty()) q["id_token_hint"] = idHint
        if (door.service == Service.COPILOT) q["prompt"] = "select_account"
        return door.authorize + "?" + Accounts.form(q)
    }

    fun cancel() { cancelled = true; try { web.close() } catch (_: IOException) {} }

    /** Waits for the browser, then trades what it brought for the sign-in. It gives up after ten minutes. */
    fun finish(): Login = try {
        val end = System.currentTimeMillis() + 600_000
        var got: Login? = null
        while (got == null) {
            val left = end - System.currentTimeMillis()
            if (left <= 0) throw AiError("Signing in took too long. Try again")
            web.soTimeout = left.toInt()
            val s = try { web.accept() } catch (_: java.net.SocketTimeoutException) { continue } catch (e: IOException) { throw if (cancelled) AiError("") else e }
            s.use { got = hear(it) }
        }
        got!!
    } finally { try { web.close() } catch (_: IOException) {} }

    /** Null for anything that isn't the answer to this very sign-in: browsers also ask for icons, and other apps could knock. */
    private fun hear(s: Socket): Login? {
        val first = try { s.soTimeout = 2_000; line(s) } catch (_: IOException) { return null }
        val at = first.split(' ').getOrNull(1) ?: return null
        val q = Accounts.query(at.substringAfter('?', ""))
        if (!first.startsWith("GET ") || at.substringBefore('?') != door.path || q["state"] != state) { say(s, 404, "Nothing here"); return null }
        return try { trade(q).also { say(s, 200, "You're signed in. Go back to AI Launcher.") } }
        catch (e: Exception) { say(s, 200, "AI Launcher couldn't sign you in. Go back to it to see why."); throw e }
    }

    private fun line(s: Socket): String {
        val i = s.getInputStream(); val b = StringBuilder()
        while (b.length < 16_000) { val c = i.read(); if (c < 0 || c == 10) break; if (c != 13) b.append(c.toChar()) }
        return b.toString()
    }

    private fun say(s: Socket, code: Int, words: String) = try {
        val b = "<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width'><title>AI Launcher</title></head><body style='background:#14171d;color:#fff;font:18px sans-serif;display:grid;place-items:center;height:90vh;margin:24px;text-align:center'>$words</body></html>".toByteArray()
        s.getOutputStream().run { write("HTTP/1.1 $code OK\r\nContent-Type: text/html\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(b); flush() }
    } catch (_: IOException) {}

    private fun trade(q: Map<String, String>): Login {
        val name = door.service.app
        q["error"]?.let { e -> throw AiError(when {
            e == "access_denied" -> "You didn't allow it, so nothing was changed"
            else -> "$name didn't sign you in: ${(q["error_description"] ?: e).lines().first().take(220)}"
        }) }
        if (door.issuer.isNotEmpty() && q["iss"].let { it != null && it != door.issuer }) throw AiError("That answer didn't come from $name")
        // The first time, the service gives this installation a number of its own.
        val given = q["client_id"]
        val mine = if (door.client.isNotEmpty() && client == door.client) given ?: throw AiError("$name didn't finish signing you in. Try again") else client.also { if (given != null && given != it) throw AiError("That answer was for another sign-in. Try again") }
        val ask = linkedMapOf("grant_type" to "authorization_code", "client_id" to mine, "code" to (q["code"] ?: throw AiError("$name didn't finish signing you in. Try again")), "code_verifier" to verifier, "redirect_uri" to back)
        if (door.resource.isNotEmpty()) ask["resource"] = door.resource
        val o = Accounts.post(door, door.token, ask)
        val id = o.optString("id_token")
        val c = if (door.keys.isNotEmpty()) Accounts.check(id, door, mine, nonce) else Accounts.claims(id).also { if (it.optString("nonce") != nonce || it.optString("aud") != mine) throw AiError("That answer was for another sign-in. Try again") }
        if (expect.isNotEmpty() && c.optString("sub") != expect) throw AiError("That was another $name account. Choose “Use another account” to change")
        if (door.must.isNotEmpty() && door.must !in o.optString("scope").split(' ')) throw AiError("You're signed in, but $name didn't let AI Launcher use your plan. In a Business workspace an admin may have to allow it")
        return Accounts.login(o, mine, tenant, c.optString("email").ifEmpty { c.optString("preferred_username") }, c.optString("sub"), id)
    }

    companion object {
        fun b64(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
        fun random() = b64(ByteArray(32).also { SecureRandom().nextBytes(it) })
    }
}

/** What to show a service: a key, or the pass of a signed-in account when [plan] is true. */
class Pass(val key: String, val plan: Boolean)

/** Accounts that are signed in to, for services that let other apps use a subscription. They are kept the way keys are: encrypted, on this phone only. */
object Accounts {
    private fun pref(s: Service) = "${ApiKey.PREF}.${s.id}.login"
    /** The number a service gave this installation. It outlives signing out, so signing in again doesn't register another one. */
    private fun known(s: Service) = "${ApiKey.PREF}.${s.id}.client"
    private const val PHONE = ApiKey.PREF + ".phone"

    val can = setOf(Service.OPENAI, Service.COPILOT)
    fun on(store: Store, s: Service) = store.sp.contains(pref(s))
    /** Whether questions go through the account. With a key as well, that is the user's choice; one never stands in for the other by itself. */
    fun plan(store: Store, s: Service) = on(store, s) && (!ApiKey.isSet(store, s) || store.aiPlan)

    private fun saved(store: Store, s: Service) = ApiKey.open(store, pref(s))?.let { try { Login.from(JSONObject(it)) } catch (_: Exception) { null } }
    private fun save(store: Store, s: Service, l: Login) = ApiKey.seal(store, pref(s), l.toJson().toString())
    fun who(store: Store, s: Service) = saved(store, s)?.who ?: ""

    /** The organisation's app, for Microsoft: its number, then the directory. */
    fun app(store: Store): Pair<String, String> = (ApiKey.open(store, known(Service.COPILOT)) ?: "").let { it.substringBefore('|') to it.substringAfter('|', "") }
    fun setApp(store: Store, client: String, tenant: String) = ApiKey.seal(store, known(Service.COPILOT), "$client|$tenant")
    fun remembers(store: Store, s: Service) = s == Service.OPENAI && store.sp.contains(known(s))

    private fun door(s: Service, tenant: String) = if (s == Service.OPENAI) Door.chatGpt else Door.microsoft(tenant)

    // ---- signing in and out

    private val ui by lazy { Handler(Looper.getMainLooper()) }
    /** The sign-in the browser is busy with. */
    var trying: SignIn? = null
        private set

    /** Starts signing in and gives the address to open. [done] is called on the main thread, with what went wrong or null. */
    fun start(ctx: Context, store: Store, s: Service, fresh: Boolean, done: (String?) -> Unit): String {
        cancel()
        val app = ctx.applicationContext
        val t = if (s == Service.OPENAI) {
            if (!store.sp.contains(PHONE)) store.sp.edit().putString(PHONE, "urn:uuid:${java.util.UUID.randomUUID()}").apply()
            val had = if (fresh) null else ApiKey.open(store, known(s))?.split('|')
            SignIn(Door.chatGpt, had?.get(0) ?: Door.chatGpt.client, "", store.sp.getString(PHONE, "")!!, had?.getOrNull(1) ?: "", if (fresh) "" else saved(store, s)?.id ?: "")
        } else app(store).let { (c, d) -> SignIn(Door.microsoft(d), c, d) }
        trying = t
        Thread {
            var why: String? = null
            try {
                val l = t.finish()
                synchronized(this) {
                    if (t.cancelled) return@Thread
                    save(store, s, l)
                    if (s == Service.OPENAI) { ApiKey.seal(store, known(s), "${l.client}|${l.sub}"); store.aiPlan = true }
                }
            } catch (e: Exception) { why = Models.explain(s, e) }
            ui.post { if (trying === t) trying = null; if (!t.cancelled) { if (why == null) { Models.forget(app, s); Models.refresh(app, store, 0) }; done(why) } }
        }.start()
        return t.url
    }

    fun cancel() { trying?.cancel(); trying = null }

    /** Forgets the account here, and tells the service to end the sign-in. [done] hears whether that worked. */
    fun signOut(ctx: Context, store: Store, s: Service, done: (Boolean) -> Unit) {
        val app = ctx.applicationContext
        Thread {
            val ok = synchronized(this) {
                val l = saved(store, s); val d = door(s, l?.tenant ?: "")
                val told = d.revoke.isEmpty() || l == null || l.refresh.isEmpty() || (1..2).any { try { post(d, d.revoke, mapOf("token" to l.refresh, "token_type_hint" to "refresh_token", "client_id" to l.client)); true } catch (_: Exception) { false } }
                store.sp.edit().remove(pref(s)).commit()
                told
            }
            ui.post { Models.forget(app, s); Models.refresh(app, store, 0); done(ok) }
        }.start()
    }

    // ---- using it

    /** The key or pass for a question. It may have to ask the service for a new pass, so call it off the main thread. */
    fun pass(store: Store, s: Service): Pass {
        if (!plan(store, s)) return Pass(ApiKey.read(store, s) ?: if (s == Service.OWN) "" else throw AiError("Your ${s.title} key is missing. Add it in Ask AI settings"), false)
        synchronized(this) {
            val l = saved(store, s) ?: throw AiError(ended(s), 401)
            if (l.until - System.currentTimeMillis() > 120_000) return Pass(l.access, true)
            return Pass(renew(door(s, l.tenant), l) { n -> if (n == null) store.sp.edit().remove(pref(s)).commit() else save(store, s, n) }.access, true)
        }
    }

    fun ended(s: Service) = "Your ${s.app} sign-in has ended. Sign in again in Ask AI settings"

    /** Trades the refresh token for new ones. [keep] is given them, or null when the old one can never work again. */
    fun renew(d: Door, l: Login, keep: (Login?) -> Unit): Login {
        val ask = linkedMapOf("grant_type" to "refresh_token", "client_id" to l.client, "refresh_token" to l.refresh)
        if (d.resource.isNotEmpty()) ask["resource"] = d.resource
        val o = try { post(d, d.token, ask) } catch (e: AiError) {
            if (e.kind in dead) { keep(null); throw AiError(ended(d.service), 401) }
            throw e
        }
        val n = login(o, l.client, l.tenant, l.who, l.sub, o.optString("id_token").ifEmpty { l.id }, l.refresh)
        keep(n)
        return n
    }
    private val dead = setOf("invalid_grant", "invalid_refresh_token", "token_expired", "refresh_token_expired", "refresh_token_invalidated", "refresh_token_reused", "interaction_required")

    fun login(o: JSONObject, client: String, tenant: String, who: String, sub: String, id: String, had: String = ""): Login {
        val a = o.optString("access_token")
        if (a.isEmpty()) throw AiError("The sign-in came back empty. Try again")
        return Login(a, o.optString("refresh_token").ifEmpty { had }, System.currentTimeMillis() + o.optLong("expires_in", 3600) * 1000, client, tenant, who, sub, id)
    }

    // ---- the details of OAuth

    fun form(q: Map<String, String>) = q.entries.joinToString("&") { URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8") }
    fun query(s: String): Map<String, String> = try { s.split('&').filter { it.contains('=') }.associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") } } catch (_: IllegalArgumentException) { emptyMap() }

    private fun fetch(url: String, body: String?): Pair<Int, String> {
        if (!Wires.allowed(url)) throw AiError("Signing in needs https")
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000; c.readTimeout = 30_000; c.instanceFollowRedirects = false
            c.setRequestProperty("Accept", "application/json"); c.setRequestProperty("User-Agent", "AI-Launcher/1.0")
            if (body != null) {
                val b = body.toByteArray()
                c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded"); c.setFixedLengthStreamingMode(b.size)
                c.outputStream.use { it.write(b) }
            }
            val code = c.responseCode
            return code to ((if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: "")
        } finally { c.disconnect() }
    }

    /** Sends a form. An error keeps its code, and never shows what was sent. */
    fun post(d: Door, url: String, q: Map<String, String>): JSONObject {
        val (code, t) = fetch(url, form(q))
        val o = try { JSONObject(t) } catch (_: org.json.JSONException) { JSONObject() }
        if (code in 200..299) return o
        val e = o.optJSONObject("error")
        val kind = e?.optString("code") ?: o.optString("error")
        var said = (e?.optString("message") ?: o.optString("error_description")).lines().first().take(220)
        q.values.filter { it.length > 20 }.forEach { said = said.replace(it, "…") }
        throw AiError(if (code >= 500) "${d.service.app} can't sign you in right now. Try again in a moment" else "${d.service.app} refused the sign-in" + if (said.isEmpty()) "" else ": $said", code, kind)
    }

    fun claims(jwt: String): JSONObject = try { JSONObject(String(Base64.getUrlDecoder().decode(jwt.split('.')[1]))) } catch (_: Exception) { throw AiError("The sign-in couldn't be read. Try again") }

    /** Makes sure an ID token was really written by the service, for this app and this very sign-in. */
    fun check(jwt: String, d: Door, client: String, nonce: String): JSONObject {
        val bad = AiError("The sign-in couldn't be checked, so it wasn't kept. Try again")
        val p = jwt.split('.'); if (p.size != 3) throw bad
        val url = Base64.getUrlDecoder()
        val c = claims(jwt)
        val ok = try {
            val h = JSONObject(String(url.decode(p[0])))
            val k = JSONObject(fetch(d.keys, null).second).getJSONArray("keys").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.find { it.optString("kid") == h.optString("kid") && it.optString("kty") == "RSA" }
            h.optString("alg") == "RS256" && k != null && Signature.getInstance("SHA256withRSA").run {
                initVerify(KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(BigInteger(1, url.decode(k.getString("n"))), BigInteger(1, url.decode(k.getString("e"))))))
                update("${p[0]}.${p[1]}".toByteArray()); verify(url.decode(p[2]))
            }
        } catch (e: IOException) { throw e } catch (_: Exception) { false }
        val aud = c.opt("aud").let { if (it is org.json.JSONArray) (0 until it.length()).map { i -> it.optString(i) } else listOf(it?.toString()) }
        if (!ok || c.optString("iss") != d.issuer || client !in aud || c.optString("nonce") != nonce || c.optLong("exp") * 1000 < System.currentTimeMillis() - 300_000) throw bad
        return c
    }
}
