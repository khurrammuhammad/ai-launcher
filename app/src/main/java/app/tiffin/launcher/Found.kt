package app.tiffin.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.provider.Settings

/** What else search can find: things inside apps, pages of the phone's settings and AI Launcher's own. */
object Found {
    @Volatile private var shortcuts: List<Pair<ShortcutInfo, String>> = emptyList()
    @Volatile private var at = 0L

    /** Every shortcut apps publish, read at most once a minute. Needs to be the home app, and is empty without it. */
    private fun all(ctx: Context): List<Pair<ShortcutInfo, String>> {
        val now = android.os.SystemClock.elapsedRealtime()
        if (at != 0L && now - at < 60_000) return shortcuts
        at = now
        val la = AppRepo.launcherApps(ctx)
        shortcuts = la.profiles.flatMap { u ->
            try {
                la.getShortcuts(LauncherApps.ShortcutQuery().setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED), u) ?: emptyList()
            } catch (_: Exception) { emptyList() }
        }.filter { it.isEnabled }.mapNotNull { s ->
            val e = AppRepo.apps.firstOrNull { it.pkg == s.`package` && it.user == s.userHandle } ?: return@mapNotNull null
            s to (e.home?.let { "${e.label}, ${it.lowercase()}" } ?: e.label)
        }
        return shortcuts
    }

    fun shortcuts(store: Store, q: String): List<Hit.Shortcut> {
        if (q.length < 2) return emptyList()
        return all(store.ctx).filter { (s, _) -> AppRepo.apps.any { it.pkg == s.`package` && it.user == s.userHandle && it.key !in store.hidden } }
            .map { it to maxOf(Search.match(it.first.shortLabel?.toString() ?: "", q), if (it.first.longLabel != null) Search.match(it.first.longLabel.toString(), q) else 0) }
            .filter { it.second >= 3 }.sortedByDescending { it.second }.distinctBy { it.first.second + it.first.first.shortLabel }.take(4).map { Hit.Shortcut(it.first.first, it.first.second) }
    }

    private class Page(val name: String, val words: String, val action: String)
    private val phone = listOf(
        Page("Wi-Fi", "wifi internet network", Settings.ACTION_WIFI_SETTINGS), Page("Bluetooth", "headphones earbuds pair", Settings.ACTION_BLUETOOTH_SETTINGS),
        Page("Mobile network", "sim data roaming 5g", Settings.ACTION_NETWORK_OPERATOR_SETTINGS), Page("Data usage", "mobile data", Settings.ACTION_DATA_USAGE_SETTINGS),
        Page("Aeroplane mode", "airplane flight mode", Settings.ACTION_AIRPLANE_MODE_SETTINGS), Page("NFC", "contactless pay", Settings.ACTION_NFC_SETTINGS),
        Page("VPN", "private network", Settings.ACTION_VPN_SETTINGS), Page("Display", "brightness dark mode screen timeout", Settings.ACTION_DISPLAY_SETTINGS),
        Page("Sound", "volume ringtone vibration", Settings.ACTION_SOUND_SETTINGS), Page("Battery saver", "power saving battery", Settings.ACTION_BATTERY_SAVER_SETTINGS),
        Page("Storage", "space files", Settings.ACTION_INTERNAL_STORAGE_SETTINGS), Page("Location", "gps", Settings.ACTION_LOCATION_SOURCE_SETTINGS),
        Page("Security", "screen lock fingerprint face pin", Settings.ACTION_SECURITY_SETTINGS), Page("Privacy", "permissions", Settings.ACTION_PRIVACY_SETTINGS),
        Page("Accessibility", "talkback text size", Settings.ACTION_ACCESSIBILITY_SETTINGS), Page("Date and time", "clock time zone", Settings.ACTION_DATE_SETTINGS),
        Page("Language", "locale region", Settings.ACTION_LOCALE_SETTINGS), Page("Keyboard", "input typing", Settings.ACTION_INPUT_METHOD_SETTINGS),
        Page("Apps", "uninstall manage applications", Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS), Page("Default apps", "browser home app", Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
        Page("Do not disturb", "silent quiet focus", "android.settings.ZEN_MODE_SETTINGS"), Page("Cast", "screen mirror tv", Settings.ACTION_CAST_SETTINGS),
        Page("About phone", "model android version", Settings.ACTION_DEVICE_INFO_SETTINGS), Page("Developer options", "usb debugging", Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
        Page("Usage access", "screen time permission", Settings.ACTION_USAGE_ACCESS_SETTINGS), Page("Notification access", "dots listener", Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))

    private class Own(val name: String, val words: String, val glyph: String, val go: (Context) -> Intent)
    private fun page(p: String) = { c: Context -> SettingsActivity.of(c, p) }
    private fun act(k: Class<*>) = { c: Context -> Intent(c, k) }
    private val ours = listOf(
        Own("Launcher settings", "ai launcher preferences options", "tune", page(SettingsActivity.MAIN)), Own("Drawer settings", "app drawer shelves columns work hours", "grid", page(SettingsActivity.DRAWER)),
        Own("Home screen settings", "size tiles order lock layout dock", "home", page(SettingsActivity.HOME)), Own("Wallpaper & icons settings", "appearance look theme reduce transparency glass studio", "palette", page(SettingsActivity.LOOK)),
        Own("At a glance", "weather clock greeting rates screen time", "sun", page(SettingsActivity.GLANCE)), Own("News settings", "feed discover topics", "news", page(SettingsActivity.NEWS)),
        Own("Hidden apps", "unhide", "hide", page(SettingsActivity.HIDDEN)), Own("Currencies", "exchange rates money", "swap", page(SettingsActivity.CURRENCIES)),
        Own("Icons", "icon pack themed rename", "palette", act(IconsActivity::class.java)), Own("Search bar settings", "pill lens voice", "search", act(SearchBarActivity::class.java)),
        Own("Quick actions", "tile", "bolt", act(QuickActionActivity::class.java)), Own("Ask AI settings", "ai services answers claude openai chatgpt gemini grok meta perplexity openrouter cursor typingmind ollama api key model chats", "spark", act(AnswersActivity::class.java)), Own("AI usage and cost", "spending tokens money price bill models", "chart", act(UsageActivity::class.java)),
        Own("City for weather", "location place", "place", act(CityActivity::class.java)), Own("Backup", "restore save layout", "undo", act(BackupActivity::class.java)),
        Own("Sync with Google Drive", "cloud", "cloud", act(SyncActivity::class.java)), Own("AI Launcher permissions", "access", "lock", act(PermissionsActivity::class.java)),
        Own("AI Watch", "watches monitor alert track price stock keep an eye", "watch", act(WatchActivity::class.java)), Own("AI Watch settings", "watches quiet hours summary digest", "watch", act(WatchSettingsActivity::class.java)),
        Own("Create with AI", "card widget countdown list note clock habit new", "spark", act(MakerActivity::class.java)))

    fun settings(ctx: Context, q: String): List<Hit.Setting> {
        if (q.length < 3) return emptyList()
        val s = q.removeSuffix(" settings").ifEmpty { q }
        fun score(name: String, words: String) = maxOf(Search.match(name, s).let { if (it == 1) 0 else it }, if (words.split(' ').any { it.startsWith(s) } || (s.contains(' ') && words.contains(s))) 3 else 0)
        val own = ours.map { it to score(it.name, it.words) }.filter { it.second >= 3 }.map { (o, n) -> n to Hit.Setting(o.name, "AI Launcher", o.glyph) { it.startActivity(o.go(it)) } }
        val out = phone.map { it to score(it.name, it.words) }.filter { it.second >= 3 && ctx.packageManager.resolveActivity(Intent(it.first.action), 0) != null }
            .map { (p, n) -> n to Hit.Setting(p.name, "Phone settings", "gear") { a -> try { a.startActivity(Intent(p.action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { a.toast("Can't open that") } } }
        return (own + out).sortedByDescending { it.first }.take(4).map { it.second }
    }

    /** A sentence that asks to be told when something happens. */
    fun look(store: Store, query: String): Hit.Look? = try { WatchSay.hear(query, WatchHere.of(store))?.takeIf { it.sure }?.let { Hit.Look(it) } } catch (_: Exception) { null }

    /** A sentence that AI Launcher can act on: a card, a folder or a setting. */
    fun make(store: Store, model: ShelfModel, query: String): Hit.Make? {
        if (query.trim().length < 4) return null
        val p = try { Describe.local(store, model, query) } catch (_: Exception) { null } ?: return null
        return when (val s = p.steps.singleOrNull()) {
            is Step.Card -> Hit.Make(p, "Add: ${s.spec.name()}", "${s.spec.kind.title} card on your home screen", s.spec.kind.glyph)
            is Step.Folder -> Hit.Make(p, "Add folder: ${s.name}", if (s.shelf != null) "Keeps up with that shelf" else s.apps.joinToString { it.label }, "folder")
            is Step.Change -> if (s.option.get(store) == s.value) null else Hit.Make(p, "${s.option.name}: ${s.option.label(s.value)}", "Change it now", s.option.glyph)
            null -> if (p.stacked) Hit.Make(p, "Add a stack", p.steps.joinToString { (it as Step.Card).spec.name() }, "pages") else null
        }
    }
}
