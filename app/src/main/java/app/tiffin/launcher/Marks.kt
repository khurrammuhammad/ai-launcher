package app.tiffin.launcher

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** The Markdown that answers use: headings, bold, italics, lists, quotes, links, tables and code. */
object Marks {
    class Block(val code: Boolean, val lang: String, val text: String)

    private val inline = Regex("\\*\\*(.+?)\\*\\*|`([^`\\n]+)`|\\[([^\\]\\n]+)]\\((https?://[^)\\s]+)\\)|(?<![*\\w])\\*(?=\\S)([^*\\n]+?)(?<=\\S)\\*(?![*\\w])|(https?://[^\\s<>()\\[\\]*`\"]*[^\\s<>()\\[\\]*`\".,;:!?'])")
    private val head = Regex("^#{1,6}\\s+")
    private val dot = Regex("^(\\s*)[-*•]\\s+")
    private val num = Regex("^(\\s*)\\d+[.)]\\s+")
    private val rule = Regex("^\\s*(?:-{3,}|\\*{3,}|_{3,})\\s*$")
    private val split = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(?:\\|\\s*:?-*:?\\s*)*\\|?\\s*$")

    /** Code stands on its own, so it can have its own background and copy button. A block that is still being written counts too. */
    fun blocks(s: String): List<Block> {
        val out = ArrayList<Block>()
        val b = StringBuilder(); var code = false; var lang = ""
        fun end() { val t = b.toString().trim('\n'); if (t.isNotBlank()) out.add(Block(code, lang, t)); b.setLength(0) }
        for (l in s.lines()) {
            val t = l.trimStart()
            if (t.startsWith("```") && (!code || t.trim() == "```")) { end(); code = !code; lang = if (code) t.drop(3).trim().take(20) else ""; continue }
            b.append(l).append('\n')
        }
        end()
        return out
    }

    fun of(ctx: Context, s: String, open: ((String) -> Unit)? = null): CharSequence {
        val out = SpannableStringBuilder()
        fun span(from: Int, vararg w: Any) = w.forEach { out.setSpan(it, from, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        val lines = s.lines()
        var table = false
        for ((i, line) in lines.withIndex()) {
            if (rule.matches(line)) continue
            val row = line.trimStart().startsWith("|")
            if (row && split.matches(line)) continue
            if (out.isNotEmpty()) out.append('\n')
            val at = out.length
            if (row) {
                val cells = line.trim().trim('|').split('|').map { it.trim() }
                val top = !table && lines.getOrNull(i + 1)?.let { split.matches(it) } == true
                table = true
                // A narrow screen has no room for columns: the first cell leads, and the others follow it.
                cells.forEachIndexed { n, c -> val from = out.length; if (n > 0) out.append("   ·   "); inline(out, c, open); if (top || n == 0) span(from, StyleSpan(Typeface.BOLD)) }
                span(at, LeadingMarginSpan.Standard(0, ctx.dpi(12)))
                continue
            }
            table = false
            val h = head.find(line); val d = dot.find(line); val n = num.find(line); val q = line.startsWith(">")
            inline(out, if (h != null) line.substring(h.range.last + 1) else if (d != null) "•  " + line.substring(d.range.last + 1) else if (q) line.drop(1).trim() else line.trimStart(), open)
            if (h != null) span(at, StyleSpan(Typeface.BOLD), RelativeSizeSpan(1.1f))
            if (q) span(at, StyleSpan(Typeface.ITALIC), LeadingMarginSpan.Standard(ctx.dpi(12)))
            if (d != null || n != null) { val deep = 6 * ((d ?: n)!!.groupValues[1].length).coerceAtMost(8); span(at, LeadingMarginSpan.Standard(ctx.dpi(4 + deep), ctx.dpi(20 + deep))) }
        }
        return out
    }

    private fun inline(out: SpannableStringBuilder, s: String, open: ((String) -> Unit)?) {
        var i = 0
        for (m in inline.findAll(s)) {
            out.append(s, i, m.range.first)
            val at = out.length
            val (bold, code, name, url, slant, bare) = m.destructured
            fun span(w: Any) = out.setSpan(w, at, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            when {
                bold.isNotEmpty() -> { inline(out, bold, open); span(StyleSpan(Typeface.BOLD)) }
                code.isNotEmpty() -> { out.append(code); span(TypefaceSpan("monospace")) }
                slant.isNotEmpty() -> { out.append(slant); span(StyleSpan(Typeface.ITALIC)) }
                else -> {
                    out.append(name.ifEmpty { bare.removePrefix("https://").removePrefix("www.").let { if (it.length > 42) it.take(40) + "…" else it } })
                    if (open == null) span(ForegroundColorSpan(ACCENT)) else { val u = url.ifEmpty { bare }; span(object : ClickableSpan() {
                        override fun onClick(v: View) = open(u)
                        override fun updateDrawState(p: TextPaint) { p.color = ACCENT }
                    }) }
                }
            }
            i = m.range.last + 1
        }
        out.append(s, i, s.length)
    }
}

/** An answer as it is being written. Only the part that changed is laid out again. */
class AnswerBody(private val act: HomeActivity, private val look: Look, private val size: Float) : LinearLayout(act) {
    private var had: List<Marks.Block> = emptyList()

    init { orientation = VERTICAL }

    fun set(s: String) {
        val now = Marks.blocks(s)
        while (childCount > now.size) removeViewAt(childCount - 1)
        for ((i, b) in now.withIndex()) {
            val was = had.getOrNull(i)?.takeIf { i < childCount }
            if (was != null && was.code == b.code && was.text == b.text && was.lang == b.lang) continue
            if (was == null || was.code != b.code || was.lang != b.lang) {
                if (i < childCount) removeViewAt(i)
                addView(if (b.code) codeView(b) else words(), i, LayoutParams(-1, -2).apply { if (i > 0) topMargin = act.dpi(10) })
            }
            getChildAt(i).findViewWithTag<TextView>("t").text = if (b.code) b.text else Marks.of(act, b.text) { act.openUrl(it) }
        }
        had = now
    }

    private fun words() = text(act, "", size, look.text).apply { tag = "t"; setLineSpacing(0f, 1.22f); setTextIsSelectable(true); movementMethod = LinkMovementMethod.getInstance() }

    private fun codeView(b: Marks.Block) = LinearLayout(act).apply {
        orientation = VERTICAL
        background = rect(0x40000000, act.dp(14f))
        val top = LinearLayout(act).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(14), 0, act.dpi(4), 0) }
        top.addView(text(act, b.lang.ifEmpty { "Code" }, 12f, withAlpha(look.text, 0xA0)), LayoutParams(0, -2, 1f))
        val body = text(act, "", 13f, look.text).apply { tag = "t"; typeface = Typeface.MONOSPACE; setLineSpacing(0f, 1.15f); setTextIsSelectable(true); setPadding(act.dpi(14), 0, act.dpi(14), act.dpi(14)) }
        top.addView(text(act, "Copy", 13f, ACCENT, true).apply { gravity = Gravity.CENTER; setPadding(act.dpi(12), 0, act.dpi(12), 0); background = ripple(look.press, null, rect(-1, act.dp(16f))); contentDescription = "Copy code"; setOnClickListener { act.copy(body.text) } }, LayoutParams(-2, act.dpi(40)))
        addView(top, LayoutParams(-1, -2)); addView(body, LayoutParams(-1, -2))
    }
}

fun Context.copy(s: CharSequence) = getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("AI Launcher", s.toString()))

/** A service's letter on its own colour, in place of a logo. */
class MarkDrawable(private val s: Service, private val ring: Int = 0) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun draw(c: Canvas) {
        val r = minOf(bounds.width(), bounds.height()) / 2f; val x = bounds.exactCenterX(); val y = bounds.exactCenterY()
        val a = paint.alpha
        if (ring != 0) { paint.color = ring; c.drawCircle(x, y, r, paint) }
        paint.color = s.colour; paint.alpha = a
        c.drawCircle(x, y, if (ring != 0) r * 0.88f else r, paint)
        paint.color = 0xFF14171D.toInt(); paint.alpha = a
        paint.typeface = Fonts.sansMedium; paint.textAlign = Paint.Align.CENTER; paint.textSize = r * (if (s.mark.length > 1) 0.92f else 1.1f)
        c.drawText(s.mark, x, y - (paint.ascent() + paint.descent()) / 2, paint)
    }
    override fun setAlpha(a: Int) { paint.alpha = a }
    override fun setColorFilter(f: ColorFilter?) { paint.colorFilter = f }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
