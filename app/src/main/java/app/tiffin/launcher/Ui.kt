package app.tiffin.launcher

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import com.google.android.material.color.MaterialColors
import com.google.android.material.R as MR

fun Context.dp(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
fun Context.dpi(v: Int): Int = dp(v.toFloat()).toInt()
fun View.dpi(v: Int): Int = context.dpi(v)

/** Material You palette read from the current theme (dynamic colour on Android 12+). */
class Pal(private val ctx: Context) {
    private fun c(attr: Int, def: Int) = MaterialColors.getColor(ctx, attr, def)
    val primary = c(MR.attr.colorPrimary, 0xFF6750A4.toInt())
    val onPrimary = c(MR.attr.colorOnPrimary, Color.WHITE)
    val primaryContainer = c(MR.attr.colorPrimaryContainer, 0xFFEADDFF.toInt())
    val onPrimaryContainer = c(MR.attr.colorOnPrimaryContainer, 0xFF21005D.toInt())
    val secondaryContainer = c(MR.attr.colorSecondaryContainer, 0xFFE8DEF8.toInt())
    val onSecondaryContainer = c(MR.attr.colorOnSecondaryContainer, 0xFF1D192B.toInt())
    val surface = c(MR.attr.colorSurface, Color.WHITE)
    val surfaceContainer = c(MR.attr.colorSurfaceContainer, 0xFFF3EDF7.toInt())
    val surfaceContainerHigh = c(MR.attr.colorSurfaceContainerHigh, 0xFFECE6F0.toInt())
    val onSurface = c(MR.attr.colorOnSurface, Color.BLACK)
    val onSurfaceVariant = c(MR.attr.colorOnSurfaceVariant, 0xFF49454F.toInt())
    val outline = c(MR.attr.colorOutline, 0xFF79747E.toInt())
}

fun withAlpha(color: Int, a: Int) = (color and 0x00FFFFFF) or (a shl 24)

fun rect(color: Int, radius: Float): GradientDrawable =
    GradientDrawable().apply { setColor(color); cornerRadius = radius }

fun topRound(color: Int, radius: Float): GradientDrawable =
    GradientDrawable().apply { setColor(color); cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f) }

/** Rounded panel background with a ripple on top. */
fun ripple(rippleColor: Int, content: Drawable?, mask: Drawable? = null): Drawable =
    RippleDrawable(ColorStateList.valueOf(withAlpha(rippleColor, 0x33)), content, mask ?: content?.constantState?.newDrawable()?.mutate() ?: ColorDrawable(Color.WHITE))

fun panel(ctx: Context, color: Int, radiusDp: Float, rippleColor: Int? = null): Drawable {
    val bg = rect(color, ctx.dp(radiusDp))
    return if (rippleColor == null) bg else ripple(rippleColor, bg, rect(Color.WHITE, ctx.dp(radiusDp)))
}

/** A warning line as it looks under the weather. The settings show the same line as a preview. */
fun noticeLine(ctx: Context, look: Look, n: Notice): TextView = TextView(ctx).apply {
    text = n.text
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); typeface = Fonts.sans; includeFontPadding = false
    maxLines = 1; ellipsize = TextUtils.TruncateAt.END
    setTextColor(look.sub); softShadow(look)
    val dot = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(n.dot); setSize(ctx.dpi(8), ctx.dpi(8)) }
    setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null)
    compoundDrawablePadding = ctx.dpi(8)
}

fun text(ctx: Context, s: CharSequence, sp: Float, color: Int, bold: Boolean = false): TextView =
    TextView(ctx).apply {
        text = s; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        includeFontPadding = false
    }

fun View.hideKeyboard() {
    (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(windowToken, 0)
}

/**
 * Search field that does NOT take focus, and therefore never opens the keyboard, until the user taps it.
 */
class SearchField(ctx: Context, pal: Pal, hint: String) : EditText(ctx) {
    init {
        this.hint = hint
        setHintTextColor(pal.onSurfaceVariant)
        setTextColor(pal.onSurface)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        background = rect(pal.surfaceContainerHigh, ctx.dp(26f))
        setPadding(ctx.dpi(48), 0, ctx.dpi(18), 0)
        gravity = Gravity.CENTER_VERTICAL
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        isFocusable = false
        isFocusableInTouchMode = false
        isCursorVisible = true
        // Tapping the field is what finally gives it focus and shows the keyboard.
        setOnTouchListener { v, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP && !v.isFocusable) { begin(); v.performClick() }
            false
        }
    }

    fun begin() {
        isFocusable = true
        isFocusableInTouchMode = true
        requestFocus()
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    fun reset() {
        setText("")
        clearFocus()
        isFocusable = false
        isFocusableInTouchMode = false
        hideKeyboard()
    }
}

/** A row's icon in the settings: white on a small, softly lit square of its own colour. */
class BadgeDrawable(private val ctx: Context, glyph: String, private val color: Int) : Drawable() {
    private val icon = Glyph(glyph, Color.WHITE)
    private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val edge = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = ctx.dp(0.8f) }
    override fun onBoundsChange(b: android.graphics.Rect) {
        val clamp = android.graphics.Shader.TileMode.CLAMP
        fill.shader = android.graphics.LinearGradient(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), androidx.core.graphics.ColorUtils.blendARGB(color, Color.WHITE, 0.2f), color, clamp)
        edge.shader = android.graphics.LinearGradient(0f, b.top.toFloat(), 0f, b.bottom.toFloat(), 0x66FFFFFF, 0x0DFFFFFF, clamp)
        val i = (b.width() * 0.2f).toInt()
        icon.setBounds(b.left + i, b.top + i, b.right - i, b.bottom - i)
    }
    override fun draw(c: android.graphics.Canvas) {
        val b = bounds; val r = b.width() * 0.29f; val h = edge.strokeWidth / 2
        c.drawRoundRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), r, r, fill)
        c.drawRoundRect(b.left + h, b.top + h, b.right - h, b.bottom - h, r, r, edge)
        icon.draw(c)
    }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/** The background of a page: midnight blue, with a little light from the upper right. */
class PageBack(private val base: Int) : Drawable() {
    private val glow = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    override fun onBoundsChange(b: android.graphics.Rect) {
        val r = maxOf(b.width(), 1) * 1.05f
        glow.shader = android.graphics.RadialGradient(b.width() * 0.86f, -r * 0.18f, r, intArrayOf(withAlpha(Tone.accent, 0x33), withAlpha(Tone.accent, 0x12), withAlpha(Tone.accent, 0)), floatArrayOf(0f, 0.5f, 1f), android.graphics.Shader.TileMode.CLAMP)
    }
    override fun draw(c: android.graphics.Canvas) { c.drawColor(base); if (!Feel.solid) c.drawRect(bounds, glow) }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.OPAQUE
}

/** A switch: a small pill whose white knob slides over. */
class Switch(ctx: Context) : android.widget.CompoundButton(ctx) {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private var at = 0f
    private var slide: android.animation.ValueAnimator? = null
    private val onColour = Tone.seed?.let { Tone.of(it, 0.85f, 0.5f) } ?: 0xFF2172DF.toInt()

    init { minWidth = 0; minHeight = 0; background = null; buttonDrawable = null; isClickable = true }

    override fun setChecked(on: Boolean) {
        val was = isChecked
        super.setChecked(on)
        val to = if (on) 1f else 0f
        slide?.cancel()
        if (was == on || !isLaidOut || Feel.calm) { at = to; invalidate(); return }
        slide = android.animation.ValueAnimator.ofFloat(at, to).apply { duration = 200; interpolator = Feel.ENTER; addUpdateListener { at = it.animatedValue as Float; invalidate() }; start() }
    }

    override fun jumpDrawablesToCurrentState() { super.jumpDrawablesToCurrentState(); slide?.cancel(); at = if (isChecked) 1f else 0f; invalidate() }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(dpi(52), dpi(48))

    override fun onDraw(c: android.graphics.Canvas) {
        val tall = context.dp(28f); val wide = context.dp(46f); val l = (width - wide) / 2; val t = (height - tall) / 2
        paint.clearShadowLayer()
        paint.color = androidx.core.graphics.ColorUtils.blendARGB(0xFF5C677C.toInt(), onColour, at)
        c.drawRoundRect(l, t, l + wide, t + tall, tall / 2, tall / 2, paint)
        val r = context.dp(11.5f); val gap = tall / 2
        paint.color = Color.WHITE
        paint.setShadowLayer(context.dp(2f), 0f, context.dp(1f), 0x40000000)
        c.drawCircle(l + gap + (wide - 2 * gap) * at, t + gap, r, paint)
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Switch"
}

/** A background that is smaller than what can be tapped. */
fun inside(d: Drawable, all: Int): Drawable = Inset(d, all, all)

/** Leaves room around [d], without the view taking that room for its own padding, as it would with a plain InsetDrawable. */
class Inset(d: Drawable, x: Int, y: Int) : android.graphics.drawable.InsetDrawable(d, x, y, x, y) {
    override fun getPadding(r: android.graphics.Rect): Boolean { r.setEmpty(); return false }
}

/** A pill that is lower than the part that can be tapped, by [gap] dp at the top and at the bottom. 0 is no fill. */
fun Context.slim(look: Look, color: Int, gap: Int, radius: Float = 24f - gap): Drawable {
    val g = dpi(gap)
    fun low(c: Int) = Inset(rect(c, dp(radius)), 0, g)
    return ripple(if (color == ACCENT) 0x33000000 else look.press, if (color == 0) null else low(color), low(-1))
}

/** Shows for a moment which thing on the page was meant. */
fun View.glow(radius: Float) {
    val d = rect(withAlpha(ACCENT, 0x55), radius)
    foreground = d
    android.animation.ValueAnimator.ofInt(0x55, 0).apply {
        startDelay = 500; duration = 900
        addUpdateListener { d.setColor(withAlpha(ACCENT, it.animatedValue as Int)) }
        addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(a: android.animation.Animator) { if (foreground === d) foreground = null } })
        if (Feel.calm) postDelayed({ if (foreground === d) foreground = null }, 1500) else start()
    }
}
