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
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * One thing a held item can do, as a row. [add] puts a small button at the end of the row, and [hold] is what holding the
 * row does. [into] is a list that takes the menu's place, with a way back. [away] marks a row that opens another screen.
 * [short] is one of an app's own shortcuts: only the first ones show, and the rest go in a list of their own.
 */
class MenuEntry(
    val label: String, val icon: Drawable? = null, val sep: Boolean = false, val glyph: String? = null, val sub: String? = null,
    val danger: Boolean = false, val on: Boolean = false, val add: (() -> Unit)? = null, val hold: ((View) -> Unit)? = null,
    val into: List<MenuEntry>? = null, val away: Boolean = false, val short: Boolean = false, val lead: Boolean = false,
    val addGlyph: String = "plus", val addLabel: String? = null,
    val action: () -> Unit = {}
) {
    companion object {
        /** The line between two groups. */
        val LINE = MenuEntry("", sep = true)
        /** Where the sizes and the colours go. Without it they are at the top. */
        val SIZES = MenuEntry("")
    }
}

/** The top of a menu: what is being held. */
class MenuHead(val title: String, val sub: String? = null, val icon: Drawable? = null, val info: (() -> Unit)? = null)

/** A size to choose, drawn as the cells it takes. No width stands for a size that follows use. */
class SizeChoice(val label: String, val w: Int, val h: Int, val on: Boolean, val pick: () -> Unit)

/** A colour to choose. 0 is plain glass. */
class ColourChoice(val color: Int, val name: String, val on: Boolean, val pick: () -> Unit)

const val DANGER = 0xFFFFABA6.toInt()

/** Fills of the parts inside a menu, on top of its glass. */
fun Look.part() = plate

/** The menu that opens next to what is held, and the one for an empty spot. */
@SuppressLint("ViewConstructor")
class GlassMenu(
    ctx: Context, private val look: Look, private val head: MenuHead?, private val entries: List<MenuEntry>, private val sizes: List<SizeChoice> = emptyList(),
    private val colours: List<ColourChoice> = emptyList(), private val shortcuts: Int = 2, private val done: () -> Unit
) : ScrollView(ctx) {
    companion object { const val WIDTH = 316 }
    var list = page()
        private set
    /** The place for a menu this tall: its top and its height. */
    var place: ((Int) -> Pair<Int, Int>)? = null
    /** Lists that were left for a deeper one, last one on top. */
    private val trail = ArrayDeque<Pair<String, List<MenuEntry>>>()

    init {
        val r = ctx.dp(28f)
        background = GlassDrawable(look, r, strong = true)
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, r) } }
        clipToOutline = true
        elevation = ctx.dp(18f)
        outlineSpotShadowColor = 0xB3000000.toInt(); outlineAmbientShadowColor = 0x66000000
        isClickable = true
        accessibilityPaneTitle = head?.title ?: "Home screen"
        addView(list, LayoutParams(-1, -2))
        first(list)
    }

    private fun page() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, context.dpi(8), 0, context.dpi(8)) }

    /** The menu as it opens. */
    private fun first(to: LinearLayout) {
        head?.let { header(to, it); line(to) }
        val short = entries.filter { it.short }
        val hidden = if (short.size > shortcuts) short.drop(shortcuts).toSet() else emptySet()
        val shown = entries.filter { it !in hidden }.toMutableList()
        if (hidden.isNotEmpty()) shown.add(short.size - hidden.size, MenuEntry(if (shortcuts > 0) "All shortcuts" else "Shortcuts", glyph = "apps", into = short))
        if (MenuEntry.SIZES !in shown) strips(to)
        rows(to, shown)
    }

    private fun strips(to: LinearLayout) { if (sizes.isNotEmpty()) sizes(to, sizes); if (colours.isNotEmpty()) colours(to, colours) }

    private fun rows(to: LinearLayout, all: List<MenuEntry>) {
        // No line at either end, and never two together.
        var due = false; var any = false
        for (e in all) {
            if (e === MenuEntry.SIZES) { if (sizes.isNotEmpty() || colours.isNotEmpty()) { strips(to); any = true; due = false }; continue }
            if (e.sep) { due = any; continue }
            if (due) { line(to); due = false }
            to.addView(row(e), LinearLayout.LayoutParams(-1, -2)); any = true
        }
    }

    private fun line(to: LinearLayout) = to.addView(View(context).apply { setBackgroundColor(look.line) }, LinearLayout.LayoutParams(-1, maxOf(1, context.dpi(1) / 2)).apply { setMargins(context.dpi(16), context.dpi(5), context.dpi(16), context.dpi(5)) })

    // ---- going deeper, and back

    private fun open(title: String, all: List<MenuEntry>) { trail.addLast(title to all); swap(1) }

    /** One list back. False when this is the first one. */
    fun back(): Boolean { if (trail.isEmpty()) return false; trail.removeLast(); swap(-1); return true }

    private fun swap(way: Int) {
        val to = page()
        val at = trail.lastOrNull()
        if (at == null) first(to) else {
            to.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(context.dpi(6), 0, context.dpi(16), 0)
                addView(round("left", "Back") { back() }, LinearLayout.LayoutParams(context.dpi(48), context.dpi(48)))
                addView(text(context, at.first, 16.5f, look.text, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; isAccessibilityHeading = true }, LinearLayout.LayoutParams(0, -2, 1f))
            })
            line(to); rows(to, at.second)
        }
        val w = width
        to.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val (at1, h) = place?.invoke(to.measuredHeight) ?: (y.toInt() to to.measuredHeight)
        removeAllViews(); list = to; addView(to, LayoutParams(-1, -2)); scrollTo(0, 0)
        fade(to.measuredHeight > h)
        val h0 = height; val y0 = translationY; val y1 = (at1 - top).toFloat(); val p = layoutParams
        fun set(t: Float) { p.height = (h0 + (h - h0) * t).toInt(); layoutParams = p; translationY = y0 + (y1 - y0) * t }
        if (Feel.calm) set(1f) else {
            android.animation.ValueAnimator.ofFloat(0f, 1f).apply { duration = 200; interpolator = Feel.ENTER; addUpdateListener { set(it.animatedValue as Float) }; start() }
            to.alpha = 0f; to.translationX = way * context.dp(24f)
            to.animate().alpha(1f).translationX(0f).setDuration(200).setInterpolator(Feel.ENTER).start()
        }
        to.post { (if (at == null) to.getChildAt(0) else (to.getChildAt(0) as LinearLayout).getChildAt(0))?.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }
    }

    /** A list that is longer than its room fades out at the ends. */
    fun fade(on: Boolean) { isVerticalFadingEdgeEnabled = on; if (on) setFadingEdgeLength(context.dpi(32)) }

    // ---- the parts

    private fun header(to: LinearLayout, h: MenuHead) {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = context.dpi(56); setPadding(context.dpi(16), context.dpi(2), context.dpi(8), 0) }
        if (h.icon != null) row.addView(ImageView(context).apply { setImageDrawable(h.icon) }, LinearLayout.LayoutParams(context.dpi(38), context.dpi(38)).apply { marginEnd = context.dpi(12) })
        val names = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        names.addView(text(context, h.title, 17f, look.text, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; isAccessibilityHeading = true })
        if (h.sub != null) names.addView(text(context, h.sub, 13f, look.muted).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, context.dpi(2), 0, 0) })
        row.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
        if (h.info != null) row.addView(round("info", "App info") { done(); h.info.invoke() }, LinearLayout.LayoutParams(context.dpi(48), context.dpi(48)))
        to.addView(row, LinearLayout.LayoutParams(-1, -2))
    }

    private fun round(glyph: String, label: String, tap: () -> Unit) = FrameLayout(context).apply {
        addView(ImageView(context).apply { setImageDrawable(Glyph(glyph, look.muted)) }, LayoutParams(context.dpi(22), context.dpi(22), Gravity.CENTER))
        background = ripple(look.press, null, rect(Color.WHITE, context.dp(24f)))
        contentDescription = label
        setOnClickListener { tap() }
    }

    private fun strip(to: LinearLayout) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL; background = rect(look.plate, context.dp(17f)); setPadding(context.dpi(3), context.dpi(3), context.dpi(3), context.dpi(3))
        to.addView(this, LinearLayout.LayoutParams(-1, -2).apply { setMargins(context.dpi(12), context.dpi(6), context.dpi(12), context.dpi(6)) })
    }

    private fun sizes(to: LinearLayout, all: List<SizeChoice>) {
        val row = strip(to)
        for (s in all) row.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            val ink = if (s.on) look.onAccent else look.text
            background = ripple(look.press, rect(if (s.on) look.accent else 0, context.dp(14f)), rect(Color.WHITE, context.dp(14f)))
            addView(ImageView(context).apply { setImageDrawable(if (s.w == 0) Glyph("chart", ink) else CellsDrawable(s.w, s.h, ink)) }, LinearLayout.LayoutParams(context.dpi(30), context.dpi(20)))
            addView(text(context, s.label, 12f, ink, s.on).apply { gravity = Gravity.CENTER; maxLines = 1; setPadding(0, context.dpi(4), 0, 0) })
            contentDescription = "Size: ${s.label}"; isSelected = s.on
            setOnClickListener { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); done(); s.pick() }
        }, LinearLayout.LayoutParams(0, context.dpi(52), 1f))
    }

    private fun colours(to: LinearLayout, all: List<ColourChoice>) {
        val row = strip(to)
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
    }

    private fun row(e: MenuEntry): View {
        val tint = if (e.danger) look.danger else look.text
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dpi(if (e.lead) 60 else if (e.sub == null) 48 else 56)
            setPadding(context.dpi(if (e.lead) 12 else 16), context.dpi(4), if (e.add != null) context.dpi(8) else context.dpi(16), context.dpi(4))
            background = ripple(look.press, null, rect(Color.WHITE, 0f))
            contentDescription = if (e.sub == null) e.label else "${e.label}, ${e.sub}"
            isSelected = e.on
            setOnClickListener { if (e.into != null) open(e.label, e.into) else { done(); e.action() } }
            if (e.hold != null) setOnLongClickListener { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); e.hold.invoke(it); true }
        }
        val icon = e.icon ?: e.glyph?.let { Glyph(it, if (e.lead) look.onAccent else tint) }
        if (e.lead) row.addView(FrameLayout(context).apply { background = rect(look.accent, context.dp(13f)); addView(ImageView(context).apply { setImageDrawable(icon) }, FrameLayout.LayoutParams(context.dpi(22), context.dpi(22), Gravity.CENTER)) }, LinearLayout.LayoutParams(context.dpi(40), context.dpi(40)).apply { marginEnd = context.dpi(12) })
        else if (icon != null) {
            val side = if (e.icon != null) 26 else 21
            row.addView(ImageView(context).apply { setImageDrawable(icon) }, LinearLayout.LayoutParams(context.dpi(side), context.dpi(side)).apply { marginEnd = context.dpi(14 + (26 - side) / 2); marginStart = context.dpi((26 - side) / 2) })
        }
        val names = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        names.addView(text(context, e.label, if (e.lead) 16.5f else 15.5f, tint, e.lead).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        if (e.sub != null) names.addView(text(context, e.sub, 12.5f, look.muted).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, context.dpi(2), 0, 0) })
        row.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
        if (e.on) row.addView(ImageView(context).apply { setImageDrawable(Glyph("check", look.accent)) }, LinearLayout.LayoutParams(context.dpi(20), context.dpi(20)))
        if (e.add != null) row.addView(round(e.addGlyph, e.addLabel ?: "Add ${e.label} to Home") { done(); e.add.invoke() }, LinearLayout.LayoutParams(context.dpi(48), context.dpi(48)))
        else if (e.into != null || e.away) row.addView(ImageView(context).apply { setImageDrawable(Glyph("right", withAlpha(look.muted, 0xB0))) }, LinearLayout.LayoutParams(context.dpi(18), context.dpi(18)))
        return row
    }

    // ---- coming and going

    /** Opens as one piece from the thing that is held: [px], [py] is its middle in this view's own pixels. */
    fun enter(px: Float, py: Float) {
        alpha = 0f
        if (Feel.calm) { animate().alpha(1f).setDuration(90).start(); return }
        pivotX = px.coerceIn(0f, layoutParams.width.toFloat()); pivotY = py.coerceIn(0f, layoutParams.height.toFloat())
        scaleX = 0.92f; scaleY = 0.92f
        animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Feel.MENU_IN).setInterpolator(Feel.ENTER).start()
    }

    /** Comes up a little way from the bottom. */
    fun rise() {
        alpha = 0f
        if (Feel.calm) { animate().alpha(1f).setDuration(90).start(); return }
        translationY = context.dp(24f)
        animate().alpha(1f).translationY(0f).setDuration(Feel.PANEL).setInterpolator(Feel.ENTER).start()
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

/** A short line at the bottom with something to do about it, such as Undo. */
@SuppressLint("ViewConstructor")
class Snack(ctx: Context, s: String, action: String, tap: () -> Unit) : LinearLayout(ctx) {
    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        // It can lie on tiles, whose names mustn't show through its own words.
        background = android.graphics.drawable.LayerDrawable(arrayOf(rect(0xE8141C2C.toInt(), ctx.dp(26f)), GlassDrawable(Look(false), ctx.dp(26f), strong = true)))
        elevation = ctx.dp(8f)
        setPadding(ctx.dpi(20), 0, ctx.dpi(6), 0)
        addView(text(ctx, s, 14.5f, Color.WHITE).apply { maxLines = 2; setPadding(0, ctx.dpi(8), 0, ctx.dpi(8)); ellipsize = TextUtils.TruncateAt.END; maxWidth = ctx.dpi(230) })
        addView(text(ctx, action, 14.5f, ACCENT, true).apply {
            gravity = Gravity.CENTER; setPadding(ctx.dpi(16), 0, ctx.dpi(16), 0)
            background = ripple(ACCENT, null, rect(Color.WHITE, ctx.dp(22f)))
            setOnClickListener { tap() }
        }, LayoutParams(-2, ctx.dpi(48)))
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        contentDescription = s
    }
}
