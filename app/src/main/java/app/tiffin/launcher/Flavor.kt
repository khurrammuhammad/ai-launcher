package app.tiffin.launcher

import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.telephony.TelephonyManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Currency
import java.util.Locale

/** The build for everyone. It starts empty, and each phone's owner fills it in during setup. */
object Flavor {
    /** Permissions are explained on their own screens, so nothing is asked for on the home screen. */
    const val ASK_ON_START = false
    /** Looking up a place name would send the location to one more service, so the line says "your area". */
    const val PLACE_NAMES = false
    /** Work hours are off until someone sets them. */
    const val WORK_HOURS = false
    /** Setup saves the real choice, starting with the dollar and the phone's own currency. */
    const val CURRENCIES = "USD"
    /** Apps with a fixed shelf on top of the general list. */
    val APPS = listOf(Categories.PHONE to "app.tiffin.launcher app.tiffin.launcher2")

    fun name(store: Store) = store.userName

    /** Where the weather is for while the phone's location is off. */
    fun place(store: Store): Place? = store.city
    fun weatherSearch(store: Store) =
        if (locationWorks(store.ctx)) "weather" else store.city?.name?.let { "weather $it" } ?: "weather"
    fun ratesSearch(store: Store) = store.baseCurrency.lowercase().let { b -> lineCurrencies(store).firstOrNull()?.let { "$b to ${it.lowercase()}" } ?: "$b exchange rate" }
    /** Everything is shown against the base currency, so that one is left out of the line. */
    fun lineCurrencies(store: Store) = store.currencies.filter { it != store.baseCurrency }

    fun resumed(act: HomeActivity) {
        if (!act.store.setupDone) act.startActivity(Intent(act, SetupActivity::class.java))
    }

    fun weatherTap(act: HomeActivity): Boolean {
        if (act.store.city != null || locationWorks(act) && act.store.weatherJson != null) return false
        act.startActivity(Intent(act, CityActivity::class.java))
        return true
    }

    fun explainContacts(act: HomeActivity): Boolean { act.startActivity(ExplainActivity.of(act, Ask.CONTACTS)); return true }

    /** After "Skip" a double tap does nothing. Launcher settings can still turn it on. */
    fun explainSleep(act: HomeActivity): Boolean {
        if (!act.store.sleepSkipped) act.startActivity(ExplainActivity.of(act, Ask.SLEEP))
        return true
    }

    fun settings(act: PageActivity, col: LinearLayout) {
        val store = act.store
        fun go(c: Class<*>) = act.startActivity(Intent(act, c))
        act.card(col, "Quick action") {
            link("Quick action tile", if (store.qaHidden) "Hidden" else QuickAction.label(store)) { go(QuickActionActivity::class.java) }
        }
        act.card(col, "Ask AI page") {
            link("AI services", Models.connected(store).let { l -> if (l.isEmpty()) "Claude, OpenAI, Gemini, Grok and more, with your own keys" else l.joinToString(", ") { it.title } }) { go(AnswersActivity::class.java) }
            toggle("AI papers and news", "From Hugging Face and Hacker News, when you open the page", store.aiReading) { store.aiReading = it }
        }
        act.card(col, "You") {
            link("Name in the greeting", store.userName.ifEmpty { "None" }, false) { nameDialog(act) }
            link("City for weather", if (locationWorks(act)) "Your location" else store.city?.name?.substringBefore(',') ?: "Not set") { go(CityActivity::class.java) }
        }
        act.card(col, "AI Launcher") {
            link("Permissions", "${Ask.entries.count { it.on(act) }} of ${Ask.entries.size} on") { go(PermissionsActivity::class.java) }
            link("Sync with Google Drive", "Carry your layout over to other phones") { go(SyncActivity::class.java) }
            link("Backup", "Save or restore your layout and settings") { go(BackupActivity::class.java) }
            link("About", "Version ${versionOf(act)}") { go(AboutActivity::class.java) }
        }
    }

    private fun nameDialog(act: PageActivity) {
        val box = FrameLayout(act).apply { setPadding(act.dpi(24), act.dpi(8), act.dpi(24), 0) }
        val input = EditText(act).apply {
            setSingleLine(true); hint = "Your name"; setText(act.store.userName); setSelection(text.length)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PERSON_NAME or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        box.addView(input, FrameLayout.LayoutParams(-1, -2))
        MaterialAlertDialogBuilder(act).setTitle("Name in the greeting").setView(box)
            .setPositiveButton("Save") { _, _ -> act.store.userName = input.text.toString().trim(); act.store.save(); act.build() }
            .setNegativeButton("Cancel", null)
            .show()
    }
}

/** True when the phone can say where it is: allowed for AI Launcher, and switched on. */
fun locationWorks(ctx: Context) = Ask.LOCATION.on(ctx) && ctx.getSystemService(LocationManager::class.java).isLocationEnabled

fun versionOf(ctx: Context): String = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""

/** The currency of the phone's own country: the SIM card's, then the network's, then the one in the language settings. */
fun localCurrency(ctx: Context): String {
    val tm = ctx.getSystemService(TelephonyManager::class.java)
    for (c in listOf(tm?.simCountryIso, tm?.networkCountryIso, Locale.getDefault().country)) {
        if (c.isNullOrEmpty()) continue
        try { Currency.getInstance(Locale("", c.uppercase()))?.let { return it.currencyCode } } catch (_: IllegalArgumentException) {}
    }
    return "USD"
}

// ---- what only this build remembers

var Store.setupDone: Boolean
    get() = sp.getBoolean("setupDone", false)
    set(v) = sp.edit().putBoolean("setupDone", v).apply()
/** The setup page to come back to when the Home button is pressed halfway. */
var Store.setupStep: String?
    get() = sp.getString("setupStep", null)
    set(v) = sp.edit().putString("setupStep", v).apply()
/** The apps picked in setup, before they are put on the home screen. Null until the page has been shown. */
var Store.setupApps: List<String>?
    get() = sp.getString("setupApps", null)?.split('\n')?.filter { it.isNotEmpty() }
    set(v) = sp.edit().putString("setupApps", v?.joinToString("\n")).apply()
var Store.userName: String
    get() = sp.getString("userName", "") ?: ""
    set(v) = sp.edit().putString("userName", v).apply()
var Store.sleepSkipped: Boolean
    get() = sp.getBoolean("sleepSkipped", false)
    set(v) = sp.edit().putBoolean("sleepSkipped", v).apply()
/** The city typed in by hand. The old weather goes with the old city. */
var Store.city: Place?
    get() {
        val p = sp.getString("city", null)?.split('|') ?: return null
        return if (p.size == 3) Place(p[0].toDoubleOrNull() ?: return null, p[1].toDoubleOrNull() ?: return null, p[2]) else null
    }
    set(v) {
        sp.edit().putString("city", v?.let { "${it.lat}|${it.lon}|${it.name}" }).apply()
        weatherJson = null
        save()
    }
var Store.qaHidden: Boolean
    get() = sp.getBoolean("qaHidden", false)
    set(v) = sp.edit().putBoolean("qaHidden", v).apply()
/** The label typed by hand. Empty = the name of what it opens. */
var Store.qaLabel: String
    get() = sp.getString("qaLabel", "") ?: ""
    set(v) = sp.edit().putString("qaLabel", v).apply()
/** One of [Glyph.ACTIONS]. Empty = the icon of what it opens. */
var Store.qaIcon: String
    get() = sp.getString("qaIcon", "") ?: ""
    set(v) = sp.edit().putString("qaIcon", v).apply()
/** "http…" = a web link; "app:<key>" = an app; "sc:<package>/<id>@<user>" = an app's shortcut; "do:<name>" = something AI Launcher does itself. */
var Store.qaTarget: String?
    get() = sp.getString("qaTarget", "do:ai")
    set(v) = sp.edit().putString("qaTarget", v).apply()
var Store.qaName: String
    get() = sp.getString("qaName", "Ask AI") ?: ""
    set(v) = sp.edit().putString("qaName", v).apply()
