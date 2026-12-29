package app.tiffin.launcher

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.graphics.drawable.Drawable
import android.net.Uri
import android.provider.Settings
import android.util.Patterns
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** The wide tile on the home screen: a tap does one thing of the owner's choice, holding it lists some more. */
class CentreTile(private val act: HomeActivity, look: Look) {
    private val store = act.store
    val shown get() = !store.qaHidden
    val view = TileView(act, look).apply {
        setOnClickListener { open(it) }
        setOnLongClickListener { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); act.quickMenu(this); true }
    }
    private var look = look
    private var drawn: String? = null

    init { refresh() }

    fun refresh() {
        val now = "${store.qaTarget}|${store.qaLabel}|${store.qaName}|${store.qaIcon}|${look.text}|${store.themed}"
        if (now == drawn) return
        drawn = now
        view.label = QuickAction.label(store)
        view.icon = QuickAction.icon(act, act.pal, look.text)
        view.contentDescription = view.label
        view.invalidate()
    }

    fun applyLook(look: Look) { this.look = look; view.applyLook(look); refresh() }

    fun edit() = act.startActivity(Intent(act, QuickActionActivity::class.java))

    fun open(v: View, t: String? = store.qaTarget) {
        when {
            t == null -> edit()
            t.startsWith("do:") -> act.quickDo(t)
            t.startsWith("http") -> act.openUrl(t)
            t.startsWith("app:") -> {
                val e = AppRepo.findByKey(t.removePrefix("app:"))
                if (e != null) AppRepo.launch(act, e, v) else { act.toast("That app isn't installed any more"); edit() }
            }
            else -> {
                val s = QuickAction.shortcut(act, t)
                when {
                    s != null -> AppRepo.startShortcut(act, s, v)
                    !QuickAction.isHome(act) -> act.toast("Make AI Launcher your home app to use app shortcuts")
                    else -> { act.toast("That shortcut isn't there any more"); edit() }
                }
            }
        }
    }

    companion object {
        /** The app on the tile, so it isn't suggested a second time. */
        fun app(store: Store): String? = store.qaTarget?.takeIf { it.startsWith("app:") && !store.qaHidden }?.removePrefix("app:")
    }
}

object QuickAction {
    const val EMPTY = "Add a quick action"

    /** Things AI Launcher can do by itself: key, name and icon. */
    val BUILT_IN = listOf(
        Triple("do:ai", "Ask AI", "spark"), Triple("do:voice", "Talk to AI", "mic"), Triple("do:lens", "Google Lens", "scan"),
        Triple("do:torch", "Torch", "light"), Triple("do:timer", "New timer", "clock"), Triple("do:event", "New event", "calendar"),
        Triple("do:discover", "Discover", "web"),
    )
    private fun builtIn(t: String?) = BUILT_IN.firstOrNull { it.first == t }

    /** One line of the list that opens when the tile is held. */
    class More(val target: String, val name: String)
    var Store.qaMore: List<More>
        get() = try {
            val a = org.json.JSONArray(sp.getString("qaMore", null) ?: throw NoSuchElementException())
            List(a.length()) { a.getJSONObject(it).let { o -> More(o.getString("t"), o.getString("n")) } }
        } catch (_: Exception) { BUILT_IN.drop(1).take(5).map { More(it.first, it.second) } }
        set(v) { sp.edit().putString("qaMore", org.json.JSONArray().also { a -> v.forEach { a.put(org.json.JSONObject().put("t", it.target).put("n", it.name)) } }.toString()).apply() }

    fun label(store: Store) = store.qaLabel.trim().ifEmpty { if (store.qaTarget == null) EMPTY else store.qaName.ifEmpty { EMPTY } }

    /** Null = the tile draws its plus. */
    fun icon(ctx: Context, pal: Pal, color: Int): Drawable? {
        val store = Store.get(ctx)
        return if (store.qaIcon.isNotEmpty()) Glyph(store.qaIcon, color) else iconOf(ctx, pal, color, store.qaTarget)
    }

    fun iconOf(ctx: Context, pal: Pal, color: Int, t: String?): Drawable? {
        val store = Store.get(ctx)
        return when {
            t == null -> null
            t.startsWith("do:") -> Glyph(builtIn(t)?.third ?: "star", color)
            t.startsWith("http") -> Glyph("web", color)
            t.startsWith("app:") -> AppRepo.findByKey(t.removePrefix("app:"))?.let { IconCache.forApp(ctx, it, pal, store.themed) } ?: Glyph("star", color)
            else -> shortcut(ctx, t)?.let { AppRepo.shortcutIcon(ctx, it) } ?: Glyph("star", color)
        }
    }

    fun opens(ctx: Context): String {
        val store = Store.get(ctx)
        val t = store.qaTarget ?: return "Nothing yet"
        return if (t.startsWith("http")) t else store.qaName
    }

    fun isHome(ctx: Context): Boolean = ctx.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_HOME)

    fun homeRequest(ctx: Context): Intent {
        val rm = ctx.getSystemService(RoleManager::class.java)
        return if (rm.isRoleAvailable(RoleManager.ROLE_HOME)) rm.createRequestRoleIntent(RoleManager.ROLE_HOME) else Intent(Settings.ACTION_HOME_SETTINGS)
    }

    private const val FLAGS = LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED

    /** "sc:<package>/<id>@<user>". The id may hold any letter, so it is cut from both ends. */
    fun key(s: ShortcutInfo, serial: Long) = "sc:${s.`package`}/${s.id}@$serial"

    fun shortcut(ctx: Context, key: String): ShortcutInfo? = try {
        val k = key.removePrefix("sc:")
        val q = LauncherApps.ShortcutQuery().setPackage(k.substringBefore('/')).setShortcutIds(listOf(k.substringAfter('/').substringBeforeLast('@'))).setQueryFlags(FLAGS)
        ctx.getSystemService(LauncherApps::class.java).getShortcuts(q, AppRepo.userByKey(ctx, k.substringAfterLast('@').toLong()))?.firstOrNull { it.isEnabled }
    } catch (_: Exception) {
        null
    }

    /** Every shortcut the installed apps offer, in the order of the app names. */
    fun shortcuts(ctx: Context): List<Pair<AppEntry, ShortcutInfo>> = try {
        val la = ctx.getSystemService(LauncherApps::class.java)
        val q = LauncherApps.ShortcutQuery().setQueryFlags(FLAGS)
        val all = la.profiles.flatMap { u -> try { la.getShortcuts(q, u) ?: emptyList() } catch (_: Exception) { emptyList() } }
        val apps = AppRepo.apps.associateBy { it.pkg to it.user }
        all.filter { it.isEnabled }.mapNotNull { s -> apps[s.`package` to s.userHandle]?.let { it to s } }
            .sortedWith(compareBy({ it.first.label.lowercase() }, { it.second.rank }))
            .distinctBy { Triple(it.second.`package`, it.second.id, it.first.serial) }
    } catch (_: Exception) {
        emptyList()
    }

    // ---- the editor, shared by the setup and Launcher settings

    fun editor(act: PageActivity, col: LinearLayout) {
        val store = act.store
        val look = act.look
        val tile = TileView(act, look).apply { setTier(TileView.CENTRE, TileView.RECT, false); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        fun preview() {
            tile.label = label(store); tile.icon = icon(act, act.pal, look.text); tile.alpha = if (store.qaHidden) 0.35f else 1f; tile.invalidate()
        }
        preview()
        col.addView(tile, LinearLayout.LayoutParams(act.dpi(176), act.dpi(82)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = act.dpi(10); bottomMargin = act.dpi(16) })

        val t = store.qaTarget
        val onTile = { target: String, name: String -> set(act, target, name) }
        act.card(col, "A tap opens") {
            link("One of AI Launcher's own", if (t?.startsWith("do:") == true) store.qaName else "Ask AI, torch, timer and more") { pickBuiltIn(act, onTile) }
            link("A web link", if (t?.startsWith("http") == true) t else "A page you use every day") { webDialog(act, onTile) }
            link("An app", if (t?.startsWith("app:") == true) store.qaName else "Any app on this phone") { pickApp(act, onTile) }
            link("An app's shortcut", if (t?.startsWith("sc:") == true) store.qaName else "Such as New note or Scan") { pickShortcut(act, onTile) }
        }
        act.card(col, "Holding it lists") {
            val more = store.qaMore
            for (m in more) row(m.name, null, iconOf(act, act.pal, look.text, m.target) ?: Glyph("star", look.text)).addView(act.pill("Remove") { store.qaMore = more.filter { it !== m }; act.build() })
            if (more.size < 8) link("Add another", "Up to eight") {
                val add = { target: String, name: String -> store.qaMore = store.qaMore.filter { it.target != target } + More(target, name); act.build() }
                val kinds = listOf(PickRow("do", "One of AI Launcher's own", "Ask AI, torch, timer and more"), PickRow("web", "A web link"), PickRow("app", "An app"), PickRow("sc", "An app's shortcut", "Such as New note or Scan"))
                showPicker(act, act.pal, "Add a quick action", kinds, false) { k ->
                    when (k.firstOrNull()) { "do" -> pickBuiltIn(act, add); "web" -> webDialog(act, add); "app" -> pickApp(act, add); "sc" -> pickShortcut(act, add) }
                }
            }
        }
        act.card(col, "Label") {
            box.setPadding(act.dpi(14), act.dpi(14), act.dpi(14), act.dpi(4))
            act.field(box, if (t == null) EMPTY else store.qaName, store.qaLabel, android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) { s ->
                store.qaLabel = s; store.save(); preview()
            }.contentDescription = "Label"
        }
        act.card(col, "Icon") {
            val grid = GridLayout(act).apply { columnCount = 7; setPadding(act.dpi(8), act.dpi(8), act.dpi(8), act.dpi(8)) }
            val cells = ArrayList<Pair<String, View>>()
            fun mark() { for ((n, v) in cells) { v.background = ripple(look.press, rect(if (n == store.qaIcon) 0x3DA9CBFF else 0, act.dp(16f)), rect(-1, act.dp(16f))); v.isSelected = n == store.qaIcon } }
            fun cell(name: String, d: Drawable?, said: String) {
                val v = FrameLayout(act).apply {
                    contentDescription = said
                    addView(ImageView(act).apply { setImageDrawable(d) }, FrameLayout.LayoutParams(act.dpi(24), act.dpi(24), Gravity.CENTER))
                    setOnClickListener { store.qaIcon = name; store.save(); mark(); preview() }
                }
                cells.add(name to v)
                grid.addView(v, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply { width = 0; height = act.dpi(48) })
            }
            val saved = store.qaIcon
            store.qaIcon = ""
            val own = icon(act, act.pal, look.text) ?: Glyph("plus", look.text)
            store.qaIcon = saved
            cell("", own, "Its own icon")
            for (g in Glyph.ACTIONS) cell(g, Glyph(g, look.text), g)
            mark()
            box.addView(grid, LinearLayout.LayoutParams(-1, -2))
        }
        act.card(col, null) {
            toggle("Show on the home screen", "Without it, your apps close up the space", !store.qaHidden) { store.qaHidden = !it; store.save(); preview() }
        }
    }

    private fun set(act: PageActivity, target: String, name: String) {
        val store = act.store
        store.qaTarget = target; store.qaName = name; store.qaHidden = false
        store.save()
        act.build()
    }

    private fun pickBuiltIn(act: PageActivity, done: (String, String) -> Unit) {
        val rows = BUILT_IN.map { PickRow(it.first, it.second, null, Glyph(it.third, act.pal.onSurface)) }
        showPicker(act, act.pal, "Choose an action", rows, false) { k -> builtIn(k.firstOrNull())?.let { done(it.first, it.second) } }
    }

    private fun webDialog(act: PageActivity, done: (String, String) -> Unit) {
        val box = FrameLayout(act).apply { setPadding(act.dpi(24), act.dpi(8), act.dpi(24), 0) }
        val input = EditText(act).apply {
            setSingleLine(true); hint = "example.com"
            setText(act.store.qaTarget?.takeIf { it.startsWith("http") } ?: "")
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        box.addView(input, FrameLayout.LayoutParams(-1, -2))
        val d = MaterialAlertDialogBuilder(act).setTitle("Web link").setView(box).setPositiveButton("Save", null).setNegativeButton("Cancel", null).show()
        input.requestFocus()
        // The dialog stays open until the address makes sense.
        d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val s = input.text.toString().trim()
            val url = if (s.contains("://")) s else "https://$s"
            if (!url.startsWith("http") || !Patterns.WEB_URL.matcher(url).matches()) { input.error = "Type a web address, such as example.com"; return@setOnClickListener }
            d.dismiss()
            done(url, Uri.parse(url).host?.removePrefix("www.") ?: url)
        }
    }

    private fun pickApp(act: PageActivity, done: (String, String) -> Unit) {
        val rows = AppRepo.visible(act.store).map { PickRow(it.key, it.label, if (it.work) "Work profile" else null, IconCache.forApp(act, it, act.pal, act.store.themed)) }
        showPicker(act, act.pal, "Choose an app", rows, false) { keys ->
            AppRepo.findByKey(keys.firstOrNull() ?: return@showPicker)?.let { done("app:${it.key}", it.label) }
        }
    }

    private fun pickShortcut(act: PageActivity, done: (String, String) -> Unit) {
        if (!isHome(act)) {
            MaterialAlertDialogBuilder(act).setTitle("Make AI Launcher your home app first")
                .setMessage("Android only shows apps' shortcuts to the home app you use. Choose AI Launcher on the next screen, then come back here.")
                .setPositiveButton("Continue") { _, _ -> act.startActivityForResult(homeRequest(act), 0) }
                .setNegativeButton("Not now", null).show()
            return
        }
        val all = shortcuts(act)
        if (all.isEmpty()) { MaterialAlertDialogBuilder(act).setMessage("None of your apps offers a shortcut yet.").setPositiveButton("OK", null).show(); return }
        val rows = all.map { (e, s) -> PickRow(key(s, e.serial), (s.shortLabel ?: s.longLabel ?: e.label).toString(), e.label, AppRepo.shortcutIcon(act, s) ?: IconCache.forApp(act, e, act.pal, act.store.themed)) }
        showPicker(act, act.pal, "Choose a shortcut", rows, false) { keys ->
            rows.firstOrNull { it.key == keys.firstOrNull() }?.let { done(it.key, it.title) }
        }
    }
}

class QuickActionActivity : PageActivity() {
    override fun title() = "Quick action"
    override fun onCreate(b: android.os.Bundle?) { super.onCreate(b); root.isFocusableInTouchMode = true }
    override fun fill(col: LinearLayout) = QuickAction.editor(this, col)
}
