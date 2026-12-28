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
