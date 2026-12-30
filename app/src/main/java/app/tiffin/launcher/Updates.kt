package app.tiffin.launcher

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/** A version on GitHub, with the file for each of the two builds. */
class Release(val version: String, val day: String, val notes: String, val full: Download?, val small: Download?) {
    class Download(val url: String, val size: Long, val sha: String)
}

/** What was written about a version: its first words, and its points with their bold beginnings. */
class Notes(val intro: String, val points: List<Pair<String, String>>) {
    companion object {
        /** Reads the text of a release. The table of files and all that follows is for the website. */
        fun of(body: String): Notes {
            val intro = ArrayList<String>(); val points = ArrayList<Pair<String, String>>()
            for (raw in body.replace("\r", "").split('\n')) {
                val s = raw.trim()
                if (s.startsWith("|") || s.startsWith("```") || s.startsWith("SHA-256")) break
                if (s.isEmpty() || s.startsWith("#")) continue
                if (s.startsWith("- ") || s.startsWith("* ")) {
                    val p = s.drop(2).trim()
                    val m = Regex("^\\*\\*(.+?)\\*\\*\\s*(.*)$").find(p)
                    points.add(if (m != null) plain(m.groupValues[1]).trimEnd('.', ':') to plain(m.groupValues[2]) else "" to plain(p))
                } else if (points.isEmpty()) intro.add(plain(s))
                else if (raw.startsWith(" ")) points[points.size - 1] = points.last().let { it.first to (it.second + " " + plain(s)).trim() }
            }
            return Notes(intro.joinToString(" "), points)
        }

        private fun plain(s: String) = s.replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1").replace("**", "").replace("`", "").trim()
    }
}

/**
 * Looks on GitHub for a newer AI Launcher, once a week and whenever the user asks, and puts it in place of this one.
 * Nothing is downloaded before the user says so. A file is only handed to Android when it is the one that was published,
 * and is signed like this copy. Android checks the signature again, and keeps the layout and everything else.
 */
object Updates {
    private const val LIST = "https://api.github.com/repos/khurrammuhammad/ai-launcher/releases?per_page=20"
    const val PAGE = "https://github.com/khurrammuhammad/ai-launcher/releases"
    private const val FILES = "$PAGE/download/"
    private const val WEEK = 7 * 24 * 3_600_000L
    private const val AGAIN = 6 * 3_600_000L
    private const val MOST = 100_000_000L

    enum class Step { REST, LOOKING, LOADING, CHECKING, ASKING, INSTALLING }
    var step = Step.REST
        private set
    /** How much of the file is here, from 0 to 1. */
    var part = 0f
        private set
    /** What went wrong the last time, for the user to read. */
    var error: String? = null
        private set
    /** Something other than how far the download is. */
    var onChange: (() -> Unit)? = null
    var onPart: (() -> Unit)? = null
    /** The home screen's: there may be something to tell. */
    var onNews: (() -> Unit)? = null

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var job = 0
    private var session = -1
    private var confirm: Intent? = null
    /** The installation is taking its time. Most likely a question from the phone is waiting, or was put away without an answer. */
    var slow = false
        private set
    private val slower = Runnable { if (step == Step.INSTALLING) { slow = true; onChange?.invoke() } }
    private val stuck = Runnable { if (step == Step.INSTALLING) fail("The phone didn't finish the update. Try again.") }

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private fun folder(ctx: Context) = File(ctx.cacheDir, "update")

    fun auto(ctx: Context) = sp(ctx).getBoolean("auto", true)
    fun auto(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("auto", on).apply()
    fun last(ctx: Context) = sp(ctx).getLong("last", 0L)

    // ---- the list of versions

    /** Below zero when [a] is older than [b]. 5.10 comes after 5.9. */
    fun compare(a: String, b: String): Int {
        val x = a.split('.'); val y = b.split('.')
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = (x.getOrNull(i)?.toIntOrNull() ?: 0).compareTo(y.getOrNull(i)?.toIntOrNull() ?: 0)
            if (d != 0) return d
        }
        return 0
    }

    /** The finished versions in GitHub's answer, newest first. A file without a checksum, or from anywhere else, doesn't count. */
    fun read(json: String, files: String = FILES): List<Release> {
        val all = JSONArray(json); val out = ArrayList<Release>()
        for (i in 0 until all.length()) {
            val o = all.optJSONObject(i) ?: continue
            val v = Regex("^v?(\\d{1,4}(\\.\\d{1,4}){0,3})$").find(o.optString("tag_name"))?.groupValues?.get(1) ?: continue
            if (o.optBoolean("draft") || o.optBoolean("prerelease")) continue
            val named = HashMap<String, Release.Download>()
            val a = o.optJSONArray("assets") ?: JSONArray()
            for (j in 0 until a.length()) {
                val f = a.optJSONObject(j) ?: continue
                val sha = f.optString("digest").removePrefix("sha256:").lowercase(); val size = f.optLong("size"); val url = f.optString("browser_download_url")
                if (Regex("[0-9a-f]{64}").matches(sha) && size in 1..MOST && url.startsWith(files)) named[f.optString("name")] = Release.Download(url, size, sha)
            }
            out.add(Release(v, o.optString("published_at").take(10), if (o.isNull("body")) "" else o.optString("body"), named["AI-Launcher-$v-full.apk"], named["AI-Launcher-$v.apk"]))
        }
        return out.sortedWith { a, b -> compare(b.version, a.version) }
    }

    /** Only what [read] needs. */
    private fun brief(json: String): String {
        val all = JSONArray(json); val out = JSONArray()
        fun copy(o: JSONObject, vararg k: String) = JSONObject().also { n -> k.forEach { x -> if (o.has(x)) n.put(x, o.get(x)) } }
        for (i in 0 until all.length()) all.getJSONObject(i).let { o ->
            val a = JSONArray(); o.optJSONArray("assets")?.let { x -> for (j in 0 until x.length()) a.put(copy(x.getJSONObject(j), "name", "size", "digest", "browser_download_url")) }
            out.put(copy(o, "tag_name", "draft", "prerelease", "published_at", "body").put("assets", a))
        }
        return out.toString()
    }

    private var kept: Pair<String, List<Release>>? = null
    fun known(ctx: Context): List<Release> {
        val s = sp(ctx).getString("list", null) ?: return emptyList()
        kept?.let { if (it.first == s) return it.second }
        return (try { read(s) } catch (_: Exception) { emptyList() }).also { kept = s to it }
    }

    /** The file that takes the place of this build: the one with the services for a build that has them, else the one without. */
    fun file(ctx: Context, r: Release) = if (Ask.BADGES.built(ctx)) r.full else r.small

    /** Every version that came after this one, newest first. Empty when this is the newest, or when the newest has no file to install. */
    fun newer(ctx: Context): List<Release> {
        val mine = versionOf(ctx)
        return known(ctx).filter { compare(it.version, mine) > 0 }.dropWhile { file(ctx, it) == null }
    }

    private fun online(ctx: Context) = try {
        ctx.getSystemService(ConnectivityManager::class.java).let { m -> m.getNetworkCapabilities(m.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true }
    } catch (_: Exception) { true }

    /** The weekly look. Cheap enough to be called on every return to the home screen. */
    fun weekly(ctx: Context) {
        val p = sp(ctx); val now = System.currentTimeMillis()
        fun due(k: String, every: Long) = p.getLong(k, 0L).let { it > now || now - it >= every }
        if (step != Step.REST || !p.getBoolean("auto", true) || !due("last", WEEK) || !due("tried", AGAIN) || !online(ctx)) return
        look(ctx, false)
    }

    private fun fetch(app: Context) {
        val s = brief(Net.get(LIST))
        read(s)
        sp(app).edit().putString("list", s).putLong("last", System.currentTimeMillis()).apply()
    }

    /** Asks GitHub for the versions. A failure is only told when the user asked. */
    fun look(ctx: Context, asked: Boolean = true) {
        if (step != Step.REST) return
        val app = ctx.applicationContext
        sp(app).edit().putLong("tried", System.currentTimeMillis()).apply()
        error = null; to(Step.LOOKING)
        io.execute {
            val said = try {
                fetch(app)
                null
            } catch (e: Exception) {
                if (!online(app)) "You're offline. Connect to the internet and try again."
                else if (e.message == "HTTP 403" || e.message == "HTTP 429") "GitHub is taking a break from this network. Try again in an hour."
                else "GitHub couldn't be reached. Try again in a moment."
            }
            main.post { if (asked) error = said; to(Step.REST); onNews?.invoke() }
        }
    }

    // ---- getting it

    fun mayInstall(ctx: Context) = try { ctx.packageManager.canRequestPackageInstalls() } catch (_: Exception) { false }

    /** Downloads the newest version and installs it. */
    fun update(ctx: Context) {
        val app = ctx.applicationContext
        if (step == Step.ASKING) { confirm?.let { if (open(app, it)) return }; step = Step.REST }
        if (step != Step.REST) return
        if (newer(app).isEmpty()) return
        val again = error != null
        val me = ++job
        error = null; part = 0f; to(Step.LOADING)
        io.execute {
            var size = 0L
            try {
                // After a failure the list is read anew, in case the file was replaced since.
                if (again) try { fetch(app) } catch (_: Exception) {}
                val r = newer(app).firstOrNull()
                val f = r?.let { file(app, it) }
                if (f == null) { main.post { if (me == job) to(Step.REST) }; return@execute }
                size = f.size
                val apk = File(folder(app), "AI-Launcher-${r.version}.apk")
                if (!whole(apk, f)) load(app, f, apk, me)
                if (me != job) return@execute
                main.post { if (me == job) to(Step.CHECKING) }
                val no = wrong(app, apk)
                if (no != null) { apk.delete(); throw Said(no) }
                main.post { if (me == job) { slow = false; to(Step.INSTALLING); main.postDelayed(slower, 12_000L); main.postDelayed(stuck, 180_000L) } }
                if (me == job) install(app, apk)
            } catch (e: Exception) {
                if (me != job) return@execute
                val said = when {
                    e is Said -> e.message!!
                    app.cacheDir.usableSpace < size * 3 -> "There isn't enough free space on this phone for the update."
                    !online(app) -> "The connection was lost. Try again when you're back online."
                    else -> "The download didn't finish. Try again in a moment."
                }
                main.post { if (me == job) fail(said) }
            }
        }
    }

    /** Stops a download, or takes the file back from Android. */
    fun cancel(ctx: Context) {
        if (step != Step.LOADING && step != Step.INSTALLING) return
        if (step == Step.INSTALLING) try { ctx.packageManager.packageInstaller.abandonSession(session) } catch (_: Exception) {}
        session = -1; job++; main.removeCallbacks(stuck); to(Step.REST)
    }

    private class Said(s: String) : Exception(s)

    private fun hex(d: MessageDigest) = d.digest().joinToString("") { "%02x".format(it) }

    /** True if the file is here already, from a try that was given up. */
    private fun whole(apk: File, f: Release.Download): Boolean {
        if (apk.length() != f.size) return false
        val d = MessageDigest.getInstance("SHA-256")
        apk.inputStream().use { i -> val b = ByteArray(65536); while (true) { val n = i.read(b); if (n < 0) break; d.update(b, 0, n) } }
        return hex(d) == f.sha
    }

    private fun load(app: Context, f: Release.Download, apk: File, me: Int) {
        val dir = folder(app)
        dir.deleteRecursively(); dir.mkdirs()
        val half = File(dir, "half")
        val c = URL(f.url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", "AI-Launcher/1.0")
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            val d = MessageDigest.getInstance("SHA-256")
            var got = 0L; var shown = 0
            c.inputStream.use { i -> half.outputStream().use { o ->
                val b = ByteArray(65536)
                while (me == job) {
                    val n = i.read(b)
                    if (n < 0) break
                    got += n
                    if (got > f.size) throw Said(CHANGED)
                    d.update(b, 0, n); o.write(b, 0, n)
                    val at = (got * 100 / f.size).toInt()
                    if (at != shown) { shown = at; main.post { if (me == job && step == Step.LOADING) { part = at / 100f; onPart?.invoke() } } }
                }
            } }
            if (me != job) { half.delete(); return }
            if (got < f.size) throw IOException("cut short")
            if (hex(d) != f.sha) throw Said(CHANGED)
            if (!half.renameTo(apk)) throw IOException("rename")
        } finally { c.disconnect() }
    }

    /** Why a file can't take the place of this app, or null if it can. */
    private fun wrong(app: Context, apk: File): String? {
        val pm = app.packageManager
        val how = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
        val new = pm.getPackageArchiveInfo(apk.path, how) ?: return CHANGED
        val old = pm.getPackageInfo(app.packageName, how)
        fun by(p: android.content.pm.PackageInfo) = p.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet().orEmpty()
        return when {
            new.packageName != app.packageName || by(new).isEmpty() || by(new) != by(old) -> "This copy of AI Launcher wasn't installed from GitHub Releases, so it can't be updated from there."
            new.longVersionCode <= old.longVersionCode -> "That version isn't newer than this one."
            (new.applicationInfo?.minSdkVersion ?: 0) > android.os.Build.VERSION.SDK_INT -> "The new version needs a newer Android than this phone has."
            else -> null
        }
    }

    private fun install(app: Context, apk: File) {
        val pi = app.packageManager.packageInstaller
        // What is left of an earlier try.
        for (s in pi.mySessions) try { pi.abandonSession(s.sessionId) } catch (_: Exception) {}
        val p = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        p.setAppPackageName(app.packageName); p.setSize(apk.length())
        p.setInstallReason(PackageManager.INSTALL_REASON_USER)
        // The user has just asked for it. A phone that still wants to ask does.
        p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = pi.createSession(p)
        session = id
        pi.openSession(id).use { s ->
            s.openWrite("app", 0, apk.length()).use { o -> apk.inputStream().use { it.copyTo(o) }; s.fsync(o) }
            val back = PendingIntent.getBroadcast(app, id, Intent(app, Answer::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            s.commit(back.intentSender)
        }
    }

    private fun open(app: Context, i: Intent) = try { app.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (_: Exception) { false }

    /** What Android says about the installation. Only Android can send it. When it worked, this app has ended and starts again as the new one. */
    class Answer : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -2) != session) return
            val s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            main.removeCallbacks(stuck)
            when (s) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    confirm = i.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    to(Step.ASKING)
                    confirm?.let { open(c.applicationContext, it) }
                }
                PackageInstaller.STATUS_SUCCESS -> { confirm = null; to(Step.REST) }
                PackageInstaller.STATUS_FAILURE_ABORTED -> { confirm = null; to(Step.REST) }
                PackageInstaller.STATUS_FAILURE_BLOCKED -> fail("The phone's own protection stopped the update. AI Launcher stays as it is. You can still get the file from GitHub.")
                PackageInstaller.STATUS_FAILURE_STORAGE -> fail("There isn't enough free space on this phone for the update.")
                else -> fail("Android didn't accept the update. AI Launcher stays as it is. You can still get the file from GitHub.")
            }
        }
    }

    private fun fail(s: String) { main.removeCallbacks(stuck); confirm = null; error = s; to(Step.REST) }
    private fun to(s: Step) { step = s; onChange?.invoke() }

    // ---- telling

    /** Once per start of the app: notices that it has become a newer one, and clears away the file it came from. */
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        io.execute {
            try {
                val p = sp(app); val me = app.packageManager.getPackageInfo(app.packageName, 0)
                val was = p.getLong("ran", 0L)
                if (was == me.longVersionCode) return@execute
                val e = p.edit().putLong("ran", me.longVersionCode)
                if (was in 1 until me.longVersionCode || was == 0L && me.lastUpdateTime > me.firstInstallTime) e.putBoolean("fresh", true)
                e.apply()
                folder(app).deleteRecursively()
                main.post { onNews?.invoke() }
            } catch (_: Exception) {}
        }
    }

    /** One line for the home screen and its button, or null. A version is told when it is found, and once a week from then on. Call [told] once it was shown. */
    fun news(ctx: Context): Pair<String, String>? {
        val p = sp(ctx)
        if (p.getBoolean("fresh", false)) return "AI Launcher is now ${versionOf(ctx)}" to "What's new"
        if (!p.getBoolean("auto", true) || step != Step.REST) return null
        val r = newer(ctx).firstOrNull() ?: return null
        val at = p.getLong("toldAt", 0L); val now = System.currentTimeMillis()
        return if (p.getString("told", null) == r.version && now - at in 0 until WEEK) null else "AI Launcher ${r.version} is ready" to "Have a look"
    }

    fun told(ctx: Context) {
        val p = sp(ctx)
        if (p.getBoolean("fresh", false)) p.edit().remove("fresh").apply()
        else newer(ctx).firstOrNull()?.let { p.edit().putString("told", it.version).putLong("toldAt", System.currentTimeMillis()).apply() }
    }

    private const val CHANGED = "The file isn't the one that was published, so it was thrown away. Try again."
}
