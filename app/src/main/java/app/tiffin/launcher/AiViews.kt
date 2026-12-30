package app.tiffin.launcher

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File

/** "5 min ago", "Yesterday" or a date. */
fun ago(at: Long, now: Long = System.currentTimeMillis()): String {
    val z = java.time.ZoneId.systemDefault()
    val d = java.time.Instant.ofEpochMilli(at).atZone(z); val today = java.time.Instant.ofEpochMilli(now).atZone(z).toLocalDate()
    val m = (now - at) / 60_000
    return when {
        m < 1 -> "just now"; m < 60 -> "$m min ago"; d.toLocalDate() == today -> "${m / 60} h ago"
        d.toLocalDate() == today.minusDays(1) -> "yesterday"
        else -> d.format(java.time.format.DateTimeFormatter.ofPattern(if (d.year == today.year) "d MMM" else "d MMM yyyy"))
    }
}

class StopDrawable(color: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    override fun draw(c: Canvas) { val b = bounds; val i = b.width() * 0.22f; val r = b.width() * 0.1f; c.drawRoundRect(b.left + i, b.top + i, b.right - i, b.bottom - i, r, r, paint) }
    override fun setAlpha(a: Int) { paint.alpha = a }
    override fun setColorFilter(f: ColorFilter?) { paint.colorFilter = f }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** A picture or file that goes with a question. */
fun docChip(act: HomeActivity, look: Look, d: Doc, drop: (() -> Unit)?): View = LinearLayout(act).apply {
    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
    background = rect(0x24FFFFFF, act.dp(14f)); setPadding(act.dpi(6), 0, act.dpi(if (drop == null) 12 else 0), 0)
    val pic = ImageView(act).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = rect(0x1FFFFFFF, act.dp(10f)); clipToOutline = true }
    addView(pic, LinearLayout.LayoutParams(act.dpi(36), act.dpi(36)))
    if (d.kind == Piece.Kind.IMAGE) {
        val f = File(Talks.files(act), d.file); val side = act.dpi(36)
        Thread {
            val b = try { ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)) { x, i, _ -> val k = side.toFloat() / minOf(i.size.width, i.size.height); if (k < 1) x.setTargetSize(maxOf(1, (i.size.width * k).toInt()), maxOf(1, (i.size.height * k).toInt())) } } catch (_: Exception) { null }
            if (b != null) act.runOnUiThread { pic.setImageBitmap(b) }
        }.start()
    } else pic.apply { setImageDrawable(Glyph(if (d.kind == Piece.Kind.PDF) "book" else "note", look.text)); val p = act.dpi(8); setPadding(p, p, p, p) }
    val names = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(act.dpi(8), 0, act.dpi(2), 0) }
    names.addView(text(act, d.name, 13f, look.text).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE; maxWidth = act.dpi(150) })
    if (d.note.isNotEmpty()) names.addView(text(act, d.note, 11f, withAlpha(look.text, 0xA0)))
    addView(names)
    if (drop != null) addView(FrameLayout(act).apply {
        addView(ImageView(act).apply { setImageDrawable(act.getDrawable(R.drawable.ic_close)?.mutate()?.apply { setTint(look.sub) }) }, FrameLayout.LayoutParams(act.dpi(16), act.dpi(16), Gravity.CENTER))
        contentDescription = "Remove ${d.name}"; background = ripple(look.press, null, rect(-1, act.dp(20f))); setOnClickListener { drop() }
    }, LinearLayout.LayoutParams(act.dpi(48), act.dpi(48)))
}

/** Cuts off what is too long and fades it out at the bottom. */
class Clip(private val act: HomeActivity) : FrameLayout(act) {
    var most = 0
        set(v) { if (field != v) { field = v; requestLayout() } }
    /** Told after a layout whether something was cut off. */
    var onCut: (Boolean) -> Unit = {}
    private var cut = false
    private val fade = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }

    override fun onMeasure(w: Int, h: Int) {
        super.onMeasure(w, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val now = most > 0 && measuredHeight > most + act.dpi(40)
        if (now) setMeasuredDimension(measuredWidth, most)
        if (now != cut) { cut = now; post { onCut(now) } }
    }
    override fun dispatchDraw(c: Canvas) {
        if (!cut) { super.dispatchDraw(c); return }
        val f = act.dp(56f); val h = height.toFloat()
        c.saveLayer(0f, 0f, width.toFloat(), h, null)
        super.dispatchDraw(c)
        fade.shader = LinearGradient(0f, h - f, 0f, h, 0, 0xFF000000.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(0f, h - f, width.toFloat(), h, fade)
        c.restore()
    }
}

/** One model's answer. On its own it is plain text on the page; next to others it is a card. */
@SuppressLint("ViewConstructor")
class AnswerCard(private val act: HomeActivity, private val page: AiPanel, private val look: Look, private val turn: Turn, val a: Answer, private val group: Boolean, private val column: Boolean, private val last: Boolean) : LinearLayout(act) {
    var parentTurn: View? = null
    private val state = text(act, "", 12f, withAlpha(look.text, 0xA8)).apply { maxLines = 1; accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val body = AnswerBody(act, look, if (group) 15f else 16f)
    private val clip = Clip(act).apply { addView(body, FrameLayout.LayoutParams(-1, -2)) }
    private val more = text(act, "Show all", 13.5f, ACCENT, true).apply { visibility = GONE; gravity = Gravity.CENTER; background = ripple(look.press, null, rect(-1, act.dp(18f))); setOnClickListener { full = true; clip.most = 0; visibility = GONE } }
    private val note = text(act, "", 13f, 0xFFFFCF8A.toInt()).apply { setLineSpacing(0f, 1.12f); setPadding(0, act.dpi(8), 0, 0) }
    private val from = LinearLayout(act).apply { orientation = VERTICAL }
    private val row = LinearLayout(act).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val go = text(act, "", 13.5f, ACCENT, true).apply { gravity = Gravity.CENTER; maxLines = 1; visibility = GONE; background = act.slim(look, look.plate, 5); setOnClickListener { page.goOn(turn, a) } }
    private val twigs = text(act, "", 13f, ACCENT, true).apply {
        gravity = Gravity.CENTER_VERTICAL; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; visibility = GONE; compoundDrawablePadding = act.dpi(7); setPadding(act.dpi(11), 0, act.dpi(13), 0)
        setCompoundDrawablesRelative(Glyph("branch", ACCENT).apply { setBounds(0, 0, act.dpi(16), act.dpi(16)) }, null, null, null)
        background = act.slim(look, withAlpha(ACCENT, 0x1F), 7); setOnClickListener { page.branches(a, it) }
    }
    private var full = false
    private var fromOpen = false
    /** What the buttons were last drawn for, so they aren't made again with every word. */
    private var drawn = ""

    init {
        orientation = VERTICAL
        if (group) { background = GlassDrawable(look, act.dp(22f), true, act.dp(if (a.picked) 2f else 1f)); setPadding(act.dpi(16), act.dpi(12), act.dpi(16), act.dpi(8)) } else setPadding(act.dpi(6), act.dpi(4), act.dpi(6), 0)
        val top = LinearLayout(act).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, act.dpi(2), 0, act.dpi(10)) }
        a.by.service?.let { top.addView(ImageView(act).apply { setImageDrawable(MarkDrawable(it)) }, LayoutParams(act.dpi(22), act.dpi(22)).apply { marginEnd = act.dpi(9) }) }
        top.addView(text(act, a.by.name, 14f, look.text, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LayoutParams(0, -2, 1f))
        top.addView(state, LayoutParams(-2, -2).apply { marginStart = act.dpi(8) })
        addView(top, LayoutParams(-1, -2))
        addView(clip, LayoutParams(-1, -2)); addView(more, LayoutParams(-1, act.dpi(48)))
        addView(note, LayoutParams(-1, -2)); addView(from, LayoutParams(-1, -2)); addView(twigs, LayoutParams(-2, act.dpi(48)).apply { topMargin = act.dpi(4) }); addView(row, LayoutParams(-1, -2)); addView(go, LayoutParams(-1, act.dpi(48)).apply { bottomMargin = act.dpi(6) })
        if (group && !column) { clip.most = act.dpi(if (last) 230 else 120); clip.onCut = { c -> if (!full) more.visibility = if (c) VISIBLE else GONE } }
        bind()
    }

    fun bind() {
        state.text = a.doing?.let { "$it…" } ?: if (a.took > 0 && a.text.isNotEmpty()) String.format(java.util.Locale.getDefault(), "%.1f s", a.took / 1000.0) + (if (a.plan) "  ·  In plan" else a.cost?.takeIf { it > 0 }?.let { "  ·  ${Usage.money(it)}" } ?: "") else ""
        if (!a.live && (a.cost != null || a.plan || a.read > 0)) state.setOnClickListener { page.bill(a) } else { state.setOnClickListener(null); state.isClickable = false }
        val n = page.talkNow()?.let { Talks.branches(it, a) } ?: emptyList()
        twigs.visibility = if (n.isEmpty() || a.live) GONE else VISIBLE; twigs.text = if (n.size == 1) n[0].title else "${n.size} branches"; twigs.contentDescription = "Open " + if (n.size == 1) "the branch ${n[0].title}" else "a branch"
        body.set(a.text)
        clip.visibility = if (a.text.isEmpty()) GONE else VISIBLE
        note.text = a.note; note.visibility = if (a.note == null) GONE else VISIBLE
        val now = "${a.live} ${a.note} ${a.text.isEmpty()} ${if (a.live) 0 else a.sources.size} $fromOpen"
        if (now == drawn) return
        drawn = now
        sources(); buttons()
    }

    private fun sources() {
        from.removeAllViews()
        if (a.live || a.sources.isEmpty()) return
        from.addView(text(act, if (fromOpen) "Hide sources" else "${a.sources.size} source${if (a.sources.size == 1) "" else "s"}", 13f, ACCENT, true).apply {
            gravity = Gravity.CENTER_VERTICAL; setCompoundDrawablesRelative(Glyph("web", ACCENT).apply { setBounds(0, 0, act.dpi(16), act.dpi(16)) }, null, null, null); compoundDrawablePadding = act.dpi(7)
            setPadding(act.dpi(11), 0, act.dpi(13), 0); background = act.slim(look, withAlpha(ACCENT, 0x1F), 7)
            setOnClickListener { fromOpen = !fromOpen; bind() }
        }, LayoutParams(-2, act.dpi(48)).apply { topMargin = act.dpi(5) })
        if (fromOpen) a.sources.forEachIndexed { i, s -> from.addView(LinearLayout(act).apply {
            orientation = HORIZONTAL; setPadding(act.dpi(4), act.dpi(9), act.dpi(4), act.dpi(9)); background = ripple(look.press, null, rect(-1, act.dp(12f)))
            val host = android.net.Uri.parse(s.url).host?.removePrefix("www.") ?: ""
            addView(text(act, "${i + 1}", 12.5f, look.sub, true), LayoutParams(act.dpi(26), -2))
            addView(LinearLayout(act).apply { orientation = VERTICAL; addView(text(act, s.title.ifEmpty { host }, 14f, look.text).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }); addView(text(act, host, 12f, withAlpha(look.text, 0xA0)).apply { setPadding(0, act.dpi(3), 0, 0) }) }, LayoutParams(0, -2, 1f))
            setOnClickListener { act.openUrl(s.url) }
        }, LayoutParams(-1, -2)) }
    }

    private fun buttons() {
        row.removeAllViews(); go.visibility = GONE
        row.translationX = -act.dp(10f)
        fun word(s: String, glyph: String? = null, tap: () -> Unit) = row.addView(text(act, s, 14f, ACCENT, true).apply {
            gravity = Gravity.CENTER; maxLines = 1; setPadding(act.dpi(12), 0, act.dpi(12), 0); background = act.slim(look, 0, 4)
            if (glyph != null) { setCompoundDrawablesRelative(Glyph(glyph, ACCENT).apply { setBounds(0, 0, act.dpi(18), act.dpi(18)) }, null, null, null); compoundDrawablePadding = act.dpi(7) }
            setOnClickListener { tap() }
        }, LayoutParams(-2, act.dpi(48)))
        fun icon(g: String, label: String, tap: (View) -> Unit) = row.addView(page.iconButton(g, label, 20, withAlpha(look.text, 0xC8), tap))
        if (a.live) { if (group) word("Stop") { Runs.stop(a) }; return }
        val words = a.text.isNotEmpty()
        if (words) {
            if (column || group) { icon("copy", "Copy") { act.copy(a.text) }; icon("home", "Keep on Home") { page.keep(turn, a) } }
            else { word("Copy", "copy") { act.copy(a.text) }; word("Keep on Home", "home") { page.keep(turn, a) } }
            icon("more", "More for this answer") { v -> act.aiMenu(v, listOfNotNull(
                MenuEntry("Share", glyph = "share", away = true) { page.share(a.text) },
                MenuEntry("Branch out from here", glyph = "branch", sub = "Goes on in a chat of its own") { page.branch(a) },
                MenuEntry("Try again", glyph = "refresh") { full = false; page.again(a) },
                MenuEntry("Change model", glyph = "swap", sub = "Another one answers in its place", away = true) { page.change(turn, a) },
                if (a.cost != null || a.plan || a.read > 0) MenuEntry("What it took", glyph = "chart") { page.bill(a) } else null), null) }
        }
        if (!words) { word("Retry", "refresh") { page.again(a) }; word("Change model", "swap") { page.change(turn, a) } }
        if (a.note?.let { "Ask AI settings" in it || "AI services" in it } == true) word("Open Ask AI settings") { act.startActivity(android.content.Intent(act, AnswersActivity::class.java)) }
        if (group && a.text.isNotEmpty()) {
            // Next to each other the cards are too narrow for this in the same row.
            if (column) { go.visibility = VISIBLE; go.text = if (a.picked) "Chosen" else "Continue with this"; go.isClickable = !a.picked; go.setTextColor(if (a.picked) look.sub else ACCENT) }
            else { row.addView(View(act), LayoutParams(0, 1, 1f)); if (a.picked) row.addView(text(act, "Chosen", 13f, look.sub, true)) else word("Continue") { page.goOn(turn, a) } }
        }
    }
}

/** A question with its answers under it, or next to each other where there is room. */
@SuppressLint("ViewConstructor")
class TurnView(private val act: HomeActivity, private val page: AiPanel, private val look: Look, private val talk: Talk, private val turn: Turn, across: Int, private val last: Boolean, cards: HashMap<Answer, AnswerCard>) : LinearLayout(act) {
    private val foot = LinearLayout(act).apply { orientation = HORIZONTAL; setPadding(0, act.dpi(2), 0, act.dpi(4)) }

    init {
        orientation = VERTICAL
        setPadding(0, act.dpi(8), 0, act.dpi(10))
        if (turn.docs.isNotEmpty()) addView(HorizontalScrollView(act).apply {
            isHorizontalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER
            addView(LinearLayout(act).apply { orientation = HORIZONTAL; turn.docs.forEach { addView(docChip(act, look, it, null), LayoutParams(-2, act.dpi(48)).apply { marginStart = act.dpi(6) }) } })
        }, LayoutParams(-2, -2).apply { gravity = Gravity.END; bottomMargin = act.dpi(6) })
        if (turn.text.isNotEmpty()) addView(text(act, turn.text, 15.5f, look.text).apply {
            setLineSpacing(0f, 1.15f); setPadding(act.dpi(16), act.dpi(11), act.dpi(16), act.dpi(11)); maxLines = 12; ellipsize = TextUtils.TruncateAt.END
            background = ripple(look.press, rect(withAlpha(ACCENT, 0x30), act.dp(20f)))
            setOnClickListener { maxLines = if (maxLines == 12) Int.MAX_VALUE else 12 }
            setOnLongClickListener { it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); page.questionMenu(turn, it); true }
        }, LayoutParams(-2, -2).apply { gravity = Gravity.END; marginStart = act.dpi(48); bottomMargin = act.dpi(14) })
        val group = turn.answers.size > 1
        for (part in turn.answers.chunked(across)) {
            val row = LinearLayout(act).apply { orientation = HORIZONTAL; isBaselineAligned = false }
            part.forEachIndexed { i, a ->
                val c = AnswerCard(act, page, look, turn, a, group, across > 1, last).also { it.parentTurn = this }
                cards[a] = c
                row.addView(c, LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = act.dpi(10) })
            }
            addView(row, LayoutParams(-1, -2).apply { bottomMargin = act.dpi(if (group) 10 else 4) })
        }
        addView(HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; addView(foot) }, LayoutParams(-1, -2))
        // What came along ends here, and the branch begins.
        if (talk.branch && talk.turns.indexOf(turn) == talk.kept - 1) addView(LinearLayout(act).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            fun rule() = addView(View(act).apply { setBackgroundColor(0x2EFFFFFF) }, LayoutParams(0, act.dpi(1), 1f))
            rule()
            addView(text(act, "Branched off here", 12.5f, ACCENT, true).apply {
                gravity = Gravity.CENTER; compoundDrawablePadding = act.dpi(6); setPadding(act.dpi(12), 0, act.dpi(12), 0); contentDescription = "Branched off here. Open the chat it came from"
                setCompoundDrawablesRelative(Glyph("branch", ACCENT).apply { setBounds(0, 0, act.dpi(15), act.dpi(15)) }, null, null, null)
                background = ripple(look.press, null, rect(-1, act.dp(18f))); setOnClickListener { page.root(talk) }
            }, LayoutParams(-2, act.dpi(48)))
            rule()
        }, LayoutParams(-1, -2).apply { topMargin = act.dpi(6) })
        foot()
    }

    fun bottomOfWords() = getChildAt(childCount - 1).bottom

    /** What can be done with the last question once it is answered. */
    fun foot() {
        foot.removeAllViews()
        if (!last || turn.answers.any { it.live }) return
        fun chip(g: String, s: String, tap: () -> Unit) = foot.addView(text(act, s, 13.5f, look.text, true).apply {
            gravity = Gravity.CENTER; maxLines = 1; setCompoundDrawablesRelative(Glyph(g, ACCENT).apply { setBounds(0, 0, act.dpi(17), act.dpi(17)) }, null, null, null); compoundDrawablePadding = act.dpi(7)
            setPadding(act.dpi(12), 0, act.dpi(15), 0); background = act.slim(look, look.plate, 5); setOnClickListener { tap() }
        }, LayoutParams(-2, act.dpi(48)).apply { marginEnd = act.dpi(8) })
        if (turn.answers.count { it.text.isNotBlank() } > 1) chip("spark", "Combine with ${page.merger(turn).name.let { if (it.length > 18) it.take(17).trimEnd() + "…" else it }}") { page.merge(turn) }
        if (turn.answers.size < 6) chip("plus", "Ask another model") { page.another(turn) }
    }
}

private fun searchBox(act: HomeActivity, look: Look, hint: String, changed: (String) -> Unit) = EditText(act).apply {
    this.hint = hint; setHintTextColor(withAlpha(look.text, 0x90)); setTextColor(look.text); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); setSingleLine(true)
    background = rect(look.plate, act.dp(24f)); setPadding(act.dpi(16), 0, act.dpi(16), 0); gravity = Gravity.CENTER_VERTICAL
    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
    setCompoundDrawablesRelative(Glyph("search", withAlpha(look.text, 0x90)).apply { setBounds(0, 0, act.dpi(19), act.dpi(19)) }, null, null, null); compoundDrawablePadding = act.dpi(10)
    setOnEditorActionListener { v, _, _ -> v.hideKeyboard(); true }
    addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: Editable?) = changed(s?.toString()?.trim() ?: "")
    })
}

/** A list whose rows are made fresh each time, which is quick enough for rows this small and keeps the code short. */
private class Rows(private val act: HomeActivity) : RecyclerView.Adapter<Rows.Holder>() {
    class Holder(val box: FrameLayout) : RecyclerView.ViewHolder(box)
    var rows: List<() -> View> = emptyList()
        @SuppressLint("NotifyDataSetChanged") set(v) { field = v; notifyDataSetChanged() }
    override fun getItemCount() = rows.size
    override fun onCreateViewHolder(p: ViewGroup, t: Int) = Holder(FrameLayout(act).apply { layoutParams = RecyclerView.LayoutParams(-1, -2) })
    override fun onBindViewHolder(h: Holder, i: Int) { h.box.removeAllViews(); h.box.addView(rows[i]()) }
}

/** The cross that closes what lies over the Ask AI page. */
fun crossButton(act: HomeActivity, look: Look, label: String, tap: () -> Unit): View = FrameLayout(act).apply {
    addView(ImageView(act).apply { setImageDrawable(Glyph("close", look.sub)) }, FrameLayout.LayoutParams(act.dpi(20), act.dpi(20), Gravity.CENTER))
    contentDescription = label; tooltipText = label; background = ripple(look.press, null, rect(-1, act.dp(24f))); setOnClickListener { tap() }
    layoutParams = LinearLayout.LayoutParams(act.dpi(48), act.dpi(48))
}

/** Every saved chat, by day, with a search through what was said. With [close] it lies over the page. */
@SuppressLint("ViewConstructor")
class HistoryView(private val act: HomeActivity, private val look: Look, private val open: (String) -> Unit, private val hold: (TalkHead, View) -> Unit, private val fresh: () -> Unit, private val here: () -> String?, close: (() -> Unit)? = null) : LinearLayout(act) {
    private val rows = Rows(act)
    private var q = ""
    private val lm = LinearLayoutManager(act)
    private var at: android.os.Parcelable? = null
    private val box: EditText
    private val empty = text(act, "", 14f, withAlpha(look.text, 0xA0)).apply { setPadding(act.dpi(10), act.dpi(18), act.dpi(10), 0); setLineSpacing(0f, 1.15f) }

    init {
        orientation = VERTICAL
        val top = LinearLayout(act).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (close != null) top.addView(crossButton(act, look, "Close chats", close))
        top.addView(text(act, "Chats", 20f, look.text, true).apply { setPadding(act.dpi(8), 0, 0, 0); isAccessibilityHeading = true }, LayoutParams(0, -2, 1f))
        top.addView(text(act, "New chat", 13.5f, ACCENT, true).apply { gravity = Gravity.CENTER; setPadding(act.dpi(14), 0, act.dpi(14), 0); background = ripple(look.press, null, rect(-1, act.dp(20f))); setOnClickListener { fresh() } }, LayoutParams(-2, act.dpi(48)))
        addView(top, LayoutParams(-1, act.dpi(56)))
        box = searchBox(act, look, "Search chats") { q = it; refresh() }
        addView(box, LayoutParams(-1, act.dpi(48)).apply { bottomMargin = act.dpi(6) })
        addView(empty, LayoutParams(-1, -2))
        addView(RecyclerView(act).apply { layoutManager = lm; adapter = rows; overScrollMode = OVER_SCROLL_NEVER; itemAnimator = null }, LayoutParams(-1, 0, 1f))
    }

    /** How the list stands now, for the next one that is opened. */
    fun left() = ChatsAt(q, lm.onSaveInstanceState())
    fun resume(s: ChatsAt?) { at = s?.list; if (s != null && s.q != q) box.setText(s.q) else refresh() }

    fun refresh() { val s = q; if (s.isEmpty()) fill(Talks.heads) else Talks.search(act, s) { if (s == q) fill(it) } }

    private fun fill(l: List<TalkHead>) {
        empty.visibility = if (l.isEmpty()) VISIBLE else GONE
        empty.text = if (q.isNotEmpty()) "Nothing found for “$q”" else if (act.store.aiKeep) "Your chats are kept here, on this phone only." else "Saving chats is off. You can turn it on in Ask AI settings."
        val out = ArrayList<() -> View>(); var was = ""
        for (h in l) {
            val day = ago(h.used)
            val part = if (h.pinned && q.isEmpty()) "Pinned" else if (day == "yesterday") "Yesterday" else if (day.endsWith("ago") || day == "just now") (if (java.time.Instant.ofEpochMilli(h.used).atZone(java.time.ZoneId.systemDefault()).toLocalDate() == java.time.LocalDate.now()) "Today" else "Yesterday") else "Earlier"
            if (part != was) { was = part; out.add { text(act, part, 12.5f, withAlpha(look.text, 0x99), true).apply { setPadding(act.dpi(10), act.dpi(14), 0, act.dpi(4)) } } }
            out.add { val on = h.id == here(); LinearLayout(act).apply {
                orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = ripple(look.press, if (on) rect(withAlpha(ACCENT, 0x22), act.dp(16f)) else null, rect(-1, act.dp(16f))); layoutParams = FrameLayout.LayoutParams(-1, -2)
                isSelected = on
                addView(LinearLayout(act).apply {
                orientation = VERTICAL; setPadding(act.dpi(10), act.dpi(10), 0, act.dpi(10))
                addView(text(act, h.title, 15f, look.text).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; if (h.root.isNotEmpty()) { setCompoundDrawablesRelative(Glyph("branch", ACCENT).apply { setBounds(0, 0, act.dpi(16), act.dpi(16)) }, null, null, null); compoundDrawablePadding = act.dpi(6) } })
                addView(text(act, listOf(day, h.who).filter { it.isNotEmpty() }.joinToString("  ·  "), 12f, withAlpha(look.text, 0xA0)).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, act.dpi(4), 0, 0) })
                }, LayoutParams(0, -2, 1f))
                addView(FrameLayout(act).apply { addView(ImageView(act).apply { setImageDrawable(Glyph("more", withAlpha(look.text, 0x80))) }, FrameLayout.LayoutParams(act.dpi(18), act.dpi(18), Gravity.CENTER)); contentDescription = "More for ${h.title}"; background = ripple(look.press, null, rect(-1, act.dp(20f))); setOnClickListener { hold(h, it) } }, LayoutParams(act.dpi(44), act.dpi(48)))
                setOnClickListener { hideKeyboard(); open(h.id) }
                setOnLongClickListener { it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); hold(h, it); true }
            } }
        }
        rows.rows = out
        at?.let { lm.onRestoreInstanceState(it); at = null }
    }
}

/**
 * The models of every connected service, as those services list them right now. A tap uses that model alone; the circle adds
 * it to the ones that answer together. With [single] one tap chooses, and there are no circles.
 */
@SuppressLint("ViewConstructor")
class ModelPicker(private val act: HomeActivity, private val look: Look, chosen: List<Pick>, private val single: String?, private var sheet: Service? = null, private val setSheet: (Service) -> Unit = {}, private val give: (List<Pick>) -> Unit) : LinearLayout(act) {
    var done: () -> Unit = {}
    var more: () -> Unit = {}
    private val store = act.store
    private val sel = LinkedHashSet(if (sheet == null) chosen else emptyList())
    private val set: (List<Pick>) -> Unit = { sheet = null; give(it) }
    /** What was in use or starred when the list was opened. It stays put while choosing, so rows don't move under the finger. */
    private val near = LinkedHashSet(chosen)
    private val rows = Rows(act)
    private var q = ""
    private var only = "all"
    private var sorted = false
    /** How up to date the list is. */
    private var fresh = ""
    private val state = text(act, "", 12.5f, withAlpha(look.text, 0xA0)).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
    private val tabs = LinearLayout(act).apply { orientation = HORIZONTAL }
    private val bottom = text(act, "", 15f, ON_ACCENT, true).apply { gravity = Gravity.CENTER; background = ripple(0x33000000, rect(ACCENT, act.dp(24f))); setOnClickListener { done() } }

    init {
        orientation = VERTICAL; setPadding(act.dpi(14), act.dpi(14), act.dpi(14), 0)
        val top = LinearLayout(act).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(crossButton(act, look, if (single == null) "Close models" else "Close without asking another model") { done() })
        top.addView(LinearLayout(act).apply { orientation = VERTICAL; setPadding(act.dpi(4), 0, 0, 0); addView(text(act, single ?: "Models", if (single == null) 20f else 18f, look.text, true).apply { isAccessibilityHeading = true; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }); addView(state, LayoutParams(-1, -2).apply { topMargin = act.dpi(4) }) }, LayoutParams(0, -2, 1f))
        fun icon(g: String, label: String, tap: (View) -> Unit) = top.addView(FrameLayout(act).apply { addView(ImageView(act).apply { setImageDrawable(Glyph(g, look.sub)) }, FrameLayout.LayoutParams(act.dpi(22), act.dpi(22), Gravity.CENTER)); contentDescription = label; background = ripple(look.press, null, rect(-1, act.dp(22f))); setOnClickListener { tap(this) } }, LayoutParams(act.dpi(48), act.dpi(48)))
        icon("more", "More for models") { v -> act.aiMenu(v, listOf(MenuEntry("Refresh the list", glyph = "refresh") { Models.refresh(act, store, 0) }, MenuEntry("Ask AI settings", glyph = "tune", away = true) { more() }), null) }
        addView(top, LayoutParams(-1, act.dpi(58)))
        addView(searchBox(act, look, "Search models") { q = it; list() }, LayoutParams(-1, act.dpi(48)))
        addView(HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; addView(tabs) }, LayoutParams(-1, act.dpi(54)))
        addView(RecyclerView(act).apply { layoutManager = LinearLayoutManager(act); adapter = rows; overScrollMode = OVER_SCROLL_NEVER; itemAnimator = null }, LayoutParams(-1, 0, 1f))
        addView(bottom, LayoutParams(-1, act.dpi(48)).apply { setMargins(0, act.dpi(8), 0, act.dpi(12)) })
        Models.refresh(act, store, 10 * 60_000L)
        refresh()
    }

    fun refresh() {
        val on = Models.connected(store)
        val bad = on.mapNotNull { Models.trouble[it] }
        fresh = if (Models.busy()) "Updating…" else if (bad.isNotEmpty()) bad.first() else Models.updated(store).let { if (it == 0L) "" else "Updated ${ago(it)}" }
        tabs.removeAllViews()
        for ((id, name) in listOf("all" to "All", "stars" to "Favourites") + on.map { it.id to it.title }) tabs.addView(text(act, name, 13.5f, if (only == id) ON_ACCENT else look.text, true).apply {
            gravity = Gravity.CENTER; setPadding(act.dpi(14), 0, act.dpi(14), 0); background = act.slim(look, if (only == id) ACCENT else look.plate, 7); isSelected = only == id
            setOnClickListener { only = id; refresh() }
        }, LayoutParams(-2, act.dpi(48)).apply { marginEnd = act.dpi(8); topMargin = act.dpi(4) })
        list()
    }

    private fun list() {
        val out = ArrayList<() -> View>(); val stars = store.aiStars
        val words = q.lowercase().split(' ').filter { it.isNotEmpty() }
        val all = Models.connected(store).filter { only == "all" || only == "stars" || only == it.id }.associateWith { s -> Models.of(store, s).filter { m ->
            (only != "stars" || m.key in stars) && words.all { w -> m.id.contains(w, true) || m.name.contains(w, true) || m.service.title.contains(w, true) } } }
        fun head(s: String) = out.add { text(act, s, 12.5f, withAlpha(look.text, 0x99), true).apply { setPadding(act.dpi(10), act.dpi(12), 0, act.dpi(4)) } }
        if (q.isEmpty() && only == "all") {
            // What is in use and what was starred comes first; everything else is one filter or search away.
            if (!sorted && all.values.any { it.isNotEmpty() }) { sorted = true; all.values.flatten().filter { it.key in stars }.forEach { near.add(Pick(it.key, Models.show(it))) } }
            if (near.isNotEmpty()) { head("Yours"); near.forEach { p -> out.add { row(p, Models.find(store, p)) } } }
        }
        val pages = if (single != null || only != "all") emptyList() else Sites.picks.filter { s -> words.all { w -> "${s.title} ${s.about} subscription sheet".contains(w, true) } }
        if (pages.isNotEmpty()) { head("Your subscriptions"); pages.forEach { s -> out.add { page(s) } } }
        for ((s, every) in all) {
            val l = if (q.isEmpty() && only == "all") every.filter { m -> near.none { it.key == m.key } } else every
            if (l.isEmpty() && every.isNotEmpty()) continue
            if (l.isEmpty()) { if (q.isEmpty() && only != "stars") out.add { text(act, Models.trouble[s] ?: if (Models.busy(s)) "Loading ${s.title}…" else "No models from ${s.title}", 13.5f, look.sub).apply { setPadding(act.dpi(10), act.dpi(14), act.dpi(10), act.dpi(10)) } }; continue }
            head("${s.title}  ·  ${every.size}")
            if (s == Service.OPENAI && Accounts.plan(store, s)) out.add { text(act, "Using ChatGPT plan  ·  Manage usage", 13f, ACCENT, true).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(10), 0, act.dpi(10), 0); layoutParams = FrameLayout.LayoutParams(-1, act.dpi(48)); background = ripple(look.press, null, rect(-1, act.dp(14f))); setOnClickListener { Sites.show(act, AnswersActivity.USAGE, false) } } }
            val short = q.isEmpty() && only == "all" && l.size > 6
            for (m in if (short) l.take(5) else l) { val p = Pick(m.key, Models.show(m)); out.add { row(p, m) } }
            if (short) out.add { text(act, "All ${every.size} from ${s.title}", 13.5f, ACCENT, true).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(48), 0, 0, 0); layoutParams = FrameLayout.LayoutParams(-1, act.dpi(48)); background = ripple(look.press, null, rect(-1, act.dp(14f))); setOnClickListener { only = s.id; refresh() } } }
        }
        if (out.isEmpty()) out.add { text(act, if (only == "stars") "Tap the star next to a model to keep it here." else "No model matches “$q”", 14f, look.sub).apply { setPadding(act.dpi(10), act.dpi(18), act.dpi(10), 0) } }
        rows.rows = out
        state.text = listOf(if (single == null && sel.isNotEmpty()) "${sel.size} selected" else "", fresh).filter { it.isNotEmpty() }.joinToString("  ·  ")
        bottom.visibility = if (single == null) VISIBLE else GONE
        bottom.text = if (sel.size > 1) "Done  ·  ${sel.size} answer together" else "Done"
    }

    /** A service that answers on its own page. It is chosen by itself, since its answer can't be put next to others. */
    private fun page(s: Service) = LinearLayout(act).apply {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = act.dpi(58); layoutParams = FrameLayout.LayoutParams(-1, -2)
        setPadding(act.dpi(8), act.dpi(6), act.dpi(10), act.dpi(6))
        val on = s == sheet
        background = ripple(look.press, if (on) rect(withAlpha(ACCENT, 0x22), act.dp(16f)) else null, rect(-1, act.dp(16f)))
        addView(ImageView(act).apply { setImageDrawable(MarkDrawable(s)) }, LayoutParams(act.dpi(28), act.dpi(28)).apply { marginEnd = act.dpi(12) })
        addView(LinearLayout(act).apply {
            orientation = VERTICAL
            addView(text(act, s.app, 15f, look.text))
            addView(text(act, "Opens in a sheet, on your own plan", 12f, withAlpha(look.text, 0x9C)).apply { setPadding(0, act.dpi(3), 0, 0) })
        }, LayoutParams(0, -2, 1f))
        addView(ImageView(act).apply { setImageDrawable(Glyph(if (on) "done" else "web", if (on) ACCENT else withAlpha(look.text, 0x80))) }, LayoutParams(act.dpi(22), act.dpi(22)))
        contentDescription = "${s.app}, opens in a sheet" + if (on) ", chosen" else ""
        setOnClickListener { sheet = s; sel.clear(); setSheet(s); done() }
    }

    private fun row(p: Pick, m: LiveModel?) = LinearLayout(act).apply {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = act.dpi(58); layoutParams = FrameLayout.LayoutParams(-1, -2)
        setPadding(act.dpi(8), act.dpi(6), 0, act.dpi(6))
        val on = p in sel
        background = ripple(look.press, if (on) rect(withAlpha(ACCENT, 0x22), act.dp(16f)) else null, rect(-1, act.dp(16f)))
        p.service?.let { addView(ImageView(act).apply { setImageDrawable(MarkDrawable(it)) }, LayoutParams(act.dpi(28), act.dpi(28)).apply { marginEnd = act.dpi(12) }) }
        val names = LinearLayout(act).apply { orientation = VERTICAL }
        val line = LinearLayout(act).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        line.addView(text(act, p.name, 15f, look.text).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LayoutParams(-2, -2, 0f))
        if (m != null && Models.fresh(m)) line.addView(text(act, "NEW", 10.5f, ON_ACCENT, true).apply { background = rect(ACCENT, act.dp(7f)); setPadding(act.dpi(6), act.dpi(2), act.dpi(6), act.dpi(2)) }, LayoutParams(-2, -2).apply { marginStart = act.dpi(8) })
        names.addView(line)
        val room = m?.room?.let { if (it >= 1_000_000) "${it / 1_000_000}M context" else if (it >= 1000) "${it / 1000}K context" else "" } ?: ""
        val sub = listOf(m?.price ?: "", room).filter { it.isNotEmpty() }.joinToString("  ·  ").ifEmpty { p.id }
        names.addView(text(act, sub, 12f, withAlpha(look.text, 0x9C)).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, act.dpi(3), 0, 0) })
        addView(names, LayoutParams(0, -2, 1f))
        fun side(d: Drawable, label: String, tap: () -> Unit) = addView(FrameLayout(act).apply { addView(ImageView(act).apply { setImageDrawable(d) }, FrameLayout.LayoutParams(act.dpi(22), act.dpi(22), Gravity.CENTER)); contentDescription = label; background = ripple(look.press, null, rect(-1, act.dp(20f))); setOnClickListener { tap() } }, LayoutParams(act.dpi(48), act.dpi(48)))
        val star = p.key in store.aiStars
        side(Glyph("star", if (star) 0xFFFFD166.toInt() else withAlpha(look.text, 0x4D)), if (star) "Remove ${p.name} from favourites" else "Add ${p.name} to favourites") { store.aiStars = if (star) store.aiStars - p.key else store.aiStars + p.key; list() }
        if (single == null) side(Glyph(if (on) "done" else "ring", if (on) ACCENT else withAlpha(look.text, 0x80)), if (on) "Take ${p.name} out of the comparison" else "Add ${p.name} to the comparison") {
            if (on) { if (sel.size > 1) sel.remove(p) } else if (sel.size >= 6) act.toast("Up to six models can answer together") else sel.add(p)
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); set(sel.toList()); list()
        }
        contentDescription = (if (single == null) "Use only ${p.name}" else "Ask ${p.name} now") + if (on) ". Chosen" else ""
        setOnClickListener { set(listOf(p)); done() }
    }
}
