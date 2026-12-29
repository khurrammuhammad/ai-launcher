package app.tiffin.launcher

import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.max

/**
 * The page to the right of the home screen: a workspace for every AI service the user has a key for. A question goes to one
 * model or to several at once, and the answers are written here. Without a key, prompts go to the AI apps on the phone.
 */
class AiPanel(private val act: HomeActivity) : SidePanel(act, false) {
    private val store = act.store
    private val look = Look(false)
    private var split = false
    private var top = 0
    private var low = 0
    private var ime = 0

    /** Folded and unfolded are two screens on some phones. Both show the same chat. */
    private var talk: Talk? get() = now; set(v) { now = v }
    fun talkNow() = talk
    private var wasReady: Boolean? = null
    /** The question being changed. It and what came after it are only replaced once the new one is sent. */
    private var editing: Turn? = null
    private val docs = ArrayList<Doc>()
    private var opening = 0
    private var target: AppEntry? = null
    private var loading = false
    private val ready get() = Models.connected(store).isNotEmpty()
    /** Who answers the next question. */
    private var members: List<Pick>
        get() = (talk?.members?.filter { p -> p.service?.let { Models.on(store, it) } == true } ?: emptyList()).ifEmpty { store.aiPicks }.ifEmpty { Models.defaults(store).take(1) }
        set(v) { talk?.let { it.members = v; Talks.save(act, store, it) }; store.aiPicks = v; store.aiSheet = null; pills() }
    /** The page that takes the next question, when that was chosen and not a model. */
    private val sheet get() = if (ready) store.aiSheet else null

    // ---- the parts of the page

    private val pane = HistoryView(act, look, { open(it) }, { h, v -> chatMenu(h.id, v) }) { fresh() }
    private val main = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val shell = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
    private val title = text(act, "Ask AI", 21f, look.text, true).apply {
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(6), 0, act.dpi(6), 0); isAccessibilityHeading = true
        background = ripple(look.press, null, rect(-1, act.dp(16f)))
        setOnClickListener { talk?.let { t -> chatMenu(t.id, this) } }
    }
    private val chart = iconButton("chart", "Usage and cost", 22) { hideKeyboard(); act.startActivity(Intent(act, UsageActivity::class.java)) }
    private val gear = iconButton("gear", "AI services", 22) { settings() }
    private val plus = iconButton("plus", "New chat", 24) { fresh() }

    private val homeCol = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val home = scroller(homeCol)
    private val welcome = column(); private val recent = column(); private val sheets = column(); private val apps = column(); private val saved = column(); private val reading = column()
    private val chatCol = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val chat = scroller(chatCol).apply { visibility = GONE }
    private val cards = HashMap<Answer, AnswerCard>()
    private val jump = iconButton("down", "To the end", 20) { chat.smoothScrollTo(0, chatCol.height) }.apply { background = ripple(look.press, rect(look.strongFill, act.dp(21f))); visibility = GONE; elevation = act.dp(4f) }
    private val over = FrameLayout(act).apply { visibility = GONE; isClickable = true; setBackgroundColor(0x99000000.toInt()); setOnClickListener { shut() } }

    private val docRow = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setPadding(act.dpi(10), act.dpi(10), act.dpi(2), 0) }
    private val docScroll = HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; visibility = GONE; addView(docRow) }
    private val input = EditText(act).apply {
        background = null
        hint = "Ask anything"
        setTextColor(look.text); setHintTextColor(withAlpha(look.text, 0x99))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
        gravity = Gravity.TOP or Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        minLines = 1; maxLines = 7
        setPadding(act.dpi(18), act.dpi(14), act.dpi(18), act.dpi(6))
        // A long prompt scrolls inside its own box first.
        setOnTouchListener { v, _ -> if (v.canScrollVertically(1) || v.canScrollVertically(-1)) v.parent.requestDisallowInterceptTouchEvent(true); false }
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = sendState()
        })
    }
    private val web = iconButton("web", "Search the web", 21) { store.aiWeb = !store.aiWeb; webState(); act.toast(if (store.aiWeb) "Models search the web when it helps" else "Web search is off") }
    private val pill = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(8), 0, act.dpi(12), 0)
        background = ripple(look.press, rect(0x1FFFFFFF, act.dp(19f)), rect(-1, act.dp(19f)))
        setOnClickListener { if (ready) pick() else settings() }
    }
    private val sendGlyph = ImageView(act)
    private val go = FrameLayout(act).apply {
        addView(sendGlyph, LayoutParams(act.dpi(22), act.dpi(22), Gravity.CENTER))
        setOnClickListener { val t = talk; if (t != null && Runs.busy(t)) Runs.stop(t) else ask(input.text.toString()) }
    }
    /** Without a key the prompt goes to an app. */
    private val toApp = text(act, "", 14.5f, ON_ACCENT, true).apply {
        gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(act.dpi(14), 0, act.dpi(14), 0); maxWidth = act.dpi(170)
        background = ripple(0x33000000, rect(ACCENT, act.dp(20f)))
        setOnClickListener { target?.let { send(it) } }
    }
    private val composer = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; background = GlassDrawable(look, act.dp(26f), true, act.dp(1f)) }

    private val watcher: () -> Unit = { if (!act.isDestroyed) { if (talk == null && wasReady != ready) showHome() else pills(); (over.getChildAt(0) as? ModelPicker)?.refresh() } }

    init {
        setBackgroundColor(0xD60B0E15.toInt())
        // Keeps the keyboard away until the box is tapped.
        isFocusableInTouchMode = true
        val bar = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(6), 0, act.dpi(6), 0) }
        bar.addView(iconButton("list", "Chats", 23) { if (split && !crowd) { store.sp.edit().putBoolean("aiPane", !paneOn).apply(); arrange() } else history() })
        bar.addView(title, LinearLayout.LayoutParams(0, act.dpi(44), 1f))
        bar.addView(chart); bar.addView(gear); bar.addView(plus)
        main.addView(bar, LinearLayout.LayoutParams(-1, act.dpi(56)))
        for (v in listOf(welcome, recent, sheets, apps, saved, reading)) homeCol.addView(v, LinearLayout.LayoutParams(-1, -2))
        val middle = FrameLayout(act)
        middle.addView(home, LayoutParams(-1, -1)); middle.addView(chat, LayoutParams(-1, -1))
        middle.addView(jump, LayoutParams(act.dpi(42), act.dpi(42), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = act.dpi(10) })
        main.addView(middle, LinearLayout.LayoutParams(-1, 0, 1f))
        composer.addView(docScroll, LinearLayout.LayoutParams(-1, -2))
        composer.addView(input, LinearLayout.LayoutParams(-1, -2))
        val tools = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(6), 0, act.dpi(8), act.dpi(8)) }
        tools.addView(iconButton("plus", "Add to the question", 24) { addMenu(it) })
        tools.addView(iconButton("mic", "Speak the question", 21) { act.speakPrompt() })
        tools.addView(web)
        val pillBox = FrameLayout(act).apply { addView(pill, LayoutParams(-2, act.dpi(38), Gravity.END or Gravity.CENTER_VERTICAL)) }
        tools.addView(pillBox, LinearLayout.LayoutParams(0, act.dpi(42), 1f).apply { marginStart = act.dpi(4); marginEnd = act.dpi(8) })
        tools.addView(go, LinearLayout.LayoutParams(act.dpi(40), act.dpi(40)))
        tools.addView(toApp, LinearLayout.LayoutParams(-2, act.dpi(40)))
        composer.addView(tools, LinearLayout.LayoutParams(-1, -2))
        main.addView(composer, LinearLayout.LayoutParams(-1, -2))
        shell.addView(pane, LinearLayout.LayoutParams(act.dpi(256), -1))
        shell.addView(main, LinearLayout.LayoutParams(0, -1, 1f))
        addView(shell, LayoutParams(-1, -1)); addView(over, LayoutParams(-1, -1))
        chat.setOnScrollChangeListener { _, _, _, _, _ -> jumpState() }
        listen()
        arrange(); webState()
    }

    /** The screen that was opened last is the one that hears about answers. */
    private fun listen() {
        Talks.onChange = { if (!act.isDestroyed) { pane.refresh(); (over.getChildAt(0) as? HistoryView)?.refresh(); if (talk == null) showRecent(); nameChat() } }
        Runs.onChange = { t, a -> if (t === talk) { cards[a]?.bind(); if (!a.live) { (cards[a]?.parentTurn as? TurnView)?.foot(); sendState() }; jumpState() } }
        Models.watchers.add(watcher)
    }

    fun leave() { Models.watchers.remove(watcher) }

    private fun column() = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private fun scroller(v: View) = ScrollView(act).apply { overScrollMode = OVER_SCROLL_NEVER; isVerticalScrollBarEnabled = false; clipToPadding = false; addView(v) }

    fun iconButton(glyph: String, label: String, size: Int, tint: Int = look.sub, tap: (View) -> Unit) = FrameLayout(act).apply {
        addView(ImageView(act).apply { setImageDrawable(Glyph(glyph, tint)) }, LayoutParams(act.dpi(size), act.dpi(size), Gravity.CENTER))
        contentDescription = label; tooltipText = label
        background = ripple(look.press, null, rect(-1, act.dp(21f)))
        setOnClickListener { tap(this) }
        layoutParams = LinearLayout.LayoutParams(act.dpi(42), act.dpi(42))
    }

    // ---- fitting the screen

    private val paneOn get() = store.sp.getBoolean("aiPane", true)

    fun setSplit(on: Boolean) { split = on; shut(true); arrange(); if (talk != null) showTalk() }

    /** Three answers next to each other need the whole width, so the list of chats opens on top instead. */
    private val crowd get() = (talk?.turns?.lastOrNull()?.answers?.size ?: 0) >= 3

    private fun arrange() {
        val two = split && paneOn && !crowd
        pane.visibility = if (two) VISIBLE else GONE
        if (two) pane.refresh()
        recent.visibility = if (two) GONE else VISIBLE
        room()
    }

    private fun room() {
        shell.setPadding(0, top, 0, 0)
        pane.setPadding(act.dpi(10), 0, 0, low + act.dpi(10))
        val wide = resources.displayMetrics.widthPixels - if (pane.visibility == VISIBLE) act.dpi(256) else 0
        val side = max(act.dpi(14), (wide - act.dpi(660)) / 2)
        home.setPadding(side, 0, side, act.dpi(16))
        chat.setPadding(if (columns(talk?.turns?.lastOrNull()) > 1) act.dpi(14) else side, 0, if (columns(talk?.turns?.lastOrNull()) > 1) act.dpi(14) else side, act.dpi(16))
        (composer.layoutParams as LinearLayout.LayoutParams).setMargins(max(act.dpi(10), side - act.dpi(4)), act.dpi(4), max(act.dpi(10), side - act.dpi(4)), max(low + act.dpi(10), ime + act.dpi(8)))
        over.setPadding(0, top, 0, max(low, ime))
        shell.requestLayout()
    }

    fun setInsets(top: Int, bottom: Int, ime: Int) { this.top = top; low = bottom; this.ime = ime; room() }

    /** How many answers stand next to each other. */
    fun columns(t: Turn?): Int = if (!split || t == null || t.answers.size < 2) 1 else if (t.answers.size == 4) 2 else minOf(t.answers.size, if (pane.visibility == VISIBLE) 2 else 3)

    /** Back closes what lies over the page first. */
    fun back(): Boolean { if (over.visibility != VISIBLE && editing != null) { stopEditing(); return true }; if (over.visibility != VISIBLE) return false; hideKeyboard(); shut(); return true }

    private fun shut(now: Boolean = false) {
        val v = over.getChildAt(0) ?: return
        fun end() { over.removeAllViews(); over.visibility = GONE; over.alpha = 1f }
        hideKeyboard()
        if (now) { over.animate().cancel(); end(); return }
        v.animate().translationY(act.dp(40f)).setDuration(130).start()
        over.animate().alpha(0f).setDuration(130).withEndAction { end() }.start()
    }

    private fun show(v: View, wide: Int) {
        hideKeyboard(); input.clearFocus()
        over.animate().cancel(); over.removeAllViews(); over.alpha = 0f; over.visibility = VISIBLE
        v.background = topRound(0xFF171B23.toInt(), act.dp(28f)); v.isClickable = true
        v.clipToOutline = false
        over.addView(v, LayoutParams(if (split) act.dpi(wide) else -1, -1, Gravity.CENTER_HORIZONTAL).apply { topMargin = act.dpi(if (split) 24 else 10) })
        v.translationY = act.dp(60f)
        v.animate().translationY(0f).setDuration(240).setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)).start()
        over.animate().alpha(1f).setDuration(140).start()
    }

    private fun settings() { hideKeyboard(); act.startActivity(Intent(act, AnswersActivity::class.java)) }

    // ---- choosing who answers

    private fun pick() = show(ModelPicker(act, look, members, null, sheet, { store.aiSheet = it; stopEditing(); pills() }) { members = it }.also { it.done = { shut() }; it.more = { shut(); settings() } }, 600)

    /** Adds one more model's answer to a question. */
    fun another(t: Turn) = show(ModelPicker(act, look, emptyList(), "Who else should answer?") { l ->
        val a = Answer(l.first()); t.answers.add(a); talk?.let { Runs.start(act, store, it, a) }; showTalk(t)
    }.also { it.done = { shut() }; it.more = { shut(); settings() } }, 600)

    private fun pills() {
        pill.removeAllViews()
        val l = members; val page = sheet
        if (!ready) pill.addView(text(act, "Connect", 13.5f, ACCENT, true).apply { setPadding(act.dpi(4), 0, 0, 0) })
        else if (page != null) {
            pill.addView(ImageView(act).apply { setImageDrawable(MarkDrawable(page)) }, LinearLayout.LayoutParams(act.dpi(25), act.dpi(25)))
            pill.addView(text(act, page.app, 13.5f, look.text, true).apply { setPadding(act.dpi(7), 0, act.dpi(6), 0) })
            pill.addView(ImageView(act).apply { setImageDrawable(Glyph("web", look.sub)) }, LinearLayout.LayoutParams(act.dpi(14), act.dpi(14)).apply { marginEnd = act.dpi(5) })
            pill.addView(text(act, "▾", 12f, look.sub))
        } else {
            l.take(4).forEachIndexed { i, p -> p.service?.let { s -> pill.addView(ImageView(act).apply { setImageDrawable(MarkDrawable(s, 0xFF2A2F39.toInt())) }, LinearLayout.LayoutParams(act.dpi(25), act.dpi(25)).apply { if (i > 0) marginStart = -act.dpi(8) }) } }
            pill.addView(text(act, if (l.isEmpty()) (if (Models.busy()) "Loading models…" else "Choose a model") else if (l.size == 1) l[0].name else "${l.size} models", 13.5f, look.text, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(act.dpi(7), 0, act.dpi(5), 0) }, LinearLayout.LayoutParams(-2, -2, 1f))
            pill.addView(text(act, "▾", 12f, look.sub))
        }
        pill.contentDescription = if (page != null) "Opens in a sheet with ${page.app}. Tap to change" else if (l.isEmpty()) "Choose a model" else "Answered by " + l.joinToString(", ") { it.name } + ". Tap to change"
        go.visibility = if (ready) VISIBLE else GONE
        toApp.visibility = if (!ready && target != null) VISIBLE else GONE
        web.visibility = if (ready && page == null) VISIBLE else GONE
        sendState()
    }

    private fun webState() {
        (web.getChildAt(0) as ImageView).setImageDrawable(Glyph("web", if (store.aiWeb) ACCENT else look.sub))
        web.background = ripple(look.press, if (store.aiWeb) rect(withAlpha(ACCENT, 0x2E), act.dp(21f)) else null, rect(-1, act.dp(21f)))
        web.contentDescription = if (store.aiWeb) "Web search is on" else "Web search is off"; web.isSelected = store.aiWeb
    }

    private fun sendState() {
        val busy = talk?.let { Runs.busy(it) } == true
        val any = busy || input.text.isNotBlank() || docs.isNotEmpty()
        sendGlyph.setImageDrawable(if (busy) StopDrawable(ON_ACCENT) else Glyph("up", if (any) ON_ACCENT else look.sub))
        go.background = ripple(0x33000000, rect(if (any) ACCENT else 0x1FFFFFFF, act.dp(20f)))
        go.contentDescription = if (busy) "Stop" else "Send"
        input.hint = sheet?.let { "Ask ${it.app} in a sheet" } ?: if (talk == null) "Ask anything" else if (members.size > 1) "Ask ${members.size} models" else "Ask a follow-up"
    }

    // ---- what goes with a question

    private fun addMenu(v: View) = act.aiMenu(v, listOf(
        MenuEntry("Photos", glyph = "image", tile = true) { act.choosePhotos() },
        MenuEntry("Files", glyph = "folder", tile = true) { act.chooseFiles() },
        MenuEntry("Paste", glyph = "paste", tile = true) { put(Assistants.fill(act, "{clipboard}"), true) },
        MenuEntry("Ask in a sheet", glyph = "web") { act.aiMenu(v, Sites.list.map { s -> MenuEntry(s.app, glyph = "web") { sheet(s) } }, null) },
        MenuEntry("Save as a prompt", glyph = "star") { act.savePrompt(input.text.toString().trim(), null) { showSaved() } },
    ) + store.prompts.take(4).map { p -> MenuEntry(p.title, glyph = "spark") { put(Assistants.fill(act, p.text)) } }, null)

    fun attach(uris: List<Uri>) {
        for (u in uris.take(10 - docs.size)) {
            opening++
            Thread {
                var why: String? = null
                val d = try { Attach.take(act.applicationContext, u) } catch (e: Exception) { why = e.message; null }
                act.runOnUiThread { opening--; if (d != null) docs.add(d) else act.toast(why ?: "Couldn't open that file"); showDocs() }
            }.start()
        }
        showDocs()
    }

    private fun stopEditing() { if (editing == null) return; editing = null; input.setText(""); docs.clear(); showDocs() }

    private fun showDocs() {
        docRow.removeAllViews()
        if (editing != null) docRow.addView(text(act, if (editing === talk?.turns?.lastOrNull()) "Editing  ✕" else "Editing. Replaces what follows  ✕", 13.5f, ACCENT, true).apply {
            gravity = Gravity.CENTER; setPadding(act.dpi(14), 0, act.dpi(14), 0); contentDescription = "Stop editing"
            background = ripple(look.press, rect(withAlpha(ACCENT, 0x24), act.dp(16f))); setOnClickListener { stopEditing() }
        }, LinearLayout.LayoutParams(-2, act.dpi(48)).apply { marginEnd = act.dpi(8) })
        for (d in docs) docRow.addView(docChip(act, look, d) { docs.remove(d); showDocs() }, LinearLayout.LayoutParams(-2, act.dpi(48)).apply { marginEnd = act.dpi(8) })
        if (opening > 0) docRow.addView(text(act, "Opening…", 13f, look.sub).apply { gravity = Gravity.CENTER; setPadding(act.dpi(12), 0, act.dpi(12), 0) }, LinearLayout.LayoutParams(-2, act.dpi(48)))
        docScroll.visibility = if (docs.isEmpty() && opening == 0 && editing == null) GONE else VISIBLE
        sendState()
    }

    /** Puts words in the box: after what is there, or instead of it. */
    fun put(s: String, add: Boolean = false) {
        if (s.isEmpty()) { act.toast("Nothing is copied"); return }
        val now = input.text.toString()
        input.setText(if (add && now.isNotBlank()) now.trimEnd() + "\n" + s else s)
        input.setSelection(input.text.length)
    }

    fun words() = input.text.toString()
    /** Puts dictated text in the box. [exact] is what was said word for word, when that is something else. */
    fun dictated(s: String, exact: String?) {
        input.setText(s); input.setSelection(input.text.length)
        // Once the box has grown to hold it
        if (exact != null) composer.postDelayed({ if (words() == s) act.snack("Tidied up", "Use my exact words", composer, 9000) { if (words() == s) { input.setText(exact); input.setSelection(input.text.length) } } }, 120)
    }

    private fun send(e: AppEntry) {
        hideKeyboard()
        val s = input.text.toString()
        input.setText("")
        Assistants.send(act, e, s)
    }

    // ---- the conversation

    /** Asks the chosen models. [anew] starts another chat, for a question from elsewhere on the phone. */
    fun ask(question: String, anew: Boolean = false) {
        if (anew) fresh()
        val q = question.trim()
        if (q.isEmpty() && docs.isEmpty()) return
        val page = sheet
        if (page != null) {
            if (docs.isNotEmpty()) act.toast("Files can't go along. Add them on ${page.app}'s page")
            if (q.isEmpty()) return
            hideKeyboard(); input.clearFocus()
            store.addRecentPrompt(q); Sites.open(act, page, q); input.setText("")
            return
        }
        if (opening > 0) { act.toast("Still opening your file"); return }
        val who = members
        if (who.isEmpty()) { put(q); if (Models.busy()) act.toast("Still loading the models") else pick(); return }
        hideKeyboard(); input.clearFocus()
        val t = talk ?: Talks.create().also { it.members = who; it.title = (q.lineSequence().firstOrNull { l -> l.isNotBlank() } ?: docs.first().name).trim().take(70); talk = it }
        t.members = who
        // A branch is named after the first thing that is asked in it.
        if (t.branch && t.turns.size == t.kept && editing == null && q.isNotEmpty() && t.title == rootTitle(t)) t.title = q.lineSequence().first().trim().take(70)
        val at = editing?.let { t.turns.indexOf(it) } ?: -1
        if (at >= 0) {
            Runs.stop(t); t.threads.clear()
            if (at == 0 && q.isNotEmpty() && t.title == t.turns[0].text.trim().lineSequence().first().take(70)) t.title = q.lineSequence().first().trim().take(70)
            while (t.turns.size > at) t.turns.removeAt(at)
        }
        editing = null
        post(t, Turn(q, docs.toList()), who)
        input.setText(""); docs.clear(); showDocs()
    }

    private fun post(t: Talk, turn: Turn, who: List<Pick>) {
        turn.answers.addAll(who.map { Answer(it) })
        t.turns.add(turn); t.used = System.currentTimeMillis()
        for (a in turn.answers) Runs.start(act, store, t, a)
        Talks.save(act, store, t)
        showTalk(turn)
        performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    fun again(a: Answer) { talk?.let { Runs.start(act, store, it, a, true); cards[a]?.bind(); (cards[a]?.parentTurn as? TurnView)?.foot(); sendState() } }

    /** One of several answers is the one to go on from. */
    fun goOn(t: Turn, a: Answer) {
        t.answers.forEach { it.picked = it === a }
        members = listOf(a.by)
        showTalk(t, false)
        act.toast("${a.by.name} carries on")
    }

    /** Goes on from [a] in a chat of its own. It is kept once something is asked in it. */
    fun branch(a: Answer) {
        val was = talk ?: return
        val t = was.branch(Talks.create().id, a) ?: return
        t.title = rootTitle(t, was.title)
        roots[t.id] = was.title
        stopEditing(); talk = t
        showTalk()
        performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        act.snack("This is a new branch", "Go back") { if (talk === t) { talk = was; showTalk() } }
        input.requestFocus()
    }
    private val roots = HashMap<String, String>()
    /** What a branch is called until something is asked in it. */
    private fun rootTitle(t: Talk, from: String = roots[t.id] ?: "") = "Branch of $from".take(70)

    /** The chat a branch came from, or the branches that go on from an answer. */
    fun root(t: Talk) = if (t.root in Talks.kept()) open(t.root, t.rootTurn) else act.toast("The chat this came from wasn't kept")
    fun branches(a: Answer, v: View) {
        val l = talk?.let { Talks.branches(it, a) } ?: return
        if (l.size == 1) open(l[0].id) else act.aiMenu(v, l.take(8).map { h -> MenuEntry(h.title, glyph = "branch") { open(h.id) } }, MenuHead("Branches from here"))
    }

    /** What an answer took, in one line. */
    fun bill(a: Answer) = act.snack(listOfNotNull(if (a.read + a.wrote > 0) "${Usage.count(a.read)} read, ${Usage.count(a.wrote)} written" else null, if (a.searched > 0) "${a.searched} search${if (a.searched == 1) "" else "es"}" else null, UsageActivity.bill(a.plan, a.cost)).joinToString(" · "), "All usage") {
        act.startActivity(Intent(act, UsageActivity::class.java))
    }

    /** Has one model make a single answer out of all of them. */
    fun merge(t: Turn) {
        val by = t.answers.firstOrNull { it.picked }?.by ?: t.answers.firstOrNull { it.text.isNotBlank() && it.by.service?.wire != Wire.AGENT && it.by.service?.wire != Wire.CURSOR }?.by ?: t.answers.first().by
        talk?.let { post(it, Turn("Combine the answers", emptyList(), Talk.merge(t)), listOf(by)) }
    }

    fun keep(t: Turn, a: Answer) = act.keepAnswer(if (t.sent != null) talk?.title ?: t.text else t.text.ifBlank { talk?.title ?: "Answer" }, a.text)

    fun questionMenu(t: Turn, v: View) = act.aiMenu(v, listOf(
        MenuEntry("Copy", glyph = "paste", tile = true) { act.copy(t.text) },
        MenuEntry("Edit", glyph = "note", tile = true) {
            val c = talk ?: return@MenuEntry
            Runs.stop(c)
            editing = t
            input.setText(t.text); input.setSelection(input.text.length); docs.clear(); docs.addAll(t.docs); showDocs()
            input.requestFocus()
        },
        MenuEntry("Save", glyph = "star", tile = true) { act.savePrompt(t.text, null) { showSaved() } },
    ), null)

    fun fresh() {
        // A chat that isn't saved ends here.
        talk?.let { if (!store.aiKeep) Runs.stop(it) }
        stopEditing(); talk = null; shut(); showHome()
    }

    private fun open(id: String, at: Int = -1) = Talks.get(act, id) { t ->
        if (t == null) { act.toast("That chat can't be opened"); return@get }
        stopEditing(); talk = t; shut(); showTalk(t.turns.getOrNull(at))
    }

    private fun chatMenu(id: String, v: View) = Talks.get(act, id) { t ->
        if (t == null) return@get
        act.aiMenu(v, listOfNotNull(
            if (t.root in Talks.kept()) MenuEntry("Open the chat this came from", glyph = "branch") { root(t) } else null,
            MenuEntry(if (t.pinned) "Unpin" else "Pin", glyph = "star", tile = true, on = t.pinned) { t.pinned = !t.pinned; Talks.save(act, store, t) },
            MenuEntry("Rename", glyph = "note", tile = true) { rename(t) },
            MenuEntry("Share", glyph = "share", tile = true) { share(t.script()) },
            MenuEntry("Delete", glyph = "delete", tile = true, danger = true) {
                val back = Talks.delete(act, id); val here = t === talk
                if (here) { stopEditing(); talk = null; showHome() }
                act.snack("Chat deleted", "Undo") { back(); if (here) { talk = t; showTalk() } }
            }
        ), MenuHead(t.title, "${t.turns.size} question${if (t.turns.size == 1) "" else "s"}" + t.cost().let { if (it > 0) "  ·  ${Usage.money(it)}" else "" }))
    }

    private fun rename(t: Talk) {
        val f = EditText(act).apply { setSingleLine(true); setText(t.title); setSelection(text.length); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        val box = LinearLayout(act).apply { setPadding(dpi(24), dpi(8), dpi(24), 0); addView(f, LinearLayout.LayoutParams(-1, -2)) }
        MaterialAlertDialogBuilder(act).setTitle("Rename chat").setView(box).setPositiveButton("Save") { _, _ -> f.text.toString().trim().takeIf { it.isNotEmpty() }?.let { t.title = it.take(70); Talks.save(act, store, t); nameChat() } }.setNegativeButton("Cancel", null).show()
    }

    fun share(s: String) = act.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, s), null))

    private fun history() { show(HistoryView(act, look, { open(it) }, { h, v -> chatMenu(h.id, v) }) { fresh() }.apply { setPadding(act.dpi(14), act.dpi(16), act.dpi(14), 0) }, 560); (over.getChildAt(0) as HistoryView).refresh() }

    private fun nameChat() { val t = talk; title.text = t?.title ?: "Ask AI"; title.isClickable = t != null; title.compoundDrawablePadding = act.dpi(8); title.setCompoundDrawablesRelative(if (t?.branch == true) Glyph("branch", ACCENT).apply { setBounds(0, 0, act.dpi(18), act.dpi(18)) } else null, null, null, null); title.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (t == null) 21f else 17f); gear.visibility = if (t == null) VISIBLE else GONE; chart.visibility = gear.visibility; plus.visibility = if (t == null) GONE else VISIBLE }

    /** Draws the chat again. With [at] that question goes to the top of the page, and the answer is written under it. */
    private fun showTalk(at: Turn? = null, move: Boolean = true) {
        val t = talk ?: return
        arrange(); nameChat(); pills()
        home.visibility = GONE; chat.visibility = VISIBLE
        val y = chat.scrollY
        chatCol.removeAllViews(); cards.clear()
        for (q in t.turns) chatCol.addView(TurnView(act, this, look, t, q, columns(q), q === t.turns.last(), cards), LinearLayout.LayoutParams(-1, -2))
        val last = chatCol.getChildAt(chatCol.childCount - 1)
        chat.post {
            // Room under the last question, so that it can stand at the top.
            last?.minimumHeight = chat.height - chat.paddingBottom
            chat.post {
                val v = if (at != null) chatCol.getChildAt(t.turns.indexOf(at)) else last
                if (!move) chat.scrollTo(0, y) else if (v != null) { if (at != null) chat.smoothScrollTo(0, v.top) else chat.scrollTo(0, v.top) }
                jumpState()
            }
        }
        sendState()
    }

    private fun jumpState() {
        val last = chatCol.getChildAt(chatCol.childCount - 1) as? TurnView
        val end = if (last == null) 0 else last.top + last.bottomOfWords()
        jump.visibility = if (chat.visibility == VISIBLE && end - (chat.scrollY + chat.height) > act.dpi(40)) VISIBLE else GONE
    }

    // ---- before a chat

    private fun showHome() {
        arrange(); nameChat(); pills()
        chat.visibility = GONE; jump.visibility = GONE; home.visibility = VISIBLE; home.scrollTo(0, 0)
        cards.clear(); chatCol.removeAllViews()
        showWelcome(); showRecent(); showSheets(); showApps(); showSaved(); showReading()
    }

    /** Brings the page up to date. Called as it starts to slide in. */
    fun refresh() {
        listen()
        Talks.load(act)
        Models.refresh(act, store, 6 * 3_600_000L)
        webState()
        if (talk == null) showHome() else { pills(); showTalk(null, false) }
        if (store.aiReading && !loading && System.currentTimeMillis() - store.sp.getLong("feedTs", 0) > 3_600_000L) {
            loading = true
            Thread {
                val got = Assistants.stories()
                act.runOnUiThread { loading = false; if (got.isNotEmpty()) store.stories = got; if (!act.isDestroyed && talk == null) showReading() }
            }.start()
        }
    }

    private fun showWelcome() {
        welcome.removeAllViews(); wasReady = ready
        if (ready) return
        welcome.addView(LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL; setPadding(act.dpi(18), act.dpi(18), act.dpi(18), act.dpi(16))
            background = ripple(look.press, GlassDrawable(look, act.dp(24f), true, act.dp(1f)), rect(-1, act.dp(24f)))
            val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
            Service.entries.filter { it != Service.OWN }.forEachIndexed { i, s -> row.addView(ImageView(act).apply { setImageDrawable(MarkDrawable(s, 0xFF232833.toInt())) }, LinearLayout.LayoutParams(act.dpi(32), act.dpi(32)).apply { if (i > 0) marginStart = -act.dpi(5) }) }
            addView(row)
            addView(text(act, "All your AI models in one place", 18f, look.text, true).apply { setPadding(0, act.dpi(14), 0, act.dpi(6)) })
            addView(text(act, "Sign in with your ChatGPT plan or Microsoft 365 Copilot, or add your own key for Claude, OpenAI, Gemini, Grok, Meta, Perplexity, OpenRouter, Cursor or TypingMind. Ask one model, or several at once, and read the answers right here.", 14f, look.sub).apply { setLineSpacing(0f, 1.18f) })
            addView(text(act, "Connect a service", 14.5f, ACCENT, true).apply { setPadding(0, act.dpi(14), 0, 0) })
            setOnClickListener { settings() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = act.dpi(6) })
    }

    private fun showRecent() {
        recent.removeAllViews()
        val l = Talks.heads
        if (l.isNotEmpty()) {
            recent.addView(head("Recent chats", if (l.size > 3) "See all" else null) { history() })
            for (h in l.take(3)) recent.addView(line(h.title, h.who + "  ·  " + ago(h.used), 1, { open(h.id) }) { v -> chatMenu(h.id, v) })
        } else if (!ready) {
            val r = store.recentPrompts
            if (r.isEmpty()) return
            recent.addView(head("Recent", "Clear") { store.clearRecentPrompts(); showRecent() })
            for (s in r) recent.addView(line(s.replace('\n', ' '), "Tap to use again", 1, { put(s) }))
        }
    }

    private fun head(s: String, action: String? = null, tap: () -> Unit = {}) = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(act.dpi(8), act.dpi(18), 0, act.dpi(6))
        addView(text(act, s, 13f, withAlpha(look.text, 0xA8), true), LinearLayout.LayoutParams(0, -2, 1f))
        if (action != null) addView(text(act, action, 13f, ACCENT, true).apply {
            setPadding(act.dpi(12), act.dpi(8), act.dpi(12), act.dpi(8)); background = ripple(look.press, null, rect(-1, act.dp(16f))); setOnClickListener { tap() }
        })
    }

    /** The services' own pages, for plans that can't be used from another app. */
    private fun showSheets() {
        sheets.removeAllViews()
        sheets.addView(head("Use a plan you already pay for"))
        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setPadding(act.dpi(8), 0, act.dpi(8), 0) }
        for (s in Sites.list) row.addView(LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(6), 0, act.dpi(16), 0)
            background = ripple(look.press, rect(0x1AFFFFFF, act.dp(22f)), rect(-1, act.dp(22f)))
            addView(ImageView(act).apply { setImageDrawable(MarkDrawable(s)) }, LinearLayout.LayoutParams(act.dpi(30), act.dpi(30)).apply { marginEnd = act.dpi(9) })
            addView(text(act, s.app, 14.5f, look.text, true))
            contentDescription = "Open ${s.app} in a sheet"
            setOnClickListener { sheet(s) }
        }, LinearLayout.LayoutParams(-2, act.dpi(44)).apply { marginEnd = act.dpi(8) })
        sheets.addView(HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; addView(row) })
    }

    /** Opens the service's page with what is in the box, which stays there until it is sent here or cleared. */
    private fun sheet(s: Service) { hideKeyboard(); Sites.open(act, s, input.text.toString()) }

    fun showApps() {
        apps.removeAllViews()
        val list = Assistants.all(act, store, act.shelfModel)
        target = list.firstOrNull()
        toApp.text = "Send to ${target?.label}"
        pills()
        apps.addView(head(if (list.isEmpty()) "No AI apps found. Move one to the AI shelf in the app drawer" else if (ready) "Send it to an app instead" else "Tap an app to send it there. Hold to make it the first choice"))
        val style = DrawerStyle(act, store, act.pal)
        for (part in list.take(if (ready) 4 else 12).chunked(4)) {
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
    }

    private companion object { var now: Talk? = null }

    private fun showReading() {
        reading.removeAllViews()
        if (!store.aiReading) return
        val list = store.stories
        reading.addView(head(if (list.isEmpty()) (if (loading) "Loading AI news…" else "AI news isn't available right now") else "AI papers and news"))
        for (s in list) reading.addView(line(s.title, s.sub, 2, { act.openUrl(s.url) }))
    }
}
