package app.tiffin.launcher

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONArray
import org.json.JSONObject

/** Folders on the home screen: a list of apps the user chose, or a shelf of the drawer that keeps itself up to date. */
object Folders {
    fun of(apps: List<String>) = JSONObject().put("apps", JSONArray(apps)).toString()
    fun ofShelf(id: String) = JSONObject().put("shelf", id).toString()

    private fun json(i: Item) = try { JSONObject(i.data ?: "{}") } catch (_: Exception) { JSONObject() }
    fun shelf(i: Item): String? = json(i).optString("shelf").ifEmpty { null }
    fun keys(i: Item): List<String> = json(i).optJSONArray("apps")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList()

    /** An update can rename the screen behind an icon, so the app is what counts. */
    fun entry(key: String): AppEntry? = AppRepo.findByKey(key)
        ?: AppRepo.find(key.substringBefore('/'), key.substringAfter('/').substringBeforeLast('@'), key.substringAfterLast('@').toLongOrNull() ?: -1)

    fun apps(store: Store, model: ShelfModel, i: Item): List<AppEntry> {
        val id = shelf(i) ?: return keys(i).mapNotNull { entry(it) }.distinctBy { it.key }.filter { it.key !in store.hidden }
        val opens = store.opens()
        return AppRepo.visible(store).filter { model.shelfOf(it) == id && !it.work }.sortedWith(compareByDescending<AppEntry> { opens[it.useKey] ?: 0.0 }.thenBy { it.label.lowercase() })
    }

    /** What most of these apps are for, in one word or two. */
    fun nameFor(model: ShelfModel, apps: List<AppEntry>): String {
        val by = apps.groupingBy { model.shelfOf(it) }.eachCount().filterKeys { it != ShelfModel.UTILITIES && it != ShelfModel.MOST }.maxByOrNull { it.value } ?: return "Folder"
        return if (by.value * 2 >= apps.size) model.shelf(by.key)?.name ?: "Folder" else "Folder"
    }

    /** Up to four icons on a plate, for tiles and the dock. */
    fun icon(icons: List<Drawable>, look: Look): Drawable = object : Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(look.text, 0x2E) }
        override fun draw(c: Canvas) {
            val b = bounds; val s = b.width().toFloat()
            c.drawRoundRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), s * 0.3f, s * 0.3f, p)
            // Two apps lie across the corners, so they can be bigger.
            val few = icons.size <= 2
            val d = s * (if (few) 0.44f else 0.37f); val gap = s * (if (few) 0f else 0.06f); val o = (s - 2 * d - gap) / 2
            icons.take(4).forEachIndexed { i, x ->
                val l = b.left + o + (i % 2) * (d + gap); val t = b.top + o + (if (few) i else i / 2) * (d + gap)
                x.setBounds(l.toInt(), t.toInt(), (l + d).toInt(), (t + d).toInt()); x.draw(c)
            }
        }
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(f: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }
}

/** An open folder: its name, its apps, and a way to add more. */
@SuppressLint("ViewConstructor")
class FolderPanel(private val act: HomeActivity, private val item: Item, apps: List<AppEntry>, name: String, look: Look, rows: Int, private val host: Host) : LinearLayout(act) {
    interface Host {
        fun openApp(e: AppEntry, v: View)
        fun holdApp(e: AppEntry, v: View)
        fun rename()
        fun addApps()
    }

    init {
        orientation = VERTICAL
        val r = act.dp(32f)
        background = GlassDrawable(look, r, strong = true)
        elevation = act.dp(14f)
        outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, r) } }
        clipToOutline = true
        isClickable = true
        setPadding(act.dpi(14), act.dpi(10), act.dpi(14), act.dpi(12))
        val live = Folders.shelf(item) != null
        val head = LinearLayout(act).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val names = LinearLayout(act).apply { orientation = VERTICAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(8), 0, act.dpi(8), 0)
            background = ripple(look.text, null, rect(Color.WHITE, act.dp(16f))); contentDescription = "$name. Tap to rename"; setOnClickListener { host.rename() } }
        names.addView(text(act, name, 20f, look.text, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        names.addView(text(act, if (live) "Keeps up with this shelf" else if (apps.size == 1) "1 app" else "${apps.size} apps", 12.5f, withAlpha(look.text, 0xB0)).apply { setPadding(0, act.dpi(3), 0, 0) })
        head.addView(names, LayoutParams(0, act.dpi(56), 1f))
        if (!live) head.addView(FrameLayout(act).apply {
            addView(ImageView(act).apply { setImageDrawable(Glyph("plus", look.text)) }, FrameLayout.LayoutParams(act.dpi(22), act.dpi(22), Gravity.CENTER))
            background = ripple(look.text, rect(look.part(), act.dp(24f)), rect(Color.WHITE, act.dp(24f)))
            contentDescription = "Add apps"; setOnClickListener { host.addApps() }
        }, LayoutParams(act.dpi(48), act.dpi(48)))
        addView(head, LayoutParams(-1, -2).apply { bottomMargin = act.dpi(6) })
        val grid = LinearLayout(act).apply { orientation = VERTICAL }
        val style = DrawerStyle(act, act.store, act.pal)
        for (part in apps.chunked(4)) {
            val row = LinearLayout(act).apply { orientation = HORIZONTAL }
            for (e in part) row.addView(AppCell(act, look).apply {
                bind(e, style)
                setOnClickListener { host.openApp(e, it) }
                setOnLongClickListener { host.holdApp(e, it); true }
            }, LayoutParams(0, -2, 1f))
            repeat(4 - part.size) { row.addView(View(act), LayoutParams(0, 1, 1f)) }
            grid.addView(row, LayoutParams(-1, -2))
        }
        if (apps.isEmpty()) grid.addView(text(act, "Nothing in here yet", 14f, look.sub).apply { gravity = Gravity.CENTER; setPadding(0, act.dpi(26), 0, act.dpi(26)) }, LayoutParams(-1, -2))
        val many = apps.size > rows * 4
        val sv = ScrollView(act).apply { isVerticalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS; addView(grid); if (many) { isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(act.dpi(30)) } }
        addView(sv, LayoutParams(-1, if (many) act.dpi(rows * 88) else -2))
    }

    /** Grows out of the tile at [from], given in the pixels of the view it is in. */
    fun enter(from: Rect) {
        post {
            pivotX = (from.exactCenterX() - left).coerceIn(0f, width.toFloat()); pivotY = (from.exactCenterY() - top).coerceIn(0f, height.toFloat())
            scaleX = 0.35f; scaleY = 0.35f; alpha = 0f
            animate().alpha(1f).setDuration(130).start()
            for (p in listOf(SCALE_X, SCALE_Y)) android.animation.ObjectAnimator.ofFloat(this, p, 0.35f, 1f).apply { duration = 340; interpolator = PathInterpolator(0.2f, 1.15f, 0.35f, 1f); start() }
        }
        alpha = 0f
    }
}
