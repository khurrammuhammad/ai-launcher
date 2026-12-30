package app.tiffin.launcher

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.format.DateUtils
import android.text.format.Formatter
import android.text.style.ForegroundColorSpan
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** The newest version, what is new in it, and one button that puts it in place. */
class UpdateActivity : PageActivity() {
    override fun title() = "Updates"
    private var bar: LoadBar? = null
    /** On the way to Android's switch for installing. The update goes on from there. */
    private var waiting = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        waiting = b?.getBoolean("waiting") ?: false
        // Whoever comes here wants to know now.
        if (b == null && System.currentTimeMillis() - Updates.last(this) !in 0 until 10 * 60_000L) Updates.look(this)
    }
    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putBoolean("waiting", waiting) }

    override fun onStart() {
        super.onStart()
        Updates.onChange = { if (!isFinishing) build() }
        Updates.onPart = { bar?.show(Updates.part) }
    }
    override fun onStop() { super.onStop(); Updates.onChange = null; Updates.onPart = null }

    override fun onResume() {
        super.onResume()
        if (!waiting) return
        waiting = false
        if (Updates.mayInstall(this)) Updates.update(this)
    }

    override fun fill(col: LinearLayout) {
        val step = Updates.step
        val mine = versionOf(this)
        val news = Updates.newer(this)
        val top = news.firstOrNull()
        bar = null

        col.addView(ImageView(this).apply { setImageDrawable(packageManager.getApplicationIcon(packageName)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
            LinearLayout.LayoutParams(dpi(84), dpi(84)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dpi(14) })
        col.addView(centred(if (top != null) "AI Launcher ${top.version}" else if (step == Updates.Step.LOOKING) "Looking for updates…" else if (Updates.last(this) == 0L) "AI Launcher $mine" else "You're up to date", 26f, look.text, true).apply { isAccessibilityHeading = true; setPadding(dpi(8), dpi(16), dpi(8), 0) })
        val under = if (top != null) listOf(day(top.day), Updates.file(this, top)?.let { Formatter.formatShortFileSize(this, it.size) } ?: "", "You have $mine").filter { it.isNotEmpty() }.joinToString("  ·  ")
            else listOf("Version $mine", Updates.last(this).let { if (it == 0L) "" else "Checked " + ago(it) }).filter { it.isNotEmpty() }.joinToString("  ·  ")
        col.addView(centred(under, 14.5f, look.muted, false).apply { setPadding(dpi(8), dpi(7), dpi(8), 0) })

        val at = LinearLayout.LayoutParams(-1, dpi(54)).apply { setMargins(dpi(4), dpi(20), dpi(4), 0) }
        when (step) {
            Updates.Step.LOADING -> {
                bar = LoadBar(this, look).also { it.show(Updates.part); col.addView(it, at) }
                col.addView(quiet("Cancel") { Updates.cancel(this) }, low())
            }
            Updates.Step.CHECKING, Updates.Step.INSTALLING -> {
                col.addView(LoadBar(this, look).apply { say(if (step == Updates.Step.CHECKING) "Checking the file…" else "Installing…") }, at)
                col.addView(centred("The home screen starts again by itself. If Google Play Protect asks, choose Scan app.", 13.5f, look.muted, false).apply { setPadding(dpi(20), dpi(12), dpi(20), dpi(12)); setLineSpacing(0f, 1.1f) })
                if (step == Updates.Step.INSTALLING && Updates.slow) col.addView(quiet("Stop") { Updates.cancel(this) }, low())
            }
            else -> if (top != null) {
                col.addView(main(if (step == Updates.Step.ASKING) "Continue" else if (Updates.error != null) "Try again" else "Update") { go() }, at)
                if (step != Updates.Step.LOOKING) col.addView(quiet("Not now") { finish() }, low())
            } else col.addView(quiet(if (step == Updates.Step.LOOKING) "Checking…" else "Check for updates", true) { Updates.look(this) }.apply { isEnabled = step == Updates.Step.REST; alpha = if (isEnabled) 1f else 0.6f }, at)
        }

        Updates.error?.let { e ->
            if (top == null) col.addView(View(this), LinearLayout.LayoutParams(-1, dpi(14)))
            card(col, null) { row(e, null, Glyph("info", 0xFFFFCB3D.toInt()), 22) }
            if (top != null) col.addView(quiet("Get it from GitHub") { web("${Updates.PAGE}/tag/v${top.version}") }, low())
        }

        if (top != null) for (r in news) changes(col, r, if (r === top) "What's new" else "Also new, from ${r.version}")
        else Updates.known(this).firstOrNull { it.version == mine }?.let { changes(col, it, "New in $mine") }
        if (top != null) note(col, "Your layout, settings, keys and chats stay as they are.")

        card(col, null) {
            toggle("Look for updates every week", "When there is one, the home screen tells you. Nothing is downloaded until you tap Update.", Updates.auto(this@UpdateActivity)) { Updates.auto(this@UpdateActivity, it) }
            link("All versions", "On GitHub") { web(Updates.PAGE) }
        }
    }

    private fun changes(col: LinearLayout, r: Release, title: String) {
        val n = Notes.of(r.notes)
        if (n.intro.isEmpty() && n.points.isEmpty()) return
        card(col, title) {
            box.setPadding(dpi(18), dpi(14), dpi(18), dpi(16))
            if (n.intro.isNotEmpty()) box.addView(text(this@UpdateActivity, n.intro, 15.5f, look.text).apply { setLineSpacing(0f, 1.12f) })
            for ((head, rest) in n.points) {
                val line = LinearLayout(this@UpdateActivity).apply { orientation = LinearLayout.HORIZONTAL }
                line.addView(View(this@UpdateActivity).apply { background = rect(ACCENT, dp(3f)) }, LinearLayout.LayoutParams(dpi(6), dpi(6)).apply { topMargin = dpi(8); marginEnd = dpi(12) })
                val s = SpannableStringBuilder(head)
                if (head.isNotEmpty()) { s.setSpan(TypefaceSpan("sans-serif-medium"), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); s.setSpan(ForegroundColorSpan(look.text), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); if (rest.isNotEmpty()) s.append("\n") }
                s.append(rest)
                line.addView(text(this@UpdateActivity, s, 15f, look.sub).apply { setLineSpacing(0f, 1.14f) }, LinearLayout.LayoutParams(0, -2, 1f))
                box.addView(line, LinearLayout.LayoutParams(-1, -2).apply { if (box.childCount > 0) topMargin = dpi(14) })
            }
        }
    }

    private fun go() {
        if (Updates.mayInstall(this)) { Updates.update(this); return }
        MaterialAlertDialogBuilder(this).setTitle("One switch, once")
            .setMessage("Android asks before an app may install updates. On the next page, turn on the switch for AI Launcher and go back. The update then goes on by itself.")
            .setPositiveButton("Open the page") { _, _ ->
                waiting = true
                try { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) }
                catch (_: Exception) { waiting = false; web(Updates.PAGE) }
            }.setNegativeButton("Not now", null).show()
    }

    private fun low() = LinearLayout.LayoutParams(-1, dpi(48)).apply { setMargins(dpi(4), dpi(4), dpi(4), dpi(4)) }
    private fun centred(s: String, size: Float, colour: Int, bold: Boolean): TextView = text(this, s, size, colour, bold).apply { gravity = Gravity.CENTER; layoutParams = LinearLayout.LayoutParams(-1, -2) }
    private fun main(s: String, tap: () -> Unit) = text(this, s, 16.5f, ON_ACCENT, true).apply { gravity = Gravity.CENTER; background = ripple(0x33000000, rect(ACCENT, dp(27f)), rect(-1, dp(27f))); setOnClickListener { tap() } }
    private fun quiet(s: String, filled: Boolean = false, tap: () -> Unit) = text(this, s, 15.5f, ACCENT, true).apply { gravity = Gravity.CENTER; background = ripple(look.press, if (filled) rect(look.plate, dp(27f)) else null, rect(-1, dp(27f))); setOnClickListener { tap() } }

    private fun day(s: String) = try { LocalDate.parse(s).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)) } catch (_: Exception) { "" }
    private fun ago(t: Long): CharSequence = if (System.currentTimeMillis() - t < 60_000) "just now" else DateUtils.getRelativeTimeSpanString(t, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString().replaceFirstChar { it.lowercase() }
    private fun web(url: String) = Ask.open(this, Intent(Intent.ACTION_VIEW, Uri.parse(url)))
}

/** Takes the button's place and fills up while the file comes in. */
@android.annotation.SuppressLint("ViewConstructor")
class LoadBar(ctx: Context, private val look: Look) : TextView(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val round = Path()
    private var at = 0f

    init {
        gravity = Gravity.CENTER; textSize = 16f; setTextColor(look.text); includeFontPadding = false
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }

    fun show(part: Float) {
        at = part
        text = "Downloading  ${(part * 100).toInt()}%"
        // Read out now and then, not at every step.
        contentDescription = "Downloading, ${(part * 4).toInt() * 25} percent"
        invalidate()
    }
    fun say(s: String) { at = 1f; text = s; contentDescription = s; invalidate() }

    override fun onDraw(c: Canvas) {
        val r = height / 2f
        round.rewind(); round.addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, Path.Direction.CW)
        val n = c.save()
        c.clipPath(round)
        c.drawColor(look.plate)
        paint.color = withAlpha(ACCENT, 0x59)
        c.drawRect(0f, 0f, width * at, height.toFloat(), paint)
        c.restoreToCount(n)
        super.onDraw(c)
    }
}
