package app.tiffin.launcher

import android.content.Context
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import java.util.concurrent.Executors

/** One search result: an answer, an app, a shelf or a contact. The top one sits on glass because Enter opens it. */
class ResultRow(ctx: Context, private val look: Look) : LinearLayout(ctx) {
    private val icon = ImageView(ctx)
    private val initial = text(ctx, "", 17f, Color.WHITE, true).apply { gravity = Gravity.CENTER }
    private val slot = FrameLayout(ctx)
    private val title = text(ctx, "", 16f, look.text).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private val sub = text(ctx, "", 12f, withAlpha(look.text, 0xA8)).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private val hint = text(ctx, "", 11f, withAlpha(look.text, 0x90))
    private val glass = GlassDrawable(look, ctx.dp(22f), false, ctx.dp(1f))
    private var hit: Hit? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.dpi(12), ctx.dpi(9), ctx.dpi(14), ctx.dpi(9))
        slot.addView(icon, FrameLayout.LayoutParams(-1, -1))
        slot.addView(initial, FrameLayout.LayoutParams(-1, -1))
        addView(slot, LayoutParams(ctx.dpi(42), ctx.dpi(42)))
        val col = LinearLayout(ctx).apply { orientation = VERTICAL }
        col.addView(title)
        col.addView(sub, LayoutParams(-2, -2).apply { topMargin = ctx.dpi(3) })
        addView(col, LayoutParams(0, -2, 1f).apply { marginStart = ctx.dpi(13) })
        addView(hint, LayoutParams(-2, -2).apply { marginStart = ctx.dpi(8) })
        isClickable = true; isLongClickable = true
        setOnTouchListener { v, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) v.pressShrink(true) else if (e.actionMasked != MotionEvent.ACTION_MOVE) v.pressShrink(false); false }
    }

    fun iconRect() = Rect(slot.left, slot.top, slot.right, slot.bottom)

    fun bind(h: Hit, top: Boolean, style: DrawerStyle) {
        hit = h
        background = if (top) glass else null
        initial.visibility = GONE
        icon.visibility = VISIBLE
        icon.colorFilter = null
        icon.setPadding(0, 0, 0, 0)
        icon.background = null
        title.typeface = Fonts.sans
        title.textSize = 16f
        slot.visibility = VISIBLE
        hint.text = ""
        when (h) {
            is Hit.Answer -> {
                slot.visibility = GONE
                title.text = h.title; title.textSize = 24f; title.typeface = Fonts.dot(context)
                sub.text = h.sub
                hint.text = "Tap to copy"
            }
            is Hit.App -> {
                title.text = h.e.label; sub.text = h.shelf
                icon.setImageDrawable(IconCache.peek(h.e, style.pal, style.themed))
                if (icon.drawable == null) IconCache.loadAsync(context, h.e, style.pal, style.themed) { if (hit === h) icon.setImageDrawable(it) }
            }
            is Hit.ShelfHit -> {
                title.text = h.ui.shelf.name
                sub.text = "Shelf, ${if (h.ui.apps.size == 1) "1 app" else "${h.ui.apps.size} apps"}"
                icon.setImageResource(R.drawable.ic_launcher_mono)
                icon.setColorFilter(look.text, PorterDuff.Mode.SRC_IN)
                icon.background = rect(0x33FFFFFF, context.dp(21f))
            }
            is Hit.Person -> {
                title.text = h.name; sub.text = "Contact"
                icon.setImageDrawable(null)
                initial.visibility = VISIBLE
                initial.text = h.name.trim().take(1).uppercase()
                initial.background = rect(TINTS[(h.name.hashCode() and 0x7FFFFFFF) % TINTS.size], context.dp(21f))
                h.photo?.let { u -> Photos.load(context, u) { d -> if (hit === h) { icon.setImageDrawable(d); initial.visibility = GONE } } }
            }
            is Hit.Ask -> {
                title.text = h.query; sub.text = "Ask ${h.name}"
                icon.setImageDrawable(Glyph("spark", ACCENT))
                val i = context.dpi(9); icon.setPadding(i, i, i, i)
                icon.background = rect(0x24A9CBFF, context.dp(21f))
            }
            is Hit.Shortcut -> {
                title.text = h.s.shortLabel ?: h.s.longLabel ?: h.app; sub.text = h.app
                icon.setImageDrawable(null)
                Photos.shortcut(context, h.s) { d -> if (hit === h) icon.setImageDrawable(d) }
            }
            is Hit.Setting -> { title.text = h.title; sub.text = h.sub; plate(h.glyph) }
            is Hit.Make -> { title.text = h.title; sub.text = h.sub; plate(h.glyph) }
            is Hit.Look -> { title.text = "Watch: ${h.heard.watch.name}"; sub.text = h.heard.ask ?: ("Tells you when " + WatchWords.goal(h.heard.watch)); plate("watch") }
            is Hit.Create -> { title.text = "Create with AI"; sub.text = h.query; plate("spark") }
            is Hit.Do -> { title.text = h.c.title; sub.text = h.c.sub; plate(h.c.glyph) }
            is Hit.Nothing, is Hit.Web -> {}
        }
        contentDescription = "${title.text}, ${sub.text}"
    }

    private fun plate(glyph: String) {
        icon.setImageDrawable(Glyph(glyph, ACCENT))
        val i = context.dpi(9); icon.setPadding(i, i, i, i)
        icon.background = rect(0x24A9CBFF, context.dp(21f))
    }

    private object Photos {
        fun shortcut(ctx: Context, s: android.content.pm.ShortcutInfo, done: (Drawable) -> Unit) {
            val app = ctx.applicationContext
            pool.execute { AppRepo.shortcutIcon(app, s)?.let { d -> main.post { done(d) } } }
        }
        private val pool = Executors.newSingleThreadExecutor()
        private val main = Handler(Looper.getMainLooper())
        private val cache = LruCache<Uri, Drawable>(60)
        fun load(ctx: Context, u: Uri, done: (Drawable) -> Unit) {
            cache.get(u)?.let { done(it); return }
            val app = ctx.applicationContext
            val px = ctx.dpi(42)
            pool.execute {
                try {
                    val b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(app.contentResolver, u)) { d, _, _ -> d.setTargetSize(px, px); d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
                    val d = RoundedBitmapDrawableFactory.create(app.resources, b).apply { isCircular = true }
                    main.post { cache.put(u, d); done(d) }
                } catch (_: Exception) {}
            }
        }
    }

    private companion object { val TINTS = intArrayOf(0xFF3F6FB5.toInt(), 0xFF4C8C6B.toInt(), 0xFF9A5B8E.toInt(), 0xFFB0683F.toInt(), 0xFF5D62B8.toInt()) }
}

/** Shown when a search finds nothing on the phone. */
class NothingRow(ctx: Context, look: Look, pick: (Hit) -> Unit) : LinearLayout(ctx) {
    var query = ""
        set(v) { field = v; note.text = "Nothing on your phone matches “$v”" }
    private val note = text(ctx, "", 14f, look.sub).apply { gravity = Gravity.CENTER; maxLines = 2; ellipsize = TextUtils.TruncateAt.END }

    init {
        orientation = VERTICAL
        setPadding(0, ctx.dpi(22), 0, 0)
        addView(note, LayoutParams(-1, -2).apply { bottomMargin = ctx.dpi(16) })
        fun button(s: String, store: Boolean): TextView = text(ctx, s, 15f, look.text, true).apply {
            gravity = Gravity.CENTER
            background = GlassDrawable(look, ctx.dp(24f), false, ctx.dp(1f))
            isClickable = true
            setOnTouchListener { v, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) v.pressShrink(true) else if (e.actionMasked != MotionEvent.ACTION_MOVE) v.pressShrink(false); false }
            setOnClickListener { pick(if (store) Hit.Web(query, true) else Hit.Web(query, false)) }
        }
        val row = LinearLayout(ctx).apply { orientation = HORIZONTAL }
        row.addView(button("Search Google", false), LayoutParams(0, ctx.dpi(50), 1f))
        row.addView(button("Search Play Store", true), LayoutParams(0, ctx.dpi(50), 1f).apply { marginStart = ctx.dpi(10) })
        addView(row, LayoutParams(-1, -2))
    }
}
