package app.tiffin.launcher

import android.annotation.SuppressLint
import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Makes wallpapers. The home screen itself is the preview: it is shown smaller, with its real tiles, on top of the
 * wallpaper that is being made. Nothing on the phone changes until "Set" is tapped.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class Studio(private val act: HomeActivity, private val host: Host) : FrameLayout(act) {
    interface Host {
        /** Shows the home screen inside this part of the screen, or in full when it is null. */
        fun stage(at: RectF?)
        /** Puts the wallpaper behind it, with the colours that Android will take from it. */
        fun show(b: Bitmap, colours: WallpaperColors?, light: Boolean)
        /** Draws the home screen again after the colours or icons were changed in the store. */
        fun restyle()
        /** Where text stands straight on the wallpaper, and in what colour. */
        fun words(): Pair<Rect, Int>
        fun pickPhoto()
        fun systemWallpapers()
        fun leave()
        fun done(what: String, back: (() -> Unit)?)
    }

    private val store = act.store
    private val look = Look(false)
    private val soft = 0xFFC9CDD6.toInt()
    private val ui = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(2) { r -> Thread(r, "studio").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }

    // Everything as it was, for leaving without a change.
    private val toneWas = store.tone
    private val themedWas = store.themed

    var wall: Wall = Wall.parse(store.wall)?.takeIf { Walls.has(act, it) } ?: fresh()
        private set
    private var pal = Walls.PALETTES.indexOfFirst { it.second == wall.colours }
    private var ideas: WallIdeas? = null
    private var tab = 0
    private var stop: (() -> Unit)? = null
    private var full = false
    private var gone = false
    private var top = 0
    private var bottom = 0
    private var keys = 0
    private var swatches: List<Int> = emptyList()

    /** The first picture suits the hour and leaves the choice of colours to the wallpaper. */
    private fun fresh() = Wall(WallStyle.DUNES).apply { colours = Walls.PALETTES[if (java.time.LocalTime.now().hour in 7..16) 1 else 0].second; seed = 11 }

    // ---- parts

    private val glass = View(act).apply { contentDescription = "Preview of your home screen. Tap to see it in full" }
    private val bar = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val title = text(act, "Wallpaper studio", 20f, Color.WHITE, true).apply { setPadding(dpi(6), 0, 0, 0); maxLines = 1; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val panel = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val hint = text(act, "", 13f, Color.WHITE, true).apply {
        gravity = Gravity.CENTER; setPadding(dpi(16), dpi(9), dpi(16), dpi(9)); visibility = View.GONE
        background = ripple(Color.WHITE, rect(0xE6202630.toInt(), dp(20f))); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private lateinit var input: EditText
    private lateinit var go: FrameLayout
    private lateinit var line: TextView
    private val tabs = LinearLayout(act)
    private val strip = FrameLayout(act)
    private val set = text(act, "Set", 15f, ON_ACCENT, true).apply { gravity = Gravity.CENTER; setPadding(dpi(24), 0, dpi(24), 0); setOnClickListener { where() } }

    private fun dp(v: Float) = act.dp(v)
    private fun dpi(v: Int) = act.dpi(v)

    init {
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(glass, LayoutParams(-1, -1))
        bar.addView(round("back", "Close without a change") { host.leave() }, LinearLayout.LayoutParams(dpi(48), dpi(48)))
        bar.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(round("image", "Wallpapers of this phone") { host.systemWallpapers() }, LinearLayout.LayoutParams(dpi(48), dpi(48)).apply { marginEnd = dpi(6) })
        bar.addView(set, LinearLayout.LayoutParams(-2, dpi(42)))
        addView(bar, LayoutParams(-1, dpi(56)))
        addView(hint, LayoutParams(-2, -2))

        panel.addView(prompt(), LinearLayout.LayoutParams(-1, dpi(50)))
        line = text(act, "", 12f, soft).apply { setPadding(dpi(16), dpi(6), dpi(16), 0); maxLines = 2; ellipsize = TextUtils.TruncateAt.END; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE; visibility = View.GONE }
        panel.addView(line, LinearLayout.LayoutParams(-1, -2))
        tabs.background = rect(0x17FFFFFF, dp(21f)); tabs.setPadding(dpi(3), dpi(3), dpi(3), dpi(3))
        for ((i, n) in listOf("Designs", "Photo", "Adjust", "Colours", "Yours").withIndex())
            tabs.addView(text(act, n, 13.5f, Color.WHITE, true).apply { gravity = Gravity.CENTER; maxLines = 1; setOnClickListener { open(i) } }, LinearLayout.LayoutParams(0, dpi(36), 1f))
        panel.addView(tabs, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(10); bottomMargin = dpi(10) })
        panel.addView(strip, LinearLayout.LayoutParams(-1, dpi(196)))
        addView(panel, LayoutParams(-1, -2))
        touches()
        tab = if (wall.style == WallStyle.PHOTO) 1 else 0
        open(tab)
        paint()
    }

    private fun round(glyph: String, name: String, tap: () -> Unit) = ImageView(act).apply {
        if (glyph == "back") { setImageResource(R.drawable.ic_back); setColorFilter(Color.WHITE) } else setImageDrawable(Glyph(glyph, Color.WHITE))
        setPadding(dpi(12), dpi(12), dpi(12), dpi(12)); contentDescription = name
        background = ripple(Color.WHITE, null, rect(Color.WHITE, dp(24f))); setOnClickListener { tap() }
    }

    private fun prompt() = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(16), 0, dpi(4), 0)
        background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0x4D7FA8FF, 0x4DB58CFF, 0x40FF9EC4)).apply { cornerRadius = dp(25f) }
        addView(ImageView(act).apply { setImageDrawable(Glyph("spark", Color.WHITE)) }, LinearLayout.LayoutParams(dpi(20), dpi(20)))
        input = EditText(act).apply {
            hint = "Describe a wallpaper…"; textSize = 15f; setTextColor(Color.WHITE); setHintTextColor(0xCCFFFFFF.toInt()); background = null
            setPadding(dpi(12), 0, dpi(8), 0); setSingleLine(true); filters = arrayOf(InputFilter.LengthFilter(500))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setOnEditorActionListener { _, _, _ -> describe(); true }
        }
        addView(input, LinearLayout.LayoutParams(0, -1, 1f))
        go = FrameLayout(act).apply {
            background = ripple(Color.WHITE, rect(0x33FFFFFF, dp(21f))); contentDescription = "Make it"
            addView(ImageView(act).apply { setImageDrawable(Glyph("up", Color.WHITE)) }, LayoutParams(dpi(20), dpi(20), Gravity.CENTER)); setOnClickListener { describe() }
        }
        addView(go, LinearLayout.LayoutParams(dpi(42), dpi(42)))
    }

    // ---- where things go

    private val beside get() = width > dpi(600) && width > height * 0.7f

    fun setInsets(t: Int, b: Int, k: Int) { if (t == top && b == bottom && k == keys) return; top = t; bottom = b; keys = k; if (width > 0) place() }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); post { if (!gone) { place(); paint() } } }

    private fun place() {
        val pad = dpi(14)
        fun lay(v: View, w: Int, h: Int, g: Int, l: Int, t: Int, r: Int, b: Int) { v.layoutParams = LayoutParams(w, h, g).apply { setMargins(l, t, r, b) } }
        lay(bar, -1, dpi(56), Gravity.TOP, dpi(6), top, pad, 0)
        val side = if (beside) min(dpi(380), width * 45 / 100) else 0
        if (beside) lay(panel, side - pad, -2, Gravity.END or Gravity.CENTER_VERTICAL, 0, top + dpi(56), pad, bottom)
        else lay(panel, -1, -2, Gravity.BOTTOM, pad, 0, pad, bottom + dpi(6))
        // With the keyboard open only the line to type in is left, right above it. The preview stays where it is.
        val typing = keys > bottom
        tabs.visibility = if (typing) View.GONE else View.VISIBLE; strip.visibility = tabs.visibility
        panel.translationY = if (typing && !beside) -(keys - bottom + dp(4f)) else 0f
        if (typing) return
        panel.measure(MeasureSpec.makeMeasureSpec(if (beside) side - pad else width - 2 * pad, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST))
        val room = if (beside) RectF(pad.toFloat(), top + dp(62f), (width - side - pad).toFloat(), height - bottom - pad.toFloat())
        else RectF(pad.toFloat(), top + dp(58f), (width - pad).toFloat(), height - bottom - dp(6f) - panel.measuredHeight - dp(12f))
        val s = min(room.width() / width, room.height() / height)
        val w = width * s; val h = height * s
        val at = RectF(room.centerX() - w / 2, room.centerY() - h / 2, room.centerX() + w / 2, room.centerY() + h / 2)
        frame = if (full) null else at
        host.stage(frame)
        lay(hint, -2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, 0, 0, 0)
        hint.post { hint.translationX = at.centerX() - width / 2f; hint.translationY = at.bottom - hint.height - dp(12f) }
    }
    private var frame: RectF? = null

    private fun whole(on: Boolean) {
        full = on
        for (v in listOf(bar, panel)) { v.animate().alpha(if (on) 0f else 1f).setDuration(180).withEndAction { v.visibility = if (on) View.INVISIBLE else View.VISIBLE }.start(); if (!on) v.visibility = View.VISIBLE }
        hint.alpha = if (on) 0f else 1f
        place()
    }

    /** True when Back only had to leave a part of the studio. */
    fun back(): Boolean { if (working) return true; if (full) { whole(false); return true }; if (stop != null) { halt(); return true }; return false }

    // ---- fingers on the preview

    private fun touches() {
        fun inside(e: MotionEvent) = full || frame?.contains(e.x, e.y) == true
        fun photo() = wall.style == WallStyle.PHOTO
        val tap = GestureDetector(act, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean { hideKeyboard(); if (inside(e)) whole(!full); return true }
            override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean {
                if (!photo() || a == null || !inside(a)) return false
                val s = frame?.let { it.height() / height } ?: 1f
                // A photo that is zoomed further in moves with the finger too.
                wall.fx = (wall.fx + dx / s / width / max(0.35f, wall.zoom - 0.6f)).coerceIn(0f, 1f); wall.fy = (wall.fy + dy / s / height / max(0.35f, wall.zoom - 0.6f)).coerceIn(0f, 1f)
                paint(); return true
            }
        })
        val pinch = ScaleGestureDetector(act, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean { if (!photo()) return false; wall.zoom = (wall.zoom * d.scaleFactor).coerceIn(1f, 5f); paint(); return true }
        })
        glass.setOnTouchListener { _, e -> pinch.onTouchEvent(e); if (!pinch.isInProgress) tap.onTouchEvent(e); true }
        // For a screen reader, which taps without a finger.
        glass.setOnClickListener { whole(!full) }
    }

    // ---- drawing the wallpaper

    private var busy = false
    private var again = false

    /** Draws the current look on another thread. While that runs, any number of further changes become one more round. */
    private fun paint() {
        if (width == 0 || gone) return
        if (busy) { again = true; return }
        busy = true
        val k = wall.copy()
        val size = Walls.canvas(act, store)
        val h = min(size[1], 1280); val w = (size[0].toLong() * h / size[1]).toInt()
        val night = k.pair && act.resources.configuration.isNightModeActive
        pool.execute {
            val b = try { Walls.render(act.applicationContext, if (night) k.nightly() else k, w, h) } catch (_: Throwable) { null }
            val c = b?.let { try { WallpaperColors.fromBitmap(it) } catch (_: Exception) { null } }
            val light = b != null && Walls.wantsDark(b)
            val main = b?.let { main(it) } ?: emptyList()
            ui.post {
                busy = false
                if (gone) return@post
                if (b != null) { shown = b; swatches = main; host.show(b, c, light); if (tab == 3 && !again) colours(); ui.removeCallbacks(check); ui.postDelayed(check, 120) }
                if (again) { again = false; paint() }
            }
        }
    }
    private var shown: Bitmap? = null

    /** The main colours of a picture that differ enough to choose between. */
    private fun main(b: Bitmap): List<Int> {
        val s = Bitmap.createScaledBitmap(b, 24, 24, true); val px = IntArray(576); s.getPixels(px, 0, 24, 0, 0, 24, 24)
        val h = FloatArray(3); val sums = HashMap<Int, FloatArray>()
        for (c in px) {
            androidx.core.graphics.ColorUtils.colorToHSL(c, h)
            val lively = h[1] * (1f - kotlin.math.abs(2 * h[2] - 1f))
            if (lively < 0.08f) continue
            val a = sums.getOrPut((h[0] / 30f).toInt()) { FloatArray(4) }
            a[0] += Color.red(c) * lively; a[1] += Color.green(c) * lively; a[2] += Color.blue(c) * lively; a[3] += lively
        }
        return sums.values.sortedByDescending { it[3] }.take(4).map { Color.rgb((it[0] / it[3]).toInt(), (it[1] / it[3]).toInt(), (it[2] / it[3]).toInt()) }
    }

    // ---- can the clock be read

    private val check = Runnable { judge() }

    private fun clarity(): Float {
        val b = shown ?: return 1f
        val (r, ink) = host.words()
        if (r.isEmpty || width == 0) return 1f
        // The screen shows the middle of the picture.
        val s = max(width.toFloat() / b.width, height.toFloat() / b.height)
        val ox = (b.width - width / s) / 2; val oy = (b.height - height / s) / 2
        val x = (ox + r.left / s).toInt().coerceIn(0, b.width - 2); val y = (oy + r.top / s).toInt().coerceIn(0, b.height - 2)
        val w = (r.width() / s).toInt().coerceIn(1, b.width - x); val h = (r.height() / s).toInt().coerceIn(1, b.height - y)
        val nw = min(90, w); val nh = max(1, nw * h / w).coerceAtMost(120)
        val c = Bitmap.createScaledBitmap(Bitmap.createBitmap(b, x, y, w, h), nw, nh, true); val px = IntArray(nw * nh); c.getPixels(px, 0, nw, 0, 0, nw, nh)
        return Walls.clarity(px, nw, ink)
    }

    private var easing = false

    private fun judge() {
        val clear = clarity() >= Walls.CLEAR
        if (easing) {
            // One step more until it can be read or there is no more to give.
            val now = kotlin.math.abs(wall.calm)
            if (!clear && now < 84) { wall.calm = (if (host.words().second == Color.WHITE) 1 else -1) * (now + 21); paint(); return }
            easing = false
        }
        when {
            wall.calm != 0 -> say("Shaded for the clock  ·  Undo") { wall.calm = 0; paint() }
            !clear -> say("The clock is hard to read  ·  Fix") { easing = true; judge() }
            else -> hint.visibility = View.GONE
        }
    }

    private fun say(s: String, tap: () -> Unit) {
        val i = s.lastIndexOf("  ·  ")
        hint.text = android.text.SpannableString(s).apply { setSpan(android.text.style.ForegroundColorSpan(ACCENT), i + 5, s.length, 0) }
        hint.visibility = View.VISIBLE
        hint.setOnClickListener { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); tap() }
        place()
    }

    // ---- changing it

    private fun use(k: Wall) {
        val was = wall
        wall = k.copy().apply { if (k.style != WallStyle.PHOTO && was.pair) pair = true }
        pal = Walls.PALETTES.indexOfFirst { it.second == wall.colours }
        // Someone who had one picture shaded for the clock wants that for the next one too, as much as it needs.
        if (wall.calm == 0 && was.calm != 0) easing = true
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        paint()
    }

    private fun open(i: Int) {
        tab = i
        for (n in 0 until tabs.childCount) (tabs.getChildAt(n) as TextView).let { t ->
            t.background = if (n == i) rect(ACCENT, dp(18f)) else null
            t.setTextColor(if (n == i) ON_ACCENT else soft); t.isSelected = n == i
        }
        set.background = ripple(0x33000000, rect(ACCENT, dp(21f)))
        when (i) { 0 -> designs(); 1 -> photos(); 2 -> adjust(); 3 -> colours(); else -> yours() }
    }

    private fun page(v: View) { strip.removeAllViews(); strip.addView(v, LayoutParams(-1, -1)) }

    private fun runner(fill: LinearLayout.() -> Unit): HorizontalScrollView = HorizontalScrollView(act).apply {
        isHorizontalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER
        addView(LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; fill() })
    }

    /** A small picture of a look, with a ring round the one in use. */
    private fun LinearLayout.thumb(k: Wall, name: String, on: Boolean, hold: (() -> Unit)? = null, tap: () -> Unit) {
        val w = dpi(66); val h = dpi(108); val r = dp(18f)
        val pic = ImageView(act).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(k.colours[0]) }
        val box = FrameLayout(act).apply {
            background = if (on) GradientDrawable().apply { cornerRadius = r + dp(3f); setStroke(dpi(2), ACCENT) } else null
            addView(pic, LayoutParams(w, h, Gravity.CENTER))
            pic.outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, r) } }
            pic.clipToOutline = true
        }
        addView(LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            addView(box, LinearLayout.LayoutParams(w + dpi(8), h + dpi(8)))
            addView(text(act, name, 11.5f, if (on) Color.WHITE else soft).apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dpi(3), 0, 0) }, LinearLayout.LayoutParams(w + dpi(8), -2))
            contentDescription = name; isSelected = on
            setOnClickListener { tap() }
            if (hold != null) setOnLongClickListener { hold(); true }
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dpi(5) })
        val key = k.copy()
        pool.execute { val b = try { Walls.render(act.applicationContext, key, h, h * 13 / 10) } catch (_: Throwable) { null }; ui.post { pic.setImageBitmap(b) } }
    }

    private fun designs() {
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val got = ideas
        col.addView(runner {
            if (got != null && got.looks.isNotEmpty()) for ((i, k) in got.looks.withIndex()) thumb(k, got.names[i], same(k)) { use(k); designs() }
            else for (s in WallStyle.entries) if (s != WallStyle.PHOTO) {
                val k = Wall(s).apply { colours = wall.colours; seed = if (wall.style == s) wall.seed else 11; emoji = wall.emoji }
                thumb(k, s.title, wall.style == s) { use(wall.copy(s).apply { seed = k.seed; photo = ""; calm = 0 }); designs() }
            }
        })
        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun chip(d: Drawable, name: String, tap: () -> Unit) = FrameLayout(act).apply {
            background = ripple(Color.WHITE, rect(0x1FFFFFFF, dp(21f))); contentDescription = name
            addView(ImageView(act).apply { setImageDrawable(d) }, LayoutParams(dpi(21), dpi(21), Gravity.CENTER)); setOnClickListener { tap() }
        }
        row.addView(chip(Glyph("refresh", Color.WHITE), "Shuffle") {
            val s = Random.nextInt(1, 100_000)
            if (got != null) ideas = WallIdeas(got.say, got.looks.mapIndexed { i, k -> k.copy().apply { seed = s + i } }, got.names)
            if (wall.style != WallStyle.PHOTO) use(ideas?.looks?.getOrNull(got!!.looks.indexOfFirst { same(it) }.coerceAtLeast(0)) ?: wall.copy().apply { seed = s; calm = 0 })
            designs()
        }, LinearLayout.LayoutParams(dpi(42), dpi(42)).apply { marginEnd = dpi(8) })
        if (got != null) row.addView(text(act, "All designs", 13.5f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER; setPadding(dpi(16), 0, dpi(16), 0); background = ripple(Color.WHITE, rect(0x1FFFFFFF, dp(21f))); setOnClickListener { ideas = null; tell(""); designs() }
        }, LinearLayout.LayoutParams(-2, dpi(42)))
        else row.addView(runner {
            for ((i, p) in Walls.PALETTES.withIndex()) addView(FrameLayout(act).apply {
                addView(View(act).apply { background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(p.second[0], p.second[3], p.second[1], p.second[2])).apply { shape = GradientDrawable.OVAL; setStroke(dpi(if (i == pal) 3 else 1), if (i == pal) Color.WHITE else 0x44FFFFFF) } }, LayoutParams(dpi(36), dpi(36), Gravity.CENTER))
                contentDescription = p.first; isSelected = i == pal
                setOnClickListener { use(wall.copy(if (wall.style == WallStyle.PHOTO) WallStyle.AURORA else wall.style).apply { colours = p.second; calm = 0 }); designs() }
            }, LinearLayout.LayoutParams(dpi(44), dpi(44)))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(row, LinearLayout.LayoutParams(-1, dpi(46)).apply { topMargin = dpi(8) })
        val x = ((strip.getChildAt(0) as? LinearLayout)?.getChildAt(0) as? HorizontalScrollView)?.scrollX ?: 0
        page(col)
        col.getChildAt(0).let { v -> v.post { v.scrollTo(x, 0) } }
    }

    private fun same(k: Wall) = wall.style == k.style && wall.seed == k.seed && wall.colours == k.colours

    private fun button(s: String, glyph: String, tap: () -> Unit) = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(dpi(20), 0, dpi(22), 0); background = ripple(Color.WHITE, rect(0x24FFFFFF, dp(24f)))
        addView(ImageView(act).apply { setImageDrawable(Glyph(glyph, Color.WHITE)) }, LinearLayout.LayoutParams(dpi(20), dpi(20)).apply { marginEnd = dpi(10) })
        addView(text(act, s, 14.5f, Color.WHITE, true)); setOnClickListener { tap() }
    }

    private fun photos() {
        val on = wall.style == WallStyle.PHOTO
        page(LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            addView(button(if (on) "Choose another photo" else "Choose a photo", "image") { host.pickPhoto() }, LinearLayout.LayoutParams(-2, dpi(48)))
            addView(text(act, if (on) "Drag and pinch the preview to place it. Adjust can darken or soften it." else "AI Launcher works on its own copy. Your photo stays as it is and never leaves the phone.", 13f, soft).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.15f); setPadding(dpi(24), dpi(14), dpi(24), 0) })
        })
    }

    fun photo(name: String) {
        val old = wall
        wall = Wall(WallStyle.PHOTO).apply { photo = name; colours = old.colours; pair = old.pair }
        ideas = null; open(1); paint()
    }

    private fun adjust() {
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        fun slide(name: String, now: Int, set: (Int) -> Unit) = col.addView(LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(text(act, name, 14f, Color.WHITE), LinearLayout.LayoutParams(dpi(72), -2))
            addView(SeekBar(act).apply {
                max = 100; progress = now; contentDescription = name
                progressTintList = ColorStateList.valueOf(ACCENT); thumbTintList = ColorStateList.valueOf(ACCENT); progressBackgroundTintList = ColorStateList.valueOf(0x66FFFFFF)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, v: Int, user: Boolean) { if (user) { set(v); paint() } }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) {}
                })
            }, LinearLayout.LayoutParams(0, dpi(44), 1f))
        }, LinearLayout.LayoutParams(-1, dpi(47)))
        slide("Darken", wall.dim) { wall.dim = it }
        slide("Soften", wall.soft) { wall.soft = it }
        slide("Edges", wall.edge) { wall.edge = it }
        slide("Tint", wall.wash) { wall.wash = it }
        page(col)
    }

    private fun colours() {
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val all = ArrayList<Triple<String, String, Int?>>()
        all.add(Triple("", "Plain", null)); all.add(Triple("auto", "Match", null))
        for (c in swatches) all.add(Triple(Wall.hex(c), "Colour ${all.size - 1}", c))
        store.tone.let { t -> if (all.none { it.first == t }) Wall.colour(t)?.let { all.add(Triple(t, "Yours", it)) } }
        col.addView(runner {
            for ((key, name, c) in all) addView(LinearLayout(act).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dpi(2), dpi(4), dpi(2), 0)
                val on = store.tone == key
                addView(View(act).apply {
                    background = (if (key == "auto") GradientDrawable(GradientDrawable.Orientation.TL_BR, IntArray(max(2, swatches.size)) { swatches.getOrElse(it) { 0xFF8899AA.toInt() } }) else GradientDrawable().apply { setColor(c ?: 0x33FFFFFF) })
                        .apply { cornerRadius = dp(17f); setStroke(dpi(if (on) 3 else 1), if (on) Color.WHITE else 0x44FFFFFF) }
                }, LinearLayout.LayoutParams(dpi(50), dpi(50)))
                addView(text(act, name, 11.5f, if (on) Color.WHITE else soft).apply { gravity = Gravity.CENTER; setPadding(0, dpi(5), 0, 0) })
                contentDescription = name; isSelected = on
                setOnClickListener { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); store.tone = key; host.restyle(); open(3) }
            }, LinearLayout.LayoutParams(dpi(64), -2))
        })
        fun switch(name: String, sub: String, on: Boolean, set: (Boolean) -> Unit) = col.addView(LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(4), 0, 0, 0)
            addView(LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; addView(text(act, name, 14.5f, Color.WHITE)); addView(text(act, sub, 12f, soft).apply { setPadding(0, dpi(2), 0, 0) }) }, LinearLayout.LayoutParams(0, -2, 1f))
            val s = com.google.android.material.materialswitch.MaterialSwitch(act).apply { isChecked = on; contentDescription = name; setOnCheckedChangeListener { _, v -> set(v) } }
            addView(s); setOnClickListener { s.toggle() }
        }, LinearLayout.LayoutParams(-1, dpi(54)))
        switch("Themed icons", "One colour, to go with the wallpaper", store.themed) { store.themed = it; host.restyle() }
        switch("Darker in dark mode", "Changes with your phone's dark mode", wall.pair) { wall.pair = it; paint() }
        page(col)
    }

    private fun yours() {
        val mine = Walls.saved(act, store)
        if (mine.isEmpty()) { page(text(act, "Wallpapers you set are kept here, to use again.", 13.5f, soft).apply { gravity = Gravity.CENTER; setPadding(dpi(24), 0, dpi(24), dpi(20)) }); return }
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        col.addView(runner { for (k in mine) thumb(k, k.style.title, k == wall, { drop(k) }) { use(k); yours() } })
        col.addView(text(act, "Hold one to delete it", 12f, soft).apply { setPadding(dpi(6), dpi(8), 0, 0) })
        page(col)
    }

    private fun drop(k: Wall) {
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        MaterialAlertDialogBuilder(act).setTitle("Delete this wallpaper?").setMessage(if (k.style == WallStyle.PHOTO) "AI Launcher's copy goes. Your own photo stays, and so does the wallpaper you have now." else "It leaves this list. The wallpaper you have now stays.")
            .setPositiveButton("Delete") { _, _ -> Walls.forget(act, store, k); yours() }.setNegativeButton("Cancel", null).show()
    }

    // ---- in words

    private fun tell(s: String) { line.text = s; line.visibility = if (s.isEmpty()) View.GONE else View.VISIBLE; place() }
    private fun halt() { stop?.invoke(); stop = null; mark(); tell("") }
    private fun mark() { (go.getChildAt(0) as ImageView).setImageDrawable(Glyph(if (stop != null) "pause" else "up", Color.WHITE)); go.contentDescription = if (stop != null) "Stop" else "Make it" }

    private fun offer(i: WallIdeas) {
        ideas = i
        i.looks.firstOrNull()?.let { use(it) }
        input.setText("")
        open(0)
    }

    private fun describe() {
        if (stop != null) { halt(); return }
        val s = input.text.toString().trim()
        if (s.isEmpty()) { input.requestFocus(); return }
        input.hideKeyboard(); input.clearFocus()
        val known = WallWords.local(s, Random.nextInt())
        val who = store.aiMaker?.service?.called; val ai = who != null
        if (known != null && (known.all || !ai)) { offer(WallIdeas("", known.looks, known.names)); tell("Made on this phone" + if (known.all) "" else ", from the words AI Launcher knows"); return }
        if (!ai) { tell("Try a place, a colour or a shape, such as “calm ocean waves”. With an AI service connected, any words work"); return }
        tell("${who?.replaceFirstChar(Char::uppercase)} is designing it. Only your words are sent…")
        stop = WallWords.ask(store, s, wall) { got, why ->
            stop = null
            if (gone) return@ask
            mark()
            if (got != null && got.looks.isNotEmpty()) offer(got) else if (known != null) offer(WallIdeas("", known.looks, known.names))
            tell(got?.say?.ifEmpty { "Designed by $who" } ?: why ?: "")
        }
        mark()
    }

    // ---- keeping it

    private fun where() {
        input.hideKeyboard()
        val note = if (Walls.ours(act, store)) null else "This replaces your current wallpaper. AI Launcher didn't make that one, so it can't bring it back."
        val b = MaterialAlertDialogBuilder(act).setTitle("Set the wallpaper on")
        val list = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(16), dpi(12), dpi(16), 0) }
        var d: androidx.appcompat.app.AlertDialog? = null
        for ((name, glyph, flag) in listOf(Triple("Home screen", "home", WallpaperManager.FLAG_SYSTEM), Triple("Lock screen", "lock", WallpaperManager.FLAG_LOCK), Triple("Both", "pages", WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK)))
            list.addView(button(name, glyph) { d?.dismiss(); put(flag) }.apply { gravity = Gravity.CENTER_VERTICAL }, LinearLayout.LayoutParams(-1, dpi(54)).apply { bottomMargin = dpi(8) })
        if (note != null) list.addView(text(act, note, 13f, soft).apply { setPadding(dpi(6), dpi(6), dpi(6), 0); setLineSpacing(0f, 1.15f) })
        d = b.setView(list).setNegativeButton("Cancel", null).show()
    }

    private fun put(which: Int) {
        val k = wall.copy(); val night = act.resources.configuration.isNightModeActive
        // Only a wallpaper AI Launcher made itself can be put back.
        val before = if (Walls.ours(act, store)) Wall.parse(store.wall) else null
        val home = which and WallpaperManager.FLAG_SYSTEM != 0
        working(true)
        pool.execute {
            val why = Walls.put(act.applicationContext, store, k, which, night)
            ui.post {
                if (gone) return@post
                if (why != null) { working(false); act.toast(why); return@post }
                Walls.save(act, store, k); Walls.sweep(act, store)
                val tone = toneWas; val themed = themedWas
                kept = true
                host.done(if (which == WallpaperManager.FLAG_LOCK) "Lock screen wallpaper set" else "Wallpaper set", if (before == null || !home || which and WallpaperManager.FLAG_LOCK != 0) null else {
                    { store.tone = tone; store.themed = themed; Thread { Walls.put(act.applicationContext, store, before, WallpaperManager.FLAG_SYSTEM, act.resources.configuration.isNightModeActive); ui.post { HomeActivity.refreshWallpaper() } }.start() }
                })
            }
        }
    }
    private var kept = false

    /** While the wallpaper is being set nothing here reacts, so nothing can be changed by accident. */
    var working = false
        private set
    private fun working(on: Boolean) { working = on; title.text = if (on) "Setting…" else "Wallpaper studio"; panel.animate().alpha(if (on) 0.4f else 1f).setDuration(150).start(); set.alpha = if (on) 0.4f else 1f }
    override fun onInterceptTouchEvent(e: MotionEvent) = working

    /** Leaves everything as it was, unless the wallpaper was set. */
    fun close() {
        gone = true
        stop?.invoke(); stop = null
        input.hideKeyboard()
        if (!kept) { store.tone = toneWas; store.themed = themedWas; Walls.sweep(act, store) }
        pool.execute { Walls.letGo() }
        pool.shutdown()
    }
}
