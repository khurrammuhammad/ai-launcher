package app.tiffin.launcher

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max

/** Text on the accent colour. */
const val ON_ACCENT = 0xFF0D1B30.toInt()

/** One thing to read or choose at a time: a heading, the choices, and the buttons fixed at the bottom. */
abstract class GuidePage : PageActivity() {
    private lateinit var footer: LinearLayout
    private lateinit var track: LinearLayout

    override fun title() = ""

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        root.removeViewAt(0)
        track = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        root.addView(track, 0, LinearLayout.LayoutParams(-1, dpi(4)).apply { setMargins(dpi(22), dpi(16), dpi(22), dpi(8)) })
        footer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(14), dpi(8), dpi(14), dpi(8)) }
        root.addView(footer, foot())
        // Nothing takes the keyboard by itself when a page opens.
        root.isFocusableInTouchMode = true
        root.setOnApplyWindowInsetsListener { _, i ->
            val s = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            root.setPadding(s.left, s.top, s.right, max(s.bottom, i.getInsets(WindowInsets.Type.ime()).bottom))
            WindowInsets.CONSUMED
        }
    }

    private fun foot() = LinearLayout.LayoutParams(column().width, -2).apply { gravity = Gravity.CENTER_HORIZONTAL }
    override fun onConfigurationChanged(c: android.content.res.Configuration) { super.onConfigurationChanged(c); footer.layoutParams = foot() }

    protected fun progress(at: Int, of: Int) {
        track.removeAllViews()
        for (n in 0 until of) track.addView(View(this).apply { background = rect(if (n <= at) ACCENT else 0x26FFFFFF, dp(2f)) },
            LinearLayout.LayoutParams(0, -1, 1f).apply { marginEnd = if (n < of - 1) dpi(4) else 0 })
    }

    protected fun hero(col: LinearLayout, glyph: String, title: String, sub: String) {
        val badge = FrameLayout(this).apply { background = rect(0x24A9CBFF, dp(22f)) }
        badge.addView(ImageView(this).apply { setImageDrawable(Glyph(glyph, ACCENT)) }, FrameLayout.LayoutParams(dpi(34), dpi(34), Gravity.CENTER))
        col.addView(badge, LinearLayout.LayoutParams(dpi(68), dpi(68)).apply { setMargins(dpi(8), dpi(20), 0, dpi(20)) })
        col.addView(text(this, title, 27f, look.text, true).apply { setPadding(dpi(8), 0, dpi(8), 0); isAccessibilityHeading = true })
        col.addView(text(this, sub, 16f, look.sub).apply { setPadding(dpi(8), dpi(10), dpi(8), dpi(18)); setLineSpacing(0f, 1.12f) })
    }

    protected fun point(col: LinearLayout, glyph: String, s: String) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dpi(8), dpi(9), dpi(8), dpi(9)) }
        r.addView(ImageView(this).apply { setImageDrawable(Glyph(glyph, ACCENT)) }, LinearLayout.LayoutParams(dpi(20), dpi(20)).apply { marginEnd = dpi(14); topMargin = dpi(1) })
        r.addView(text(this, s, 15f, look.text).apply { setLineSpacing(0f, 1.1f) }, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(r)
    }

    protected fun buttons(primary: String, go: () -> Unit, secondary: String? = null, other: () -> Unit = {}) {
        footer.removeAllViews()
        fun button(s: String, tap: () -> Unit): TextView = text(this, s, 16f, look.text, true).apply {
            gravity = Gravity.CENTER
            setOnClickListener { tap() }
        }
        footer.addView(button(primary, go).apply {
            setTextColor(ON_ACCENT)
            background = ripple(0x33000000, rect(ACCENT, dp(27f)))
        }, LinearLayout.LayoutParams(-1, dpi(54)))
        if (secondary != null) footer.addView(button(secondary, other).apply {
            setTextColor(ACCENT)
            background = ripple(look.press, rect(Color.TRANSPARENT, dp(24f)), rect(-1, dp(24f)))
        }, LinearLayout.LayoutParams(-1, dpi(48)).apply { topMargin = dpi(4) })
    }
}

/** Everything AI Launcher can ask for, with the words that come before each question. */
enum class Ask(val glyph: String, val short: String, val title: String, val why: String, val points: List<Pair<String, String>>, val button: String) {
    USAGE(
        "chart", "Usage access", "See which apps you use most",
        "With Usage access, AI Launcher can suggest your most-used apps, give them the bigger tiles and show your screen time.",
        listOf(
            "check" to "AI Launcher reads app names and how long each one was open. It can't see what you do inside an app.",
            "home" to "It stays on this phone.",
            "list" to "Without it, AI Launcher goes by how often you open apps from AI Launcher.",
        ),
        "Open Usage access",
    ),
    LOCATION(
        "place", "Location", "Weather and air quality where you are",
        "AI Launcher uses your approximate location for the weather and air quality line under the clock, and for nothing else.",
        listOf(
            "web" to "The position is sent to Open-Meteo, the free weather service AI Launcher uses. There is no account or name with it.",
            "check" to "It's only read while your home screen is open.",
            "home" to "Without it, you can type in a city instead.",
        ),
        "Allow location",
    ),
    CONTACTS(
        "person", "Contacts", "Find people in search too",
        "With access to your contacts, a search in the app drawer shows people next to your apps.",
        listOf(
            "check" to "Names are only read while you search.",
            "home" to "They stay on this phone.",
            "list" to "Without it, search simply leaves people out.",
        ),
        "Allow contacts",
    ),
    SLEEP(
        "moon", "Double tap to sleep", "Double tap to turn the screen off",
        "Double-tap an empty spot on the home screen and the phone goes to sleep. Android only lets an accessibility service do this, so AI Launcher has a small one.",
        listOf(
            "check" to "It turns the screen off when you double-tap. It also notices when another home screen opens by mistake, and brings yours back.",
            "home" to "It can't read your screen, and your fingerprint still unlocks the phone.",
            "list" to "On the next screen, open AI Launcher (it may be under Installed apps) and switch it on.",
        ),
        "Open Accessibility",
    ),
    BADGES(
        "chat", "Notification dots", "See which apps want your attention",
        "With notification access, AI Launcher puts a small orange dot on apps that have a notification waiting.",
        listOf(
            "check" to "AI Launcher only looks at which app a notification is from. It never reads or keeps the text. On an unfolded phone, the same access shows what is playing.",
            "home" to "It stays on this phone.",
            "list" to "Without it, everything else works the same.",
        ),
        "Open notification access",
    );

    /** False in the build that leaves out the service this needs, so that Google Play Protect lets it be installed. */
    fun built(ctx: Context): Boolean {
        val c = when (this) { SLEEP -> SleepService::class.java; BADGES -> BadgeService::class.java; else -> return true }
        return try { ctx.packageManager.getServiceInfo(android.content.ComponentName(ctx, c), PackageManager.ComponentInfoFlags.of(0)); true } catch (_: PackageManager.NameNotFoundException) { false }
    }

    fun on(ctx: Context): Boolean = built(ctx) && when (this) {
        USAGE -> Rank.hasUsageAccess(ctx)
        LOCATION -> granted(ctx, Manifest.permission.ACCESS_COARSE_LOCATION)
        CONTACTS -> granted(ctx, Manifest.permission.READ_CONTACTS)
        SLEEP -> SleepService.instance != null ||
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)?.contains(ctx.packageName + "/") == true
        BADGES -> ctx.packageName in androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(ctx)
    }

    /** Both of these are switched on in Android's settings, which can refuse apps that didn't come from a store. */
    val inSettings get() = this == USAGE || this == SLEEP || this == BADGES

    fun request(act: Activity) {
        when (this) {
            USAGE -> open(act, Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:${act.packageName}")), Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            SLEEP -> open(act, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            BADGES -> open(act, Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, android.content.ComponentName(act, BadgeService::class.java).flattenToString()),
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            LOCATION -> ask(act, Manifest.permission.ACCESS_COARSE_LOCATION)
            CONTACTS -> ask(act, Manifest.permission.READ_CONTACTS)
        }
    }

    /** After two refusals Android stops showing its question, so the way in is the App info page. */
    private fun ask(act: Activity, permission: String) {
        val sp = Store.get(act).sp
        val key = "asked_$name"
        if (sp.getBoolean(key, false) && !act.shouldShowRequestPermissionRationale(permission) && sp.getBoolean("refused_$name", false)) appInfo(act)
        else act.requestPermissions(arrayOf(permission), REQUEST + ordinal)
        sp.edit().putBoolean(key, true).apply()
    }

    /** Called with the answer to [ask]. */
    fun answered(act: Activity) {
        val p = if (this == LOCATION) Manifest.permission.ACCESS_COARSE_LOCATION else Manifest.permission.READ_CONTACTS
        Store.get(act).sp.edit().putBoolean("refused_$name", !on(act) && !act.shouldShowRequestPermissionRationale(p)).apply()
    }

    companion object {
        const val REQUEST = 700

        /** What this build can ask for. */
        fun offered(ctx: Context) = entries.filter { it.built(ctx) }

        private fun granted(ctx: Context, p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

        fun appInfo(act: Activity) = open(act, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${act.packageName}")))

        fun open(act: Activity, vararg tries: Intent) {
            for (i in tries) try { act.startActivity(i); return } catch (_: Exception) {}
        }
    }
}

/** The words for one permission, on a page or as a step of the setup. */
fun PageActivity.restrictedNote(col: LinearLayout) {
    note(col, "If the switch is grey or Android says “Restricted setting”: open App info, tap ⋮ in the corner, choose “Allow restricted settings”, then try again. Android does this for apps that don't come from a store.")
    col.addView(pill("App info") { Ask.appInfo(this) }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dpi(8); bottomMargin = dpi(12) })
}

/** Says what a permission is for, before Android asks for it. "Not now" is always there. */
class ExplainActivity : GuidePage() {
    private val ask by lazy { Ask.valueOf(intent.getStringExtra("ask") ?: Ask.USAGE.name) }
    private var waiting = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        waiting = b?.getBoolean("waiting") ?: false
    }
    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putBoolean("waiting", waiting) }

    override fun onResume() {
        super.onResume()
        if (waiting && ask.on(this)) done()
    }

    override fun fill(col: LinearLayout) {
        progress(0, 0)
        hero(col, ask.glyph, ask.title, ask.why)
        for ((g, s) in ask.points) point(col, g, s)
        if (ask.on(this)) {
            note(col, "This is on.")
            buttons("Done", { finish() }, "Turn it off in Android's settings") { if (ask.inSettings) ask.request(this) else Ask.appInfo(this) }
        } else {
            if (ask.inSettings) restrictedNote(col)
            buttons(ask.button, { waiting = true; ask.request(this) }, "Not now") {
                if (ask == Ask.SLEEP) store.sleepSkipped = true
                finish()
            }
        }
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r)
        if (code != Ask.REQUEST + ask.ordinal || r.isEmpty()) return
        ask.answered(this)
        if (ask.on(this)) done() else build()
    }

    private fun done() {
        if (isFinishing) return
        if (ask == Ask.SLEEP) store.sleepSkipped = false
        if (ask == Ask.LOCATION) store.weatherJson = null
        store.save()
        finish()
    }

    companion object {
        fun of(ctx: Context, ask: Ask): Intent = Intent(ctx, ExplainActivity::class.java).putExtra("ask", ask.name)
    }
}

/** What AI Launcher may use, and what each thing is for. */
class PermissionsActivity : PageActivity() {
    override fun title() = "Permissions"
    override fun fill(col: LinearLayout) {
        note(col, "AI Launcher works without any of these. Tap one to see what it's for.")
        card(col, null) {
            for (a in Ask.offered(this@PermissionsActivity)) link(a.short, if (a.on(this@PermissionsActivity)) "On" else "Off") { startActivity(ExplainActivity.of(this@PermissionsActivity, a)) }
        }
    }
}
