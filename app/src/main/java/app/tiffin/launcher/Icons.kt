package app.tiffin.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.util.concurrent.Executors

/** An icon pack another app brings along: which picture goes with which app, and how to dress the rest. */
class IconPack(val pkg: String, private val res: Resources, private val map: Map<String, String>, private val backs: List<String>, private val mask: String?, private val upon: String?, private val scale: Float) {
    val names: List<String> by lazy { map.values.distinct().sorted() }
    fun nameFor(e: AppEntry): String? = map["${e.pkg}/${e.cls}"]

    fun picture(name: String?): Drawable? {
        if (name.isNullOrEmpty()) return null
        for (type in listOf("drawable", "mipmap")) {
            @SuppressLint("DiscouragedApi") val id = res.getIdentifier(name, type, pkg)
            if (id != 0) try { return res.getDrawableForDensity(id, 640, null) } catch (_: Throwable) {}
        }
        return null
    }

    /** An app the pack doesn't know, on the pack's own background. Null when the pack has none. */
    fun dress(ctx: Context, e: AppEntry, d: Drawable): Drawable? {
        if (backs.isEmpty() && mask == null) return null
        val n = IconCache.SIZE
        val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val s = (n * scale).toInt(); val o = (n - s) / 2
        d.setBounds(o, o, o + s, o + s); d.draw(c)
        fun over(x: Drawable?, mode: PorterDuff.Mode) {
            x ?: return
            val layer = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
            x.setBounds(0, 0, n, n); x.draw(Canvas(layer))
            c.drawBitmap(layer, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(mode) })
        }
        over(picture(mask), PorterDuff.Mode.DST_OUT)
        if (backs.isNotEmpty()) over(picture(backs[(e.key.hashCode() and 0x7FFFFFFF) % backs.size]), PorterDuff.Mode.DST_OVER)
        over(picture(upon), PorterDuff.Mode.SRC_OVER)
        return BitmapDrawable(ctx.resources, b)
    }
}

/** How icons look: themed, original or from a pack, and what the user chose for single apps. */
object Icons {
    /** "themed", "original" or "pack", with the pack and the name of the picture in it. */
    class Own(val kind: String, val pack: String = "", val picture: String = "")

    @Volatile var names: Map<String, String> = emptyMap()
        private set
    @Volatile var own: Map<String, Own> = emptyMap()
        private set
    @Volatile var chosen = ""
        private set
    /** Goes up with every change, so screens know to draw icons and names again. */
    @Volatile var version = 0
        private set
    private var pack: IconPack? = null
    private var tried = ""

    private fun obj(sp: SharedPreferences, k: String) = try { JSONObject(sp.getString(k, "{}") ?: "{}") } catch (_: Exception) { JSONObject() }

    fun read(sp: SharedPreferences) {
        names = obj(sp, "appNames").let { o -> o.keys().asSequence().associateWith { o.optString(it) } }
        own = obj(sp, "appIcons").let { o -> o.keys().asSequence().mapNotNull { k -> o.optJSONObject(k)?.let { k to Own(it.optString("k"), it.optString("p"), it.optString("d")) } }.toMap() }
        chosen = sp.getString("iconPack", "") ?: ""
        IconCache.clear(); version++
    }

    fun choose(store: Store, pkg: String) { store.sp.edit().putString("iconPack", pkg).apply(); chosen = pkg; IconCache.clear(); version++; store.touchDrawer() }

    fun rename(store: Store, key: String, name: String) {
        names = if (name.isBlank()) names - key else names + (key to name.trim())
        store.sp.edit().putString("appNames", JSONObject(names).toString()).apply()
        AppRepo.sort(); version++; store.touchDrawer()
    }

    fun set(store: Store, key: String, o: Own?) {
        own = if (o == null) own - key else own + (key to o)
        store.sp.edit().putString("appIcons", JSONObject().also { j -> for ((k, v) in own) j.put(k, JSONObject().put("k", v.kind).put("p", v.pack).put("d", v.picture)) }.toString()).apply()
        IconCache.forget(key); version++; store.touchDrawer()
    }

    /** Icon packs on this phone, by the names of the launchers they were first made for. */
    fun packs(ctx: Context): List<Pair<String, String>> = listOf("org.adw.launcher.THEMES", "com.novalauncher.THEME", "com.gau.go.launcherex.theme").flatMap { a ->
        try { ctx.packageManager.queryIntentActivities(Intent(a), 0) } catch (_: Exception) { emptyList() }
    }.map { it.activityInfo.packageName }.distinct().map { p -> p to try { ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(p, 0)).toString() } catch (_: Exception) { p } }.sortedBy { it.second.lowercase() }

    @Synchronized private fun packOf(ctx: Context, pkg: String): IconPack? {
        if (pkg.isEmpty()) return null
        if (tried == pkg) return pack
        pack = load(ctx, pkg); tried = pkg
        return pack
    }

    /** Reads what a pack brings, or null when it isn't one. Slow, so call it off the main thread. */
    @SuppressLint("DiscouragedApi")
    fun load(ctx: Context, pkg: String): IconPack? = try {
        val res = ctx.packageManager.getResourcesForApplication(pkg)
        val map = HashMap<String, String>(); val backs = ArrayList<String>(); var mask: String? = null; var upon: String? = null; var scale = 1f
        fun read(x: XmlPullParser) {
            fun a(n: String) = x.getAttributeValue(null, n)
            while (x.next() != XmlPullParser.END_DOCUMENT) {
                if (x.eventType != XmlPullParser.START_TAG) continue
                when (x.name) {
                    "item" -> {
                        val c = a("component")?.substringAfter('{', "")?.substringBefore('}') ?: continue
                        val p = c.substringBefore('/'); val k = c.substringAfter('/', "")
                        val d = a("drawable") ?: continue
                        if (p.isNotEmpty() && k.isNotEmpty() && map.size < 60_000) map[p + "/" + (if (k.startsWith(".")) p + k else k)] = d
                    }
                    "iconback" -> for (i in 0 until x.attributeCount) if (x.getAttributeName(i).startsWith("img")) backs.add(x.getAttributeValue(i))
                    "iconmask" -> mask = a("img1") ?: a("img")
                    "iconupon" -> upon = a("img1") ?: a("img")
                    "scale" -> scale = a("factor")?.toFloatOrNull()?.coerceIn(0.3f, 1.2f) ?: 1f
                }
            }
        }
        val id = res.getIdentifier("appfilter", "xml", pkg)
        if (id != 0) res.getXml(id).use { read(it) }
        else res.assets.open("appfilter.xml").use { s -> read(XmlPullParserFactory.newInstance().newPullParser().apply { setInput(s, null) }) }
        if (map.isEmpty() && backs.isEmpty()) null else IconPack(pkg, res, map, backs, mask, upon, scale)
    } catch (_: Throwable) { null }

    /** The picture to use as it is, or null to draw the app's own icon. */
    fun custom(ctx: Context, e: AppEntry, raw: () -> Drawable?): Drawable? {
        val o = own[e.key]
        if (o?.kind == "pack") (if (o.pack == chosen) packOf(ctx, o.pack) else packLater(ctx, o.pack))?.picture(o.picture)?.let { return it }
        if (o != null && o.kind != "pack") return null
        val p = packOf(ctx, chosen) ?: return null
        return p.picture(p.nameFor(e)) ?: raw()?.let { p.dress(ctx, e, it) }
    }

    private val others = HashMap<String, IconPack?>()
    @Synchronized private fun packLater(ctx: Context, pkg: String) = others.getOrPut(pkg) { load(ctx, pkg) }

    /** A pack that was updated or removed is read again. */
    @Synchronized fun touched(pkg: String): Boolean {
        others.remove(pkg)
        if (tried != pkg && chosen != pkg) return false
        tried = ""; pack = null
        return true
    }

    fun themed(e: AppEntry, all: Boolean) = when (own[e.key]?.kind) { "themed" -> true; "original" -> false; else -> all }
}

/** Icon style for everything, or the icon and name of one app. */
class IconsActivity : PageActivity() {
    companion object { fun of(c: Context, key: String): Intent = Intent(c, IconsActivity::class.java).putExtra("app", key) }
    private val app get() = intent.getStringExtra("app")
    private val pool = Executors.newFixedThreadPool(2)
    private val ui = Handler(Looper.getMainLooper())

    override fun title() = if (app != null) "Icon and name" else "Icons"
    override fun onDestroy() { super.onDestroy(); pool.shutdownNow() }

    override fun fill(col: LinearLayout) {
        if (!AppRepo.complete) AppRepo.load(this)
        val e = app?.let { AppRepo.findByKey(it) }
        if (e != null) one(col, e) else all(col)
    }

    private fun icon(e: AppEntry) = IconCache.forApp(this, e, pal, store.themed)

    private fun all(col: LinearLayout) {
        val opens = store.opens()
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; background = rect(0xFF3C4A63.toInt(), dp(24f)); setPadding(dpi(10), 0, dpi(10), 0) }
        for (e in AppRepo.visible(store).sortedByDescending { opens[it.useKey] ?: 0.0 }.take(5)) row.addView(ImageView(this).apply { setImageDrawable(icon(e)); contentDescription = e.label; scaleType = ImageView.ScaleType.FIT_CENTER }, LinearLayout.LayoutParams(0, dpi(52), 1f))
        col.addView(row, LinearLayout.LayoutParams(-1, dpi(104)).apply { topMargin = dpi(6); bottomMargin = dpi(6) })
        val packs = Icons.packs(this)
        val name = packs.firstOrNull { it.first == Icons.chosen }?.second
        card(col, "Every app") {
            choice("Style", if (packs.isEmpty()) listOf("Themed", "Original") else listOf("Themed", "Original", "Icon pack"), if (name != null) 2 else if (store.themed) 0 else 1) { i ->
                if (i == 2) pickPack(packs) else { if (Icons.chosen.isNotEmpty()) Icons.choose(store, ""); store.themed = i == 0; IconCache.clear(); store.touchDrawer(); build() }
            }
            if (name != null) link("Icon pack", name) { pickPack(packs) }
        }
        if (packs.isEmpty()) note(col, "Icon packs made for other launchers work here too. Install one, and it shows up on this page.")
        val changed = (Icons.own.keys + Icons.names.keys).mapNotNull { AppRepo.findByKey(it) }.sortedBy { it.label.lowercase() }
        card(col, "Single apps") {
            for (e in changed) {
                val r = row(e.label, listOfNotNull(if (e.key in Icons.names) "Own name" else null, if (e.key in Icons.own) "own icon" else null).joinToString(" and ").replaceFirstChar { it.uppercase() }, icon(e))
                r.background = ripple(look.press, null, rect(-1, dp(22f))); r.setOnClickListener { startActivity(of(this@IconsActivity, e.key)) }
            }
            link("Change an app", "Its icon or its name") {
                showPicker(this@IconsActivity, pal, "Change an app", AppRepo.visible(store).map { PickRow(it.key, it.label, if (it.work) "Work profile" else null, icon(it)) }, false) { k -> k.firstOrNull()?.let { startActivity(of(this@IconsActivity, it)) } }
            }
        }
    }

    private fun pickPack(packs: List<Pair<String, String>>) = showPicker(this, pal, "Icon pack", packs.map { PickRow(it.first, it.second) }, false, setOf(Icons.chosen)) { k ->
        val p = k.firstOrNull() ?: return@showPicker
        pool.execute {
            val ok = Icons.load(this, p) != null
            ui.post { if (!isDestroyed) { if (ok) { Icons.choose(store, p) } else android.widget.Toast.makeText(this, "AI Launcher can't read that pack", android.widget.Toast.LENGTH_LONG).show(); build() } }
        }
    }

    private fun one(col: LinearLayout, e: AppEntry) {
        col.addView(ImageView(this).apply { setImageDrawable(icon(e)) }, LinearLayout.LayoutParams(dpi(92), dpi(92)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dpi(16) })
        col.addView(text(this, e.label, 20f, look.text, true).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, dpi(12)) }, LinearLayout.LayoutParams(-1, -2))
        val own = Icons.own[e.key]
        val packs = Icons.packs(this)
        card(col, null) {
            link("Name", e.label, false) { rename(e) }
            choice("Icon", listOf("As the rest", "Themed", "Original"), when (own?.kind) { null -> 0; "themed" -> 1; "original" -> 2; else -> -1 }) { i -> Icons.set(store, e.key, listOf(null, Icons.Own("themed"), Icons.Own("original"))[i]); build() }
            if (packs.isNotEmpty()) link("From an icon pack", if (own?.kind == "pack") own.picture.replace('_', ' ') else "Choose any picture") {
                if (packs.size == 1) grid(e, packs[0]) else showPicker(this@IconsActivity, pal, "Icon pack", packs.map { PickRow(it.first, it.second) }, false) { k -> packs.firstOrNull { it.first == k.firstOrNull() }?.let { grid(e, it) } }
            }
        }
        if (own != null || e.key in Icons.names) col.addView(pill("Put back as it was") { Icons.set(store, e.key, null); Icons.rename(store, e.key, ""); build() }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dpi(8) })
        note(col, "The change shows on the home screen, in the drawer and in search. The app itself isn't touched.")
    }

    private fun rename(e: AppEntry) {
        val box = FrameLayout(this).apply { setPadding(dpi(24), dpi(8), dpi(24), 0) }
        val input = EditText(this).apply { setSingleLine(true); hint = e.own; setText(e.label); setSelectAllOnFocus(true); filters = arrayOf(android.text.InputFilter.LengthFilter(30)); inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        box.addView(input, FrameLayout.LayoutParams(-1, -2))
        MaterialAlertDialogBuilder(this).setTitle("Name").setView(box)
            .setPositiveButton("Save") { _, _ -> input.text.toString().trim().let { Icons.rename(store, e.key, if (it == e.own) "" else it) }; build() }.setNegativeButton("Cancel", null).show()
    }

    /** Every picture in a pack, drawn as it scrolls into sight. */
    private fun grid(e: AppEntry, p: Pair<String, String>) {
        pool.execute {
            val pack = Icons.load(this, p.first)
            ui.post { if (!isDestroyed) if (pack != null) show(e, p.second, pack) else android.widget.Toast.makeText(this, "AI Launcher can't read that pack", android.widget.Toast.LENGTH_LONG).show() }
        }
    }

    private fun show(e: AppEntry, name: String, pack: IconPack) {
        val first = listOfNotNull(pack.nameFor(e))
        var shown = first + pack.names
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(16), dpi(4), dpi(16), 0) }
        val find = SearchField(this, pal, "Search")
        box.addView(find, LinearLayout.LayoutParams(-1, dpi(48)).apply { bottomMargin = dpi(8) })
        var dialog: androidx.appcompat.app.AlertDialog? = null
        val rv = RecyclerView(this).apply { layoutManager = GridLayoutManager(this@IconsActivity, 5) }
        val ad = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = shown.size
            override fun onCreateViewHolder(v: ViewGroup, t: Int) = object : RecyclerView.ViewHolder(ImageView(this@IconsActivity).apply {
                layoutParams = RecyclerView.LayoutParams(-1, dpi(64)); setPadding(dpi(8), dpi(8), dpi(8), dpi(8)); background = ripple(pal.onSurface, null, rect(-1, dp(16f)))
            }) {}
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
                val n = shown[i]; val v = h.itemView as ImageView
                v.tag = n; v.setImageDrawable(null); v.contentDescription = n.replace('_', ' ')
                pool.execute { val d = pack.picture(n); ui.post { if (v.tag == n) v.setImageDrawable(d) } }
                v.setOnClickListener { Icons.set(store, e.key, Icons.Own("pack", pack.pkg, n)); dialog?.dismiss(); build() }
            }
        }
        rv.adapter = ad
        box.addView(rv, LinearLayout.LayoutParams(-1, dpi(380)))
        find.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) { val q = s.toString().trim().lowercase().replace(' ', '_'); shown = if (q.isEmpty()) first + pack.names else pack.names.filter { TextUtils.indexOf(it.lowercase(), q) >= 0 }; @SuppressLint("NotifyDataSetChanged") ad.notifyDataSetChanged() }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        dialog = MaterialAlertDialogBuilder(this).setTitle(name).setView(box).setNegativeButton("Cancel", null).show()
    }
}
