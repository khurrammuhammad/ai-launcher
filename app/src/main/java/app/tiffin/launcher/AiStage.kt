package app.tiffin.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import kotlin.math.max
import kotlin.math.min

/**
 * Where everything on the Ask AI page stands. Before a chat the box to type in is in the middle, with the name above it and
 * a few prompts under it. In a chat it is at the bottom, under the answers. It never hides behind the keyboard, and moves
 * along with it.
 */
@SuppressLint("ViewConstructor")
class AiStage(ctx: Context, private val hero: View, private val chat: View, private val composer: View, private val extras: View, private val jump: View) : ViewGroup(ctx) {
    var talking = false
        private set
    private var low = 0
    private var ime = 0
    private val moved = HashMap<View, Float>()
    private var glide = false
    private var keys = false
    private var run: android.animation.ValueAnimator? = null

    init {
        for (v in listOf(chat, hero, extras, composer, jump)) addView(v)
        clipChildren = false
        setWindowInsetsAnimationCallback(object : WindowInsetsAnimation.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
            override fun onPrepare(a: WindowInsetsAnimation) { if (a.typeMask and WindowInsets.Type.ime() != 0) { keys = true; run?.cancel() } }
            override fun onProgress(i: WindowInsets, all: MutableList<WindowInsetsAnimation>): WindowInsets {
                all.firstOrNull { it.typeMask and WindowInsets.Type.ime() != 0 }?.let { at(it.interpolatedFraction) }
                return i
            }
            override fun onEnd(a: WindowInsetsAnimation) { if (a.typeMask and WindowInsets.Type.ime() != 0) { keys = false; at(1f); moved.clear() } }
        })
    }

    fun insets(low: Int, ime: Int) {
        if (this.low == low && this.ime == ime) return
        glide = this.ime != ime; this.low = low; this.ime = ime
        requestLayout()
    }

    fun talk(on: Boolean) {
        if (talking == on) return
        talking = on; glide = true
        chat.visibility = if (on) VISIBLE else GONE
        requestLayout()
    }

    private fun at(t: Float) { for ((v, by) in moved) v.translationY = by * (1f - t) }

    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws); val h = MeasureSpec.getSize(hs)
        setMeasuredDimension(w, h)
        val cw = min(w - dpi(28), dpi(if (talking) 680 else 600))
        val most = max(dpi(120), h - floor() - dpi(8))
        composer.measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(most, MeasureSpec.AT_MOST))
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        hero.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), free)
        extras.measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), free)
        jump.measure(MeasureSpec.makeMeasureSpec(dpi(48), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(dpi(48), MeasureSpec.EXACTLY))
        if (chat.visibility != GONE) chat.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(max(0, h - floor() - composer.measuredHeight - dpi(6)), MeasureSpec.EXACTLY))
    }

    /** What is taken at the bottom: the keyboard, or the bar of the phone. */
    private fun floor() = max(low + dpi(10), ime + dpi(8))

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = width; val h = height
        val ch = composer.measuredHeight; val gap = dpi(26); val under = dpi(12)
        var top = h - floor() - ch
        if (!talking) top = min(top, max(dpi(4), ((h - low - hero.measuredHeight - gap - ch - under - extras.measuredHeight) * 0.42f).toInt()) + hero.measuredHeight + gap)
        val go = glide && !Feel.calm && composer.height > 0
        if (go) { run?.cancel(); moved.clear() }
        fun put(v: View, y: Int) {
            val was = v.top + v.translationY
            val x = (w - v.measuredWidth) / 2
            v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
            if (go) { moved[v] = was - y; v.translationY = was - y } else if (moved.isEmpty()) v.translationY = 0f
        }
        put(composer, top)
        val heroTop = top - gap - hero.measuredHeight
        put(hero, heroTop); show(hero, !talking && heroTop >= -dpi(6))
        val extraTop = top + ch + under
        put(extras, extraTop); show(extras, !talking && extraTop + min(extras.measuredHeight, dpi(48)) <= h - max(low, ime))
        if (chat.visibility != GONE) { chat.layout(0, 0, w, chat.measuredHeight); chat.clipBounds = android.graphics.Rect(0, 0, w, chat.measuredHeight) }
        jump.layout(w / 2 - dpi(24), top - dpi(54), w / 2 + dpi(24), top - dpi(6))
        if (go && !keys) run = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Feel.PANEL; interpolator = Feel.ENTER
            addUpdateListener { at(it.animatedValue as Float) }
            start()
        }
        glide = false
    }

    private fun show(v: View, on: Boolean) {
        if (v.tag == on) return
        v.tag = on
        v.animate().cancel()
        if (on) { v.visibility = VISIBLE; v.animate().alpha(1f).setDuration(if (Feel.calm) 0 else 180).withEndAction(null).start() }
        else if (Feel.calm || !isLaidOut) { v.alpha = 0f; v.visibility = INVISIBLE }
        else v.animate().alpha(0f).setDuration(120).withEndAction { v.visibility = INVISIBLE }.start()
    }
}

/** Behind the page: the wallpaper through dark glass, and nearly solid once there is something to read. */
class Dusk : Drawable() {
    /** 0 before a chat, 1 while reading. */
    var depth = 0f
        set(v) { field = v; invalidateSelf() }
    private val night = Tone.seed?.let { Tone.of(it, 0.4f, 0.075f) } ?: 0xFF0A0F1C.toInt()
    private val veil = Paint()
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onBoundsChange(b: android.graphics.Rect) {
        val h = b.height().toFloat(); val w = b.width().toFloat()
        fun n(a: Int) = withAlpha(night, a)
        veil.shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(n(0xB0), n(0x9E), n(0xC2), n(0xDB)), floatArrayOf(0f, 0.3f, 0.62f, 1f), Shader.TileMode.CLAMP)
        val r = max(w, h) * 0.55f + 1f
        glow.shader = RadialGradient(w * 0.5f, h * 0.26f, r, intArrayOf(withAlpha(Tone.accent, 0x30), withAlpha(Tone.accent, 0x10), withAlpha(Tone.accent, 0)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
    }

    override fun draw(c: Canvas) {
        val b = bounds
        if (Feel.solid) { c.drawColor(night); return }
        c.drawRect(b, veil)
        glow.alpha = ((1f - depth) * 255).toInt()
        c.drawRect(b, glow)
        if (depth > 0f) c.drawColor(withAlpha(ColorUtils.blendARGB(night, 0xFF0D1119.toInt(), 0.5f), (0xF0 * depth).toInt()))
    }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** The mark of Ask AI: a four-pointed star of cut glass. */
class Prism : Drawable() {
    private val body = PathParser.createPathFromPathData("M42 5Q45 -2 48 5C54 28 59 36 85 42Q92 45 85 48C59 54 54 62 48 85Q45 92 42 85C36 62 30 54 5 48Q-2 45 5 42C30 36 36 28 42 5Z")
    private val facet = PathParser.createPathFromPathData("M45 2C39 40 50 41 4 45C41 53 37 63 45 88C49 51 38 50 86 45C54 38 52 30 45 2Z")
    private val spark = PathParser.createPathFromPathData("M45 21Q44 44 68 45Q44 46 45 69Q44 46 22 45Q44 44 45 21Z")
    private val clamp = Shader.TileMode.CLAMP
    private val a = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = LinearGradient(0f, 0f, 76f, 63f, intArrayOf(-1, 0xFF87ECFF.toInt(), 0xFF729BFF.toInt(), 0xFFEBCCFF.toInt(), -1), floatArrayOf(0f, 0.36f, 0.63f, 0.84f, 1f), clamp) }
    private val b = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = LinearGradient(63f, 0f, 27f, 90f, intArrayOf(-1, 0xFFE8FDFF.toInt(), 0xFF9E8CFA.toInt(), 0xFFD5EBFF.toInt()), floatArrayOf(0f, 0.4f, 0.72f, 1f), clamp) }
    private val c = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xAAFFFFFF.toInt() }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f; color = 0xFFE0EAFF.toInt() }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = RadialGradient(45f, 45f, 62f, intArrayOf(0x739BB6FF, 0x2E9BB6FF, 0x009BB6FF), floatArrayOf(0f, 0.5f, 1f), clamp) }

    override fun draw(k: Canvas) {
        val s = bounds.width() / 90f
        k.save(); k.translate(bounds.left.toFloat(), bounds.top.toFloat()); k.scale(s, s)
        k.drawCircle(45f, 45f, 62f, halo)
        k.drawPath(body, a); k.drawPath(body, rim); k.drawPath(facet, b); k.drawPath(spark, c)
        k.restore()
    }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
