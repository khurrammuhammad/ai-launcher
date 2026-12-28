package app.tiffin.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * One thing a held item can do. A [tile] is a round button in the row under the name, for what people do most; the
 * others are rows. [add] puts a plus at the end of the row, and [hold] is what holding the row does.
 */
class MenuEntry(
    val label: String, val icon: Drawable? = null, val sep: Boolean = false, val glyph: String? = null, val sub: String? = null,
    val tile: Boolean = false, val danger: Boolean = false, val on: Boolean = false, val add: (() -> Unit)? = null, val hold: ((View) -> Unit)? = null,
    val action: () -> Unit = {}
)

/** The top of a menu: what is being held. */
class MenuHead(val title: String, val sub: String? = null, val icon: Drawable? = null, val info: (() -> Unit)? = null)

/** A size to choose, drawn as the cells it takes. No width stands for a size that follows use. */
class SizeChoice(val label: String, val w: Int, val h: Int, val on: Boolean, val pick: () -> Unit)

/** A colour to choose. 0 is plain glass. */
class ColourChoice(val color: Int, val name: String, val on: Boolean, val pick: () -> Unit)

const val DANGER = 0xFFFF8A80.toInt()

/** Fills of the parts inside a menu, on top of its glass. */
fun Look.part() = if (light) 0x0F000000 else 0x17FFFFFF

/** The menu that opens next to what is held. */
@SuppressLint("ViewConstructor")
class GlassMenu(ctx: Context, private val look: Look, head: MenuHead?, entries: List<MenuEntry>, sizes: List<SizeChoice>, colours: List<ColourChoice>, private val done: () -> Unit) : ScrollView(ctx) {
    companion object { const val WIDTH = 304 }
    val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(ctx.dpi(10), ctx.dpi(10), ctx.dpi(10), ctx.dpi(10)) }
    private val danger = if (look.light) 0xFFB3261E.toInt() else DANGER

    init {
        val r = ctx.dp(28f)
        background = GlassDrawable(look, r, strong = true)
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, r) } }
        clipToOutline = true
        elevation = ctx.dp(12f)
        isClickable = true
        addView(list, LayoutParams(-1, -2))
        head?.let { header(it) }
        val tiles = entries.filter { it.tile }
        if (tiles.isNotEmpty()) buttons(tiles)
        if (sizes.isNotEmpty()) sizes(sizes)
        if (colours.isNotEmpty()) colours(colours)
        // Rows between two dividers share a plate.
        var plate: LinearLayout? = null
        for (e in entries) {
            if (e.tile) continue
            if (e.sep) { plate = null; continue }
            val p = plate ?: LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = rect(look.part(), ctx.dp(18f))
                outlineProvider = ViewOutlineProvider.BACKGROUND; clipToOutline = true
            }.also { plate = it; list.addView(it, LinearLayout.LayoutParams(-1, -2).apply { if (list.childCount > 0) topMargin = ctx.dpi(8) }) }
            p.addView(row(e), LinearLayout.LayoutParams(-1, ctx.dpi(if (e.sub == null) 48 else 56)))
        }
    }

    private fun header(h: MenuHead) {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(context.dpi(6), context.dpi(2), 0, context.dpi(4)) }
        if (h.icon != null) row.addView(ImageView(context).apply { setImageDrawable(h.icon) }, LinearLayout.LayoutParams(context.dpi(42), context.dpi(42)).apply { marginEnd = context.dpi(12) })
        val names = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        names.addView(text(context, h.title, 17f, look.text, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; isAccessibilityHeading = true })
        if (h.sub != null) names.addView(text(context, h.sub, 12.5f, withAlpha(look.text, 0xB4)).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, context.dpi(3), 0, 0) })
        row.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
        if (h.info != null) row.addView(round("info", "App info") { done(); h.info.invoke() }, LinearLayout.LayoutParams(context.dpi(48), context.dpi(48)))
        else row.minimumHeight = context.dpi(48)
        list.addView(row, LinearLayout.LayoutParams(-1, -2))
    }

    private fun round(glyph: String, label: String, tap: () -> Unit) = FrameLayout(context).apply {
        addView(ImageView(context).apply { setImageDrawable(Glyph(glyph, withAlpha(look.text, 0xC8))) }, LayoutParams(context.dpi(22), context.dpi(22), Gravity.CENTER))
        background = ripple(look.text, null, rect(Color.WHITE, context.dp(24f)))
        contentDescription = label
        setOnClickListener { tap() }
    }

    private fun buttons(all: List<MenuEntry>) {
        // Five fit next to each other; six and more go in two rows.
        val across = if (all.size <= 5) all.size else 4
        for (part in all.chunked(across)) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
            for (e in part) row.addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, context.dpi(11), 0, context.dpi(9))
                val tint = if (e.danger) danger else look.text
                background = ripple(look.text, rect(if (e.on) withAlpha(ACCENT, 0x52) else if (e.danger) withAlpha(danger, 0x24) else look.part(), context.dp(18f)), rect(Color.WHITE, context.dp(18f)))
                addView(ImageView(context).apply { setImageDrawable(e.icon ?: Glyph(e.glyph ?: "star", tint)) }, LinearLayout.LayoutParams(context.dpi(22), context.dpi(22)))
                addView(text(context, e.label, 11.5f, tint).apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, context.dpi(6), 0, 0) }, LinearLayout.LayoutParams(-1, -2))
                contentDescription = e.label
                setOnClickListener { done(); e.action() }
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (e !== part.first()) marginStart = context.dpi(6) })
            repeat(across - part.size) { row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = context.dpi(6) }) }
            list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { if (list.childCount > 0) topMargin = context.dpi(8) })
        }
    }

    private fun sizes(all: List<SizeChoice>) {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; background = rect(look.part(), context.dp(18f)); setPadding(context.dpi(4), context.dpi(4), context.dpi(4), context.dpi(4)) }
        for (s in all) row.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            val ink = if (s.on) ON_ACCENT else look.text
            background = ripple(look.text, rect(if (s.on) ACCENT else 0, context.dp(15f)), rect(Color.WHITE, context.dp(15f)))
            addView(ImageView(context).apply { setImageDrawable(if (s.w == 0) Glyph("chart", ink) else CellsDrawable(s.w, s.h, ink)) }, LinearLayout.LayoutParams(context.dpi(30), context.dpi(20)))
            addView(text(context, s.label, 11.5f, ink, s.on).apply { gravity = Gravity.CENTER; maxLines = 1; setPadding(0, context.dpi(4), 0, 0) })
            contentDescription = "Size: ${s.label}"; isSelected = s.on
            setOnClickListener { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); done(); s.pick() }
        }, LinearLayout.LayoutParams(0, context.dpi(52), 1f))
        list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { if (list.childCount > 0) topMargin = context.dpi(8) })
    }

    private fun colours(all: List<ColourChoice>) {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; background = rect(look.part(), context.dp(18f)); setPadding(context.dpi(4), 0, context.dpi(4), 0) }
        for (c in all) row.addView(FrameLayout(context).apply {
            addView(View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (c.color == 0) look.fill else c.color)
                    setStroke(context.dpi(if (c.on) 3 else 1), if (c.on) look.text else withAlpha(look.text, 0x44))
                }
            }, LayoutParams(context.dpi(28), context.dpi(28), Gravity.CENTER))
            contentDescription = c.name; isSelected = c.on
            setOnClickListener { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); done(); c.pick() }
        }, LinearLayout.LayoutParams(0, context.dpi(48), 1f))
        list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { if (list.childCount > 0) topMargin = context.dpi(8) })
    }

    private fun row(e: MenuEntry): View {
        val tint = if (e.danger) danger else look.text
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dpi(14), 0, if (e.add != null) 0 else context.dpi(14), 0)
            background = ripple(look.text, null, rect(Color.WHITE, 0f))
            contentDescription = if (e.sub == null) e.label else "${e.label}, ${e.sub}"
            isSelected = e.on
            setOnClickListener { done(); e.action() }
            if (e.hold != null) setOnLongClickListener { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); e.hold.invoke(it); true }
        }
        val icon = e.icon ?: e.glyph?.let { Glyph(it, tint) }
        val side = if (e.icon != null) 26 else 21
        if (icon != null) row.addView(ImageView(context).apply { setImageDrawable(icon) }, LinearLayout.LayoutParams(context.dpi(side), context.dpi(side)).apply { marginEnd = context.dpi(14 + (26 - side) / 2); marginStart = context.dpi((26 - side) / 2) })
        val names = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        names.addView(text(context, e.label, 15f, tint).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        if (e.sub != null) names.addView(text(context, e.sub, 12f, withAlpha(look.text, 0xA8)).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, context.dpi(2), 0, 0) })
        row.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
        if (e.on) row.addView(ImageView(context).apply { setImageDrawable(Glyph("check", if (look.light) 0xFF2F62B0.toInt() else ACCENT)) }, LinearLayout.LayoutParams(context.dpi(20), context.dpi(20)))
        if (e.add != null) row.addView(round("plus", "Add ${e.label} to the home screen") { done(); e.add.invoke() }, LinearLayout.LayoutParams(context.dpi(48), context.dpi(48)))
        return row
    }

    /** Grows out of the thing that is held: [px], [py] is its middle in this view's own pixels. */
    fun enter(px: Float, py: Float) {
        pivotX = px.coerceIn(0f, layoutParams.width.toFloat()); pivotY = py.coerceIn(0f, layoutParams.height.toFloat())
        alpha = 0f; scaleX = 0.7f; scaleY = 0.7f
        animate().alpha(1f).setDuration(110).start()
        // A little past its size and back, like something with weight.
        for (p in listOf(SCALE_X, SCALE_Y)) android.animation.ObjectAnimator.ofFloat(this, p, 0.7f, 1f).apply { duration = 300; interpolator = PathInterpolator(0.25f, 1.35f, 0.45f, 1f); start() }
        for (i in 0 until list.childCount) list.getChildAt(i).let { v ->
            v.alpha = 0f; v.translationY = context.dp(10f)
            v.animate().alpha(1f).translationY(0f).setStartDelay(30L + i * 24L).setDuration(190).setInterpolator(PathInterpolator(0.2f, 0f, 0f, 1f)).start()
        }
    }
}

/** A size as the cells it takes on the grid. */
class CellsDrawable(private val w: Int, private val h: Int, color: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    override fun draw(c: Canvas) {
        val b = bounds
        val cell = minOf(b.height() / 2f, b.width() / maxOf(w, 4).toFloat())
        val cw = cell * w; val ch = cell * h
        val x = b.exactCenterX() - cw / 2; val y = b.exactCenterY() - ch / 2
        c.drawRoundRect(x, y, x + cw, y + ch, cell * 0.32f, cell * 0.32f, paint)
    }
    override fun setAlpha(a: Int) { paint.alpha = a }
    override fun setColorFilter(f: android.graphics.ColorFilter?) { paint.colorFilter = f }
    @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/** What opens when an empty spot is held: one line to say what you want, and everything the home screen can do. */
@SuppressLint("ViewConstructor")
class HomeSheet(ctx: Context, look: Look, hint: String, tiles: List<MenuEntry>, private val done: () -> Unit, describe: () -> Unit, speak: () -> Unit) : LinearLayout(ctx) {
    init {
        orientation = VERTICAL
        val r = ctx.dp(32f)
        background = GlassDrawable(look, r, strong = true)
        elevation = ctx.dp(12f)
        outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, r) } }
        clipToOutline = true
        isClickable = true
        setPadding(ctx.dpi(14), ctx.dpi(14), ctx.dpi(14), ctx.dpi(12))
        val ask = LinearLayout(ctx).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpi(16), 0, ctx.dpi(4), 0)
            background = ripple(look.text, GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0x4D7FA8FF, 0x4DB58CFF, 0x40FF9EC4)).apply { cornerRadius = ctx.dp(26f) }, rect(Color.WHITE, ctx.dp(26f)))
            contentDescription = hint
            setOnClickListener { done(); describe() }
        }
        ask.addView(ImageView(ctx).apply { setImageDrawable(Glyph("spark", look.text)) }, LayoutParams(ctx.dpi(21), ctx.dpi(21)))
        ask.addView(TextView(ctx).apply { text = hint; textSize = 15f; setTextColor(look.text); typeface = Fonts.sans; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(ctx.dpi(12), 0, 0, 0) }, LayoutParams(0, -2, 1f))
        ask.addView(FrameLayout(ctx).apply {
            addView(ImageView(ctx).apply { setImageDrawable(Glyph("mic", look.text)) }, FrameLayout.LayoutParams(ctx.dpi(21), ctx.dpi(21), Gravity.CENTER))
            background = ripple(look.text, null, rect(Color.WHITE, ctx.dp(24f)))
            contentDescription = "Say it"
            setOnClickListener { done(); speak() }
        }, LayoutParams(ctx.dpi(48), ctx.dpi(48)))
        addView(ask, LayoutParams(-1, ctx.dpi(52)).apply { bottomMargin = ctx.dpi(6) })
        for (part in tiles.chunked(4)) {
            val row = LinearLayout(ctx).apply { orientation = HORIZONTAL; isBaselineAligned = false }
            for (e in part) row.addView(LinearLayout(ctx).apply {
                orientation = VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, ctx.dpi(10), 0, ctx.dpi(8))
                background = ripple(look.text, null, rect(Color.WHITE, ctx.dp(20f)))
                addView(FrameLayout(ctx).apply {
                    background = rect(if (e.on) ACCENT else look.part(), ctx.dp(18f))
                    addView(ImageView(ctx).apply { setImageDrawable(Glyph(e.glyph ?: "star", if (e.on) ON_ACCENT else look.text)) }, FrameLayout.LayoutParams(ctx.dpi(23), ctx.dpi(23), Gravity.CENTER))
                }, LayoutParams(ctx.dpi(54), ctx.dpi(50)))
                addView(text(ctx, e.label, 12f, look.text).apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(ctx.dpi(2), ctx.dpi(7), ctx.dpi(2), 0) }, LayoutParams(-1, -2))
                alpha = if (e.sep) 0.38f else 1f
                isEnabled = !e.sep
                contentDescription = e.label
                setOnClickListener { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); done(); e.action() }
            }, LayoutParams(0, -2, 1f))
            repeat(4 - part.size) { row.addView(View(ctx), LayoutParams(0, 1, 1f)) }
            addView(row, LayoutParams(-1, -2))
        }
    }

    fun enter() {
        translationY = context.dp(90f); alpha = 0f
        animate().alpha(1f).translationY(0f).setDuration(280).setInterpolator(PathInterpolator(0.2f, 1.1f, 0.3f, 1f)).start()
        for (i in 0 until childCount) getChildAt(i).let { v -> v.alpha = 0f; v.scaleX = 0.94f; v.scaleY = 0.94f; v.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(50L + i * 40L).setDuration(200).start() }
    }
}

/** A short line at the bottom with something to do about it, such as Undo. */
@SuppressLint("ViewConstructor")
class Snack(ctx: Context, s: String, action: String, tap: () -> Unit) : LinearLayout(ctx) {
    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = GlassDrawable(Look(false), ctx.dp(26f), strong = true)
        elevation = ctx.dp(8f)
        setPadding(ctx.dpi(20), 0, ctx.dpi(6), 0)
        addView(text(ctx, s, 14.5f, Color.WHITE).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = ctx.dpi(230) })
        addView(text(ctx, action, 14.5f, ACCENT, true).apply {
            gravity = Gravity.CENTER; setPadding(ctx.dpi(16), 0, ctx.dpi(16), 0)
            background = ripple(ACCENT, null, rect(Color.WHITE, ctx.dp(22f)))
            setOnClickListener { tap() }
        }, LayoutParams(-2, ctx.dpi(48)))
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        contentDescription = s
    }
}
