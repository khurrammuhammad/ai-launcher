package app.tiffin.launcher

import android.graphics.drawable.Drawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.max

/** The page to the right of the home screen: write or say a prompt once, and send it to any AI app on the phone. */
class AiPanel(private val act: HomeActivity) : SidePanel(act, false) {
    private val store = act.store
    private val look = Look(false)
    private val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(act).apply { overScrollMode = OVER_SCROLL_NEVER; isVerticalScrollBarEnabled = false; clipToPadding = false; addView(col) }
    private val apps = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val saved = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val reading = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    /** Unfolded: saved prompts and news have the page on the right. */
    private val side = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val sideScroll = ScrollView(act).apply { overScrollMode = OVER_SCROLL_NEVER; isVerticalScrollBarEnabled = false; clipToPadding = false; visibility = GONE; addView(side) }
    private var target: AppEntry? = null
    private var loading = false
    private val chat = Chat(store)
    private var answer = ""
    private val answerBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; visibility = GONE }

    private val input = EditText(act).apply {
        background = null
        hint = "Ask anything"
        setTextColor(look.text); setHintTextColor(withAlpha(look.text, 0x99))
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 17f)
        gravity = Gravity.TOP or Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        minLines = 3; maxLines = 8
        setPadding(act.dpi(18), act.dpi(16), act.dpi(18), act.dpi(8))
        // The page scrolls, but a long prompt scrolls inside its own box first.
        setOnTouchListener { v, _ -> if (v.canScrollVertically(1) || v.canScrollVertically(-1)) v.parent.requestDisallowInterceptTouchEvent(true); false }
    }
    private val sendLabel = text(act, "Send", 15f, ON_ACCENT, true).apply {
        gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        setPadding(act.dpi(14), 0, act.dpi(14), 0)
        background = ripple(0x33000000, rect(ACCENT, act.dp(21f)))
        setOnClickListener { if (ApiKey.isSet(store)) ask(input.text.toString()) else target?.let { send(it) } }
    }

    init {
        setBackgroundColor(0xD60B0E15.toInt())
        addView(scroll, LayoutParams(-1, -1))
        addView(sideScroll, LayoutParams(-1, -1, Gravity.END))
        // Keeps the keyboard away until the box is tapped.
        isFocusableInTouchMode = true
        col.addView(text(act, "Ask AI", 28f, look.text, true).apply { setPadding(act.dpi(8), act.dpi(14), 0, act.dpi(14)); isAccessibilityHeading = true })
        val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; background = GlassDrawable(look, act.dp(24f), false, act.dp(1f)) }
        box.addView(input, LinearLayout.LayoutParams(-1, -2))
        val bar = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(8), 0, act.dpi(10), act.dpi(10)) }
        bar.addView(button("mic", "Speak the prompt") { act.speakPrompt() })
        bar.addView(button("paste", "Paste") { put(Assistants.fill(act, "{clipboard}"), true) })
        bar.addView(button("star", "Save this prompt") { act.savePrompt(input.text.toString().trim(), null) { showSaved() } })
        bar.addView(button("close", "Clear") { input.setText("") })
        bar.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f))
        bar.addView(sendLabel, LinearLayout.LayoutParams(-2, act.dpi(42)))
        box.addView(bar, LinearLayout.LayoutParams(-1, -2))
        col.addView(box, LinearLayout.LayoutParams(-1, -2))
        col.addView(answerBox, LinearLayout.LayoutParams(-1, -2))
        col.addView(apps, LinearLayout.LayoutParams(-1, -2))
        col.addView(saved, LinearLayout.LayoutParams(-1, -2))
        col.addView(reading, LinearLayout.LayoutParams(-1, -2))
    }

    private fun button(glyph: String, label: String, tap: () -> Unit) = FrameLayout(act).apply {
        val d: Drawable? = if (glyph == "close") act.getDrawable(R.drawable.ic_close)?.mutate()?.apply { setTint(look.sub) } else Glyph(glyph, look.sub)
        addView(ImageView(act).apply { setImageDrawable(d) }, LayoutParams(act.dpi(21), act.dpi(21), Gravity.CENTER))
        contentDescription = label
        background = ripple(look.press, null, rect(-1, act.dp(21f)))
        setOnClickListener { tap() }
        layoutParams = LinearLayout.LayoutParams(act.dpi(40), act.dpi(42))
    }

    fun setSplit(on: Boolean) {
        val half = if (on) resources.displayMetrics.widthPixels / 2 else -1
        (scroll.layoutParams as LayoutParams).width = half
        (sideScroll.layoutParams as LayoutParams).width = half
        sideScroll.visibility = if (on) VISIBLE else GONE
        for (v in listOf(saved, reading)) { (v.parent as LinearLayout).removeView(v); (if (on) side else col).addView(v, LinearLayout.LayoutParams(-1, -2)) }
        requestLayout()
    }

    fun setInsets(top: Int, bottom: Int, ime: Int) {
        (sideScroll.layoutParams as LayoutParams).topMargin = top
        sideScroll.setPadding(act.dpi(14), 0, act.dpi(14), max(bottom, ime) + act.dpi(24))
        // The list ends below the status bar, so nothing slides under the clock.
        (scroll.layoutParams as LayoutParams).topMargin = top
        scroll.setPadding(act.dpi(14), 0, act.dpi(14), max(bottom, ime) + act.dpi(24))
        scroll.requestLayout()
    }

    /** Puts words in the box: after what is there, or instead of it. */
    fun put(s: String, add: Boolean = false) {
        if (s.isEmpty()) { act.toast("Nothing is copied"); return }
        val now = input.text.toString()
        input.setText(if (add && now.isNotBlank()) now.trimEnd() + "\n" + s else s)
        input.setSelection(input.text.length)
        scroll.smoothScrollTo(0, 0)
    }

    private fun send(e: AppEntry) {
        hideKeyboard()
        val s = input.text.toString()
        input.setText("")
        Assistants.send(act, e, s)
    }

    // ---- answers on the page

    /** Asks Claude here. A question asked while an answer is on the page carries on that chat. */
    fun ask(question: String) {
        val q = question.trim()
        if (q.isEmpty()) return
        hideKeyboard()
        input.setText("")
        store.addRecentPrompt(q)
        answer = ""
        showAnswer(q)
        scroll.smoothScrollTo(0, 0)
        val body = answerBox.findViewWithTag<TextView>("body")
        val note = answerBox.findViewWithTag<TextView>("note")
        chat.ask(q, object : Chat.Watcher {
            override fun onText(s: String) { answer = s; body.visibility = VISIBLE; body.text = Marks.of(act, s); note.text = "Writing…" }
            override fun onEnd(s: String, n: String?) {
                answer = s
                body.visibility = if (s.isEmpty()) GONE else VISIBLE
                body.text = Marks.of(act, s)
                note.text = n ?: ""
                note.visibility = if (n == null) GONE else VISIBLE
                // A question that failed goes back in the box, so it isn't lost.
                if (s.isEmpty() && n != null && input.text.isEmpty()) input.setText(q)
                buttons(q, n != null)
            }
        })
        buttons(q)
    }

    private fun showAnswer(q: String) {
        answerBox.removeAllViews()
        answerBox.visibility = VISIBLE
        input.hint = "Ask a follow-up"
        answerBox.addView(head("Claude", "New chat") { chat.reset(); answerBox.visibility = GONE; answerBox.removeAllViews(); input.hint = "Ask anything" })
        val card = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; background = GlassDrawable(look, act.dp(24f), true, act.dp(1f)); setPadding(act.dpi(18), act.dpi(16), act.dpi(18), act.dpi(10)) }
        card.addView(text(act, q, 14f, withAlpha(look.text, 0xB0)).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END; setPadding(0, 0, 0, act.dpi(10)) })
        card.addView(text(act, "", 16f, look.text).apply { tag = "body"; visibility = GONE; setLineSpacing(0f, 1.2f); setTextIsSelectable(true) })
        card.addView(text(act, "Thinking…", 13f, withAlpha(look.text, 0xA8)).apply { tag = "note"; setPadding(0, act.dpi(8), 0, act.dpi(4)); accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE })
        card.addView(LinearLayout(act).apply { tag = "buttons"; orientation = LinearLayout.HORIZONTAL; setPadding(0, act.dpi(6), 0, 0); translationX = -act.dp(14f) })
        answerBox.addView(card, LinearLayout.LayoutParams(-1, -2))
    }

    private fun buttons(q: String, failed: Boolean = false) {
        val row = answerBox.findViewWithTag<LinearLayout>("buttons") ?: return
        row.removeAllViews()
        fun add(s: String, tap: () -> Unit) = row.addView(text(act, s, 14f, ACCENT, true).apply {
            setPadding(act.dpi(14), act.dpi(9), act.dpi(14), act.dpi(9)); background = ripple(look.press, null, rect(-1, act.dp(18f))); setOnClickListener { tap() }
        })
        if (chat.busy) add("Stop") {
            chat.stop()
            answerBox.findViewWithTag<TextView>("note")?.apply { visibility = VISIBLE; text = "Stopped" }
            buttons(q, true)
        } else {
            if (answer.isNotEmpty()) {
                add("Copy") { act.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Answer", answer)) }
                add("Keep") { act.keepAnswer(q, answer) }
                add("Share") { act.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, answer), null)) }
            }
            if (failed) add("Try again") { ask(q) }
        }
    }

    /** Brings the page up to date. Called as it starts to slide in. */
    fun refresh() {
        showApps(); showSaved(); showReading()
        if (store.aiReading && !loading && System.currentTimeMillis() - store.sp.getLong("feedTs", 0) > 3_600_000L) {
            loading = true
            Thread {
                val got = Assistants.stories()
                act.runOnUiThread { loading = false; if (got.isNotEmpty()) store.stories = got; if (!act.isDestroyed) showReading() }
            }.start()
        }
    }

    private fun head(s: String, action: String? = null, tap: () -> Unit = {}) = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(act.dpi(8), act.dpi(20), 0, act.dpi(6))
        addView(text(act, s, 13f, withAlpha(look.text, 0xA8), true), LinearLayout.LayoutParams(0, -2, 1f))
        if (action != null) addView(text(act, action, 13f, ACCENT, true).apply {
            setPadding(act.dpi(12), act.dpi(8), act.dpi(12), act.dpi(8)); background = ripple(look.press, null, rect(-1, act.dp(16f))); setOnClickListener { tap() }
        })
    }

    fun showApps() {
        apps.removeAllViews()
        val list = Assistants.all(act, store, act.shelfModel)
        target = list.firstOrNull()
        val own = ApiKey.isSet(store)
        sendLabel.visibility = if (target == null && !own) GONE else VISIBLE
        sendLabel.text = if (own) "Ask Claude" else "Send to ${target?.label}"
        sendLabel.maxWidth = act.dpi(154)
        apps.addView(head(if (list.isEmpty()) "No AI apps found. Move one to the AI shelf in the app drawer" else "Tap an app to send it there. Hold to make it the first choice"))
        val style = DrawerStyle(act, store, act.pal)
        for (part in list.take(12).chunked(4)) {
            val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
            for (e in part) row.addView(AppCell(act, look).apply {
                bind(e, style)
                setOnClickListener { send(e) }
                setOnLongClickListener { store.aiApp = e.key; showApps(); act.toast("Prompts go to ${e.label} first"); true }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            repeat(4 - part.size) { row.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f)) }
            apps.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun line(title: String, sub: String, lines: Int, tap: () -> Unit, hold: ((View) -> Unit)? = null): View = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(act.dpi(16), act.dpi(12), act.dpi(16), act.dpi(12))
        background = ripple(look.press, GlassDrawable(look, act.dp(18f), false, act.dp(1f)), rect(-1, act.dp(18f)))
        addView(text(act, title, 15f, look.text).apply { maxLines = lines; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1.1f) })
        addView(text(act, sub, 12f, withAlpha(look.text, 0xA0)).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, act.dpi(4), 0, 0) })
        setOnClickListener { tap() }
        if (hold != null) setOnLongClickListener { hold(it); true }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = act.dpi(8) }
    }

    fun showSaved() {
        saved.removeAllViews()
        saved.addView(head("Saved prompts", "New") { act.savePrompt("", null) { showSaved() } })
        for (p in store.prompts) saved.addView(line(p.title, p.text.replace('\n', ' '), 1, { put(Assistants.fill(act, p.text)) }) { v -> act.promptMenu(p, v) { showSaved() } })
        val recent = store.recentPrompts
        if (recent.isEmpty()) return
        saved.addView(head("Recent", "Clear") { store.clearRecentPrompts(); showSaved() })
        for (s in recent) saved.addView(line(s.replace('\n', ' '), "Tap to use again", 1, { put(s) }))
    }

    private fun showReading() {
        reading.removeAllViews()
        if (!store.aiReading) return
        val list = store.stories
        reading.addView(head(if (list.isEmpty()) (if (loading) "Loading AI news…" else "AI news isn't available right now") else "AI papers and news"))
        for (s in list) reading.addView(line(s.title, s.sub, 2, { act.openUrl(s.url) }))
    }
}
