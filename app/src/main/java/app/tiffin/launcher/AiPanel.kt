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
    private val title = text(act, "", 17f, look.text, true).apply {
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(6), 0, act.dpi(6), 0); isAccessibilityHeading = true
        background = ripple(look.press, null, rect(-1, act.dp(16f)))
        setOnClickListener { talk?.let { t -> chatMenu(t.id, this) } }
    }
    private val plus = iconButton("plus", "New chat", 22) { fresh() }.apply { background = disc() }

    private val hero = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; clipChildren = false
        addView(ImageView(act).apply { setImageDrawable(Prism()) }, LinearLayout.LayoutParams(act.dpi(80), act.dpi(80)))
        addView(text(act, "Ask AI", 37f, look.text, true).apply { gravity = Gravity.CENTER; letterSpacing = -0.03f; isAccessibilityHeading = true; setPadding(0, act.dpi(12), 0, 0) })
    }
    /** Under the box: the prompts that were pinned, or the way to someone who can answer. */
    private val extras = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(act.dpi(8), 0, act.dpi(8), 0) }
    private val chatCol = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val chat = scroller(chatCol).apply { visibility = GONE }
    private val cards = HashMap<Answer, AnswerCard>()
    private val jump = iconButton("down", "To the end", 20) { chat.smoothScrollTo(0, chatCol.height) }.apply { background = ripple(look.press, inside(android.graphics.drawable.LayerDrawable(arrayOf(rect(look.opaque, act.dp(21f)), GlassDrawable(look, act.dp(21f), true, act.dp(1f)))), act.dpi(3))); visibility = GONE; elevation = act.dp(4f) }
    private val over = FrameLayout(act).apply { visibility = GONE; isClickable = true; setBackgroundColor(0x99000000.toInt()); setOnClickListener { shut() } }

    private val docRow = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setPadding(act.dpi(10), act.dpi(10), act.dpi(2), 0) }
    private val docScroll = HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; visibility = GONE; addView(docRow) }
    private val input = EditText(act).apply {
        background = null
        hint = "Ask anything…"
        setTextColor(look.text); setHintTextColor(look.muted)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        gravity = Gravity.TOP or Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        minLines = 1; maxLines = 7
        setPadding(act.dpi(20), act.dpi(18), act.dpi(20), act.dpi(10))
        // A long prompt scrolls inside its own box first.
        setOnTouchListener { v, _ -> if (v.canScrollVertically(1) || v.canScrollVertically(-1)) v.parent.requestDisallowInterceptTouchEvent(true); false }
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = sendState()
        })
    }
    /** Says that the web is searched, for as long as it is. */
    private val web = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(8), 0, act.dpi(9), 0)
        background = slim(withAlpha(ACCENT, 0x2B), 8)
        addView(ImageView(act).apply { setImageDrawable(Glyph("web", ACCENT)) }, LinearLayout.LayoutParams(act.dpi(16), act.dpi(16)))
        addView(text(act, "Web", 13f, ACCENT, true).apply { setPadding(act.dpi(5), 0, 0, 0) })
        contentDescription = "Web search is on. Tap to turn it off"
        setOnClickListener { setWeb(false) }
    }
    private val pill = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(8), 0, act.dpi(8), 0)
        background = slim(0, 5)
        setOnClickListener { if (ready) pick() else chooseApp(this) }
    }
    private val sendGlyph = ImageView(act)
    private val go = FrameLayout(act).apply {
        addView(sendGlyph, LayoutParams(act.dpi(22), act.dpi(22), Gravity.CENTER))
        setOnClickListener { val t = talk; if (t != null && Runs.busy(t)) Runs.stop(t) else ask(input.text.toString()) }
    }
    /** Without a key the prompt goes to an app. */
    private val toApp = text(act, "", 14.5f, ON_ACCENT, true).apply {
        gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(act.dpi(14), 0, act.dpi(14), 0); maxWidth = act.dpi(190)
        background = slim(ACCENT, 5)
        setOnClickListener { val page = sheet; if (page != null) { if (input.text.isBlank()) sheet(page) else ask(input.text.toString()) } else target?.let { send(it) } }
    }
    private val composer = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; background = GlassDrawable(look, act.dp(28f), true, act.dp(1f)); elevation = act.dp(10f); outlineSpotShadowColor = 0x99000000.toInt()
        outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, act.dp(28f)); o.alpha = 0.5f } } }
    private val dusk = Dusk()
    private val stage: AiStage

    private val watcher: () -> Unit = { if (!act.isDestroyed) { if (talk == null && wasReady != ready) showHome() else pills(); (over.getChildAt(0) as? ModelPicker)?.refresh() } }

    init {
        background = dusk
        // Keeps the keyboard away until the box is tapped.
        isFocusableInTouchMode = true
        val bar = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(10), 0, act.dpi(10), 0) }
        bar.addView(iconButton("history", "Chats", 22) { if (split && !crowd) { store.sp.edit().putBoolean("aiPane", !paneOn).apply(); arrange() } else history() }.apply { background = disc() })
        bar.addView(title, LinearLayout.LayoutParams(0, act.dpi(48), 1f).apply { marginStart = act.dpi(4); marginEnd = act.dpi(4) })
        bar.addView(plus)
        bar.addView(iconButton("more", "More", 22) { moreMenu(it) }.apply { background = disc() }, LinearLayout.LayoutParams(act.dpi(48), act.dpi(48)).apply { marginStart = act.dpi(2) })
        main.addView(bar, LinearLayout.LayoutParams(-1, act.dpi(60)))
        stage = AiStage(act, hero, chat, composer, extras, jump)
        main.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))
        composer.addView(docScroll, LinearLayout.LayoutParams(-1, -2))
        composer.addView(input, LinearLayout.LayoutParams(-1, -2))
        // Attach, who answers, speak, send.
        val tools = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(8), 0, act.dpi(8), act.dpi(7)) }
        tools.addView(iconButton("plus", "Add to the question", 22) { addMenu(it) }.apply { background = disc() })
        tools.addView(LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(pill, LinearLayout.LayoutParams(-2, act.dpi(48), 1f).apply { width = 0; weight = 0f })
            addView(web, LinearLayout.LayoutParams(-2, act.dpi(48)).apply { marginStart = act.dpi(2) })
        }.let { row -> Hug(act, row, pill) }, LinearLayout.LayoutParams(0, act.dpi(48), 1f))
        tools.addView(iconButton("mic", "Speak the question", 21) { act.speakPrompt() }.apply { background = disc() })
        tools.addView(go, LinearLayout.LayoutParams(act.dpi(48), act.dpi(48)).apply { marginStart = act.dpi(2) })
        tools.addView(toApp, LinearLayout.LayoutParams(-2, act.dpi(48)).apply { marginStart = act.dpi(4) })
        composer.addView(tools, LinearLayout.LayoutParams(-1, -2))
        shell.addView(pane, LinearLayout.LayoutParams(act.dpi(256), -1))
        shell.addView(main, LinearLayout.LayoutParams(0, -1, 1f))
        addView(shell, LayoutParams(-1, -1)); addView(over, LayoutParams(-1, -1))
        chat.setOnScrollChangeListener { _, _, _, _, _ -> jumpState() }
        listen()
        arrange(); nameChat(); webState()
    }

    private fun disc() = ripple(look.press, inside(GlassDrawable(look, act.dp(21f), false, act.dp(1f)), act.dpi(3)), inside(rect(-1, act.dp(21f)), act.dpi(3)))
    /** A pill that is lower than the part that can be tapped. */
    private fun slim(color: Int, gap: Int) = act.slim(look, color, gap)

    /** The screen that was opened last is the one that hears about answers. */
    private fun listen() {
        Talks.onChange = { if (!act.isDestroyed) { pane.refresh(); (over.getChildAt(0) as? HistoryView)?.refresh(); nameChat() } }
        Runs.onChange = { t, a -> if (t === talk) { cards[a]?.bind(); if (!a.live) { (cards[a]?.parentTurn as? TurnView)?.foot(); sendState() }; jumpState() } }
        Models.watchers.add(watcher)
    }

    fun leave() { Models.watchers.remove(watcher) }

    private fun column() = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private fun scroller(v: View) = ScrollView(act).apply { overScrollMode = OVER_SCROLL_NEVER; isVerticalScrollBarEnabled = false; clipToPadding = false; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(act.dpi(20)); addView(v) }

    fun iconButton(glyph: String, label: String, size: Int, tint: Int = look.sub, tap: (View) -> Unit) = FrameLayout(act).apply {
        addView(ImageView(act).apply { setImageDrawable(Glyph(glyph, tint)) }, LayoutParams(act.dpi(size), act.dpi(size), Gravity.CENTER))
        contentDescription = label; tooltipText = label
        background = ripple(look.press, null, inside(rect(-1, act.dp(21f)), act.dpi(3)))
        setOnClickListener { tap(this) }
        layoutParams = LinearLayout.LayoutParams(act.dpi(48), act.dpi(48))
    }

    // ---- fitting the screen

    private val paneOn get() = store.sp.getBoolean("aiPane", true)

    fun setSplit(on: Boolean) { split = on; shut(true); arrange(); if (talk != null) showTalk() }

    /** Answers next to each other need the whole width, so the list of chats opens on top instead. */
    private val crowd get() = (talk?.turns?.lastOrNull()?.answers?.size ?: 0) >= 2

    private fun arrange() {
        val two = split && paneOn && !crowd
        pane.visibility = if (two) VISIBLE else GONE
        if (two) pane.refresh()
        room()
    }

    private fun room() {
        shell.setPadding(0, top, 0, 0)
        pane.setPadding(act.dpi(10), 0, 0, low + act.dpi(10))
        val several = columns(talk?.turns?.lastOrNull()) > 1
        val side = if (several) act.dpi(14) else max(act.dpi(16), (across() - act.dpi(660)) / 2)
        chat.setPadding(side, 0, side, act.dpi(16))
        stage.insets(low, ime)
        over.setPadding(0, top, 0, if (ime > low) ime else 0); footing()
        shell.requestLayout()
    }

    private fun across() = resources.displayMetrics.widthPixels - if (pane.visibility == VISIBLE) act.dpi(256) else 0

    fun setInsets(top: Int, bottom: Int, ime: Int) { this.top = top; low = bottom; this.ime = ime; room() }

    /** How many answers stand next to each other. */
    fun columns(t: Turn?): Int = if (!split || t == null || t.answers.size < 2) 1 else minOf(if (t.answers.size == 4) 2 else t.answers.size, (across() - act.dpi(28)) / act.dpi(320)).coerceAtLeast(1)

    /** Back closes what lies over the page first, then the keyboard. What was typed stays. */
    fun back(): Boolean { if (over.visibility != VISIBLE && ime > low) { hideKeyboard(); return true }; if (over.visibility != VISIBLE && editing != null) { stopEditing(); return true }; if (over.visibility != VISIBLE) return false; hideKeyboard(); shut(); return true }

    private fun shut(now: Boolean = false) {
        val v = over.getChildAt(0) ?: return
        fun end() { over.removeAllViews(); over.visibility = GONE; over.alpha = 1f }
        hideKeyboard()
        if (now) { over.animate().cancel(); end(); return }
        v.animate().translationY(act.dp(24f)).setDuration(130).start()
        over.animate().alpha(0f).setDuration(130).withEndAction { end() }.start()
    }

    /** What lies over the page reaches down to the edge, with its last line above the bar of the phone. */
    private var sole = 0
    private fun footing() { over.getChildAt(0)?.let { it.setPadding(it.paddingLeft, it.paddingTop, it.paddingRight, sole + if (ime > low) 0 else low) } }

    private fun show(v: View, wide: Int) {
        hideKeyboard(); input.clearFocus()
        over.animate().cancel(); over.removeAllViews(); over.alpha = 0f; over.visibility = VISIBLE
        v.background = topRound(look.opaque, act.dp(28f)); v.isClickable = true
        v.clipToOutline = false
        sole = v.paddingBottom
        over.addView(v, LayoutParams(if (split) act.dpi(wide) else -1, -1, Gravity.CENTER_HORIZONTAL).apply { topMargin = act.dpi(if (split) 24 else 10) })
        footing()
        v.translationY = if (Feel.calm) 0f else act.dp(24f)
        v.animate().translationY(0f).setDuration(Feel.PANEL).setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)).start()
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
        if (!ready) pill.addView(text(act, "Choose an app", 14f, ACCENT, true).apply { setPadding(act.dpi(4), 0, act.dpi(4), 0); maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        else if (page != null) {
            pill.addView(ImageView(act).apply { setImageDrawable(MarkDrawable(page)) }, LinearLayout.LayoutParams(act.dpi(25), act.dpi(25)))
            pill.addView(ImageView(act).apply { setImageDrawable(Glyph("open", look.sub)) }, LinearLayout.LayoutParams(act.dpi(14), act.dpi(14)).apply { marginStart = act.dpi(5) })
        } else {
            // Two marks at most, so that how many there are can still be read.
            l.distinctBy { it.service }.take(2).forEachIndexed { i, p -> p.service?.let { s -> pill.addView(ImageView(act).apply { setImageDrawable(MarkDrawable(s, look.opaque)) }, LinearLayout.LayoutParams(act.dpi(23), act.dpi(23)).apply { if (i > 0) marginStart = -act.dpi(9) }) } }
            pill.addView(text(act, if (l.isEmpty()) (if (Models.busy()) "Loading models…" else "Choose a model") else if (l.size == 1) l[0].name else "${l.size} models", 14f, look.text, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(act.dpi(6), 0, act.dpi(3), 0) }, LinearLayout.LayoutParams(-2, -2, 1f))
            pill.addView(ImageView(act).apply { setImageDrawable(Glyph("open", look.sub)) }, LinearLayout.LayoutParams(act.dpi(14), act.dpi(14)))
        }
        pill.contentDescription = if (page != null) "Opens in a sheet with ${page.app}. Tap to change" else if (l.isEmpty()) "Choose a model" else "Answered by " + l.joinToString(", ") { it.name } + ". Tap to change"
        toApp.text = if (page != null) "Open ${page.app} in sheet" else "Open in ${target?.label}"
        // The app is on the button itself, and another one is a tap away under the box.
        pill.visibility = if (!ready && target != null) GONE else VISIBLE
        webState()
        sendState()
    }

    private fun webState() { web.visibility = if (ready && sheet == null && store.aiWeb) VISIBLE else GONE }

    private fun setWeb(on: Boolean) {
        store.aiWeb = on; webState()
        if (on) act.toast("Models search the web when it helps, which can cost extra") else act.snack("Web search is off", "Turn on", composer) { setWeb(true) }
    }

    private fun sendState() {
        val busy = talk?.let { Runs.busy(it) } == true
        // An answer that is being written can always be stopped.
        val elsewhere = !busy && (sheet != null || !ready && target != null)
        go.visibility = if (elsewhere) GONE else VISIBLE; toApp.visibility = if (elsewhere) VISIBLE else GONE
        val any = busy || input.text.isNotBlank() || docs.isNotEmpty()
        sendGlyph.setImageDrawable(if (busy) StopDrawable(ON_ACCENT) else Glyph("up", if (any) ON_ACCENT else withAlpha(look.muted, 0x90)))
        go.background = ripple(0x33000000, inside(rect(if (any) ACCENT else look.plate, act.dp(21f)), act.dpi(3)))
        go.contentDescription = if (busy) "Stop" else "Send"
        go.isEnabled = any; toApp.isEnabled = input.text.isNotBlank() || sheet != null || !ready; toApp.alpha = if (toApp.isEnabled) 1f else 0.5f
        input.hint = if (sheet == null && members.size > 1 && ready) "Ask ${members.size} models…" else if (talk == null) "Ask anything…" else "Ask a follow-up…"
    }

    // ---- what goes with a question

    private fun addMenu(v: View) {
        val page = sheet
        val files = if (page != null) listOf(MenuEntry("Photos and files", glyph = "image", sub = "They can't go along. Add them on ${page.app}'s own page") { })
            else if (!ready) listOf(MenuEntry("Photos and files", glyph = "image", sub = "Add them in the app itself, or connect a service") { })
            else listOf(MenuEntry("Photos", glyph = "image", away = true) { act.choosePhotos() }, MenuEntry("Files", glyph = "folder", away = true) { act.chooseFiles() })
        act.aiMenu(v, files + listOfNotNull(
            MenuEntry("Paste", glyph = "paste") { put(Assistants.fill(act, "{clipboard}"), true) },
            MenuEntry("Saved prompts", glyph = "bookmark", away = true) { prompts() },
            if (input.text.isNotBlank()) MenuEntry("Save this as a prompt", glyph = "plus") { act.savePrompt(input.text.toString().trim(), null) { showExtras() } } else null,
            if (ready && page == null) MenuEntry.LINE else null,
            if (ready && page == null) MenuEntry("Web search", glyph = "web", sub = "Looks things up when it helps. This can cost extra", on = store.aiWeb) { setWeb(!store.aiWeb) } else null), null)
    }

    /** Everything about Ask AI that isn't needed to ask something. */
    private fun moreMenu(v: View) {
        hideKeyboard()
        val t = talk
        val all = Assistants.all(act, store, act.shelfModel)
        act.aiMenu(v, listOfNotNull(
            if (t != null) MenuEntry("This chat", glyph = "chat", into = chatEntries(t)) else null, if (t != null) MenuEntry.LINE else null,
            MenuEntry("Saved prompts", glyph = "bookmark", away = true) { prompts() },
            if (Talks.heads.isEmpty() && store.recentPrompts.isNotEmpty()) MenuEntry("Recent questions", glyph = "history", into = store.recentPrompts.map { s -> MenuEntry(s.replace('\n', ' ')) { put(s) } } + MenuEntry.LINE + MenuEntry("Clear", glyph = "delete") { store.clearRecentPrompts() }) else null,
            if (store.aiReading) MenuEntry("AI papers and news", glyph = "news", away = true) { reading() } else null,
            MenuEntry("Usage and cost", glyph = "chart", away = true) { act.startActivity(Intent(act, UsageActivity::class.java)) },
            MenuEntry.LINE,
            MenuEntry("Open a service in a sheet", glyph = "web", sub = "Uses a plan you already pay for", into = Sites.list.map { s -> MenuEntry(s.app, MarkDrawable(s), away = true) { sheet(s) } }),
            if (all.isNotEmpty()) MenuEntry("Send to an app", glyph = "share", sub = "With what is in the box", into = all.take(12).map { e -> MenuEntry(e.label, IconCache.forApp(act, e, act.pal, store.themed), away = true) { send(e) } }) else null,
            MenuEntry.LINE,
            MenuEntry("Ask AI settings", glyph = "tune", away = true) { settings() }), null)
    }

    /** The app that gets the question while no service is connected. */
    private fun chooseApp(v: View) {
        val all = Assistants.all(act, store, act.shelfModel)
        if (all.isEmpty()) { act.toast("No AI apps found. Move one to the AI shelf in the app drawer"); return }
        act.aiMenu(v, all.take(14).map { e -> MenuEntry(e.label, IconCache.forApp(act, e, act.pal, store.themed), on = e.key == target?.key) { store.aiApp = e.key; showExtras() } }, MenuHead("Choose an app", "It opens with your question"))
    }

    // ---- lists that open over the page

    private class Listing(val act: HomeActivity, val look: Look, title: String, action: String?, tap: () -> Unit) : LinearLayout(act) {
        val col = LinearLayout(act).apply { orientation = VERTICAL; setPadding(0, act.dpi(2), 0, act.dpi(20)) }
        init {
            orientation = VERTICAL; setPadding(act.dpi(14), act.dpi(12), act.dpi(14), 0)
            addView(LinearLayout(act).apply {
                orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(text(act, title, 21f, look.text, true).apply { setPadding(act.dpi(8), 0, 0, 0); isAccessibilityHeading = true }, LayoutParams(0, -2, 1f))
                if (action != null) addView(text(act, action, 14.5f, ACCENT, true).apply { gravity = Gravity.CENTER; setPadding(act.dpi(14), 0, act.dpi(14), 0); background = ripple(look.press, null, rect(-1, act.dp(24f))); setOnClickListener { tap() } }, LayoutParams(-2, act.dpi(48)))
            }, LayoutParams(-1, act.dpi(56)))
            addView(ScrollView(act).apply { overScrollMode = OVER_SCROLL_NEVER; isVerticalScrollBarEnabled = false; addView(col) }, LayoutParams(-1, 0, 1f))
        }
    }

    private fun prompts() {
        lateinit var l: Listing
        fun fill() {
            l.col.removeAllViews(); showExtras()
            if (store.prompts.isEmpty()) l.col.addView(text(act, "Save a prompt you use often, and it waits here.", 14.5f, look.sub).apply { setPadding(act.dpi(8), act.dpi(10), act.dpi(8), 0) })
            else l.col.addView(text(act, "Tap one to put it in the box. Hold it to edit, or to pin it under the box.", 13.5f, look.muted).apply { setPadding(act.dpi(8), 0, act.dpi(8), act.dpi(12)) })
            for (p in store.prompts) l.col.addView(line(p.title + if (p.pinned) "  ·  Pinned" else "", p.text.replace('\n', ' '), 1, { shut(); put(Assistants.fill(act, p.text)); type() }) { v -> act.promptMenu(p, v) { fill() } })
        }
        l = Listing(act, look, "Saved prompts", "New") { act.savePrompt("", null) { fill() } }
        fill(); show(l, 560)
    }

    /** The list is only fetched when it is opened. */
    private fun reading() {
        val l = Listing(act, look, "AI papers and news", null) {}
        fun fill() {
            l.col.removeAllViews()
            val list = store.stories
            if (list.isEmpty()) l.col.addView(text(act, if (loading) "Loading…" else "The news isn't available right now.", 14.5f, look.sub).apply { setPadding(act.dpi(8), act.dpi(10), act.dpi(8), 0) })
            for (s in list) l.col.addView(line(s.title, s.sub, 2, { act.openUrl(s.url) }))
        }
        if (!loading && System.currentTimeMillis() - store.sp.getLong("feedTs", 0) > 3_600_000L) {
            loading = true
            Thread { val got = Assistants.stories(); act.runOnUiThread { loading = false; if (got.isNotEmpty()) store.stories = got; if (!act.isDestroyed) fill() } }.start()
        }
        fill(); show(l, 600)
    }

    /** Puts the keyboard up for the box. */
    private fun type() { input.requestFocus(); input.post { act.getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(input, 0) } }
    private var typing = false
    /** After a tap on Ask AI the box is ready to type in, as soon as the page is there. A swipe only shows the page. */
    fun typeSoon() { typing = talk == null }
    fun rested(open: Boolean) { if (open && typing) type(); typing = false }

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
    /** Puts dictated text in the box. [or] is what can be had in its place. */
    fun dictated(s: String, or: Instead?) {
        input.setText(s); input.setSelection(input.text.length)
        // Once the box has grown to hold it
        if (or != null) composer.postDelayed({ if (words() == s) act.snack(or.note, or.action, composer, 9000) { if (words() == s) { input.setText(or.text); input.setSelection(input.text.length) } } }, 120)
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
    fun merge(t: Turn) { talk?.let { post(it, Turn("Combine the answers", emptyList(), Talk.merge(t)), listOf(merger(t))) } }

    /** The model that gets all the answers to combine them. */
    fun merger(t: Turn): Pick = t.answers.firstOrNull { it.picked }?.by ?: t.answers.firstOrNull { it.text.isNotBlank() && it.by.service?.wire != Wire.AGENT && it.by.service?.wire != Wire.CURSOR }?.by ?: t.answers.first().by

    /** Asks somebody else, in place of an answer that didn't come. */
    fun change(t: Turn, a: Answer) = show(ModelPicker(act, look, emptyList(), "Who should answer instead?") { l ->
        val new = Answer(l.first()); val i = t.answers.indexOf(a)
        if (i >= 0) { t.answers[i] = new; talk?.let { Runs.start(act, store, it, new) }; showTalk(t) }
    }.also { it.done = { shut() }; it.more = { shut(); settings() } }, 600)

    fun keep(t: Turn, a: Answer) = act.keepAnswer(if (t.sent != null) talk?.title ?: t.text else t.text.ifBlank { talk?.title ?: "Answer" }, a.text)

    fun questionMenu(t: Turn, v: View) = act.aiMenu(v, listOf(
        MenuEntry("Copy", glyph = "copy") { act.copy(t.text) },
        MenuEntry("Edit", glyph = "note") {
            val c = talk ?: return@MenuEntry
            Runs.stop(c)
            editing = t
            input.setText(t.text); input.setSelection(input.text.length); docs.clear(); docs.addAll(t.docs); showDocs()
            input.requestFocus()
        },
        MenuEntry("Save as a prompt", glyph = "bookmark") { act.savePrompt(t.text, null) { showExtras() } },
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
        if (t != null) act.aiMenu(v, chatEntries(t), MenuHead(t.title, "${t.turns.size} question${if (t.turns.size == 1) "" else "s"}" + t.cost().let { if (it > 0) "  ·  ${Usage.money(it)}" else "" }))
    }

    private fun chatEntries(t: Talk) = listOfNotNull(
        if (t.root in Talks.kept()) MenuEntry("Open the chat this came from", glyph = "branch") { root(t) } else null,
        MenuEntry(if (t.pinned) "Unpin" else "Pin", glyph = "bookmark", on = t.pinned) { t.pinned = !t.pinned; Talks.save(act, store, t) },
        MenuEntry("Rename", glyph = "note") { rename(t) },
        MenuEntry("Share", glyph = "share", away = true) { share(t.script()) },
        MenuEntry.LINE,
        MenuEntry("Delete", glyph = "delete", danger = true) {
            val back = Talks.delete(act, t.id); val here = t === talk
            if (here) { stopEditing(); talk = null; showHome() }
            act.snack("Chat deleted", "Undo") { back(); if (here) { talk = t; showTalk() } }
        })

    private fun rename(t: Talk) {
        val f = EditText(act).apply { setSingleLine(true); setText(t.title); setSelection(text.length); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        val box = LinearLayout(act).apply { setPadding(dpi(24), dpi(8), dpi(24), 0); addView(f, LinearLayout.LayoutParams(-1, -2)) }
        MaterialAlertDialogBuilder(act).setTitle("Rename chat").setView(box).setPositiveButton("Save") { _, _ -> f.text.toString().trim().takeIf { it.isNotEmpty() }?.let { t.title = it.take(70); Talks.save(act, store, t); nameChat() } }.setNegativeButton("Cancel", null).show()
    }

    fun share(s: String) = act.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, s), null))

    private fun history() { show(HistoryView(act, look, { open(it) }, { h, v -> chatMenu(h.id, v) }) { fresh() }.apply { setPadding(act.dpi(14), act.dpi(16), act.dpi(14), 0) }, 560); (over.getChildAt(0) as HistoryView).refresh() }

    private fun nameChat() {
        val t = talk
        title.text = t?.title ?: ""; title.visibility = if (t == null) INVISIBLE else VISIBLE
        title.compoundDrawablePadding = act.dpi(8)
        title.setCompoundDrawablesRelative(if (t?.branch == true) Glyph("branch", ACCENT).apply { setBounds(0, 0, act.dpi(18), act.dpi(18)) } else null, null, null, null)
        plus.visibility = if (t == null) GONE else VISIBLE
    }

    /** From the page to ask on to the page to read on, and back. */
    private fun turnTo(reading: Boolean) {
        val to = if (reading) 1f else 0f
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (reading) 17f else 20f)
        input.setPadding(act.dpi(20), act.dpi(if (reading) 14 else 18), act.dpi(20), act.dpi(if (reading) 6 else 10))
        stage.talk(reading)
        if (dusk.depth == to) return
        if (Feel.calm || p < 1f) { dusk.depth = to; return }
        android.animation.ValueAnimator.ofFloat(dusk.depth, to).apply { duration = Feel.PANEL; addUpdateListener { dusk.depth = it.animatedValue as Float }; start() }
        if (reading) { chat.alpha = 0f; chat.animate().alpha(1f).setDuration(Feel.PANEL).start() }
    }

    /** Draws the chat again. With [at] that question goes to the top of the page, and the answer is written under it. */
    private fun showTalk(at: Turn? = null, move: Boolean = true) {
        val t = talk ?: return
        arrange(); nameChat(); pills()
        turnTo(true)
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
        jump.visibility = GONE; turnTo(false)
        cards.clear(); chatCol.removeAllViews()
        wasReady = ready; showExtras()
    }

    /** Brings the page up to date. Called as it starts to slide in. */
    fun refresh() {
        listen()
        Talks.load(act)
        Models.refresh(act, store, 6 * 3_600_000L)
        webState()
        if (talk == null) showHome() else { pills(); showTalk(null, false) }
    }

    /** Opens the service's page with what is in the box, which stays there until it is sent here or cleared. */
    private fun sheet(s: Service) { hideKeyboard(); Sites.open(act, s, input.text.toString()) }

    /** What is under the box: at most two pinned prompts, and without a service the two ways to get an answer. */
    fun showExtras() {
        extras.removeAllViews()
        target = if (ready) null else Assistants.all(act, store, act.shelfModel).firstOrNull()
        pills()
        if (!ready) extras.addView(LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            fun choice(glyph: String, s: String, tap: (View) -> Unit) = addView(text(act, s, 14.5f, look.text, true).apply {
                gravity = Gravity.CENTER_VERTICAL; maxLines = 1; compoundDrawablePadding = act.dpi(8); setPadding(act.dpi(13), 0, act.dpi(15), 0)
                setCompoundDrawablesRelative(Glyph(glyph, ACCENT).apply { setBounds(0, 0, act.dpi(18), act.dpi(18)) }, null, null, null)
                background = ripple(look.press, Inset(GlassDrawable(look, act.dp(21f), false, act.dp(1f)), 0, act.dpi(3)), Inset(rect(-1, act.dp(21f)), 0, act.dpi(3)))
                setOnClickListener { tap(it) }
            }, LinearLayout.LayoutParams(-2, act.dpi(48)).apply { setMargins(act.dpi(4), 0, act.dpi(4), 0) })
            choice("grid", if (target == null) "Choose an app" else "Change app") { chooseApp(it) }
            choice("spark", "Connect a service") { settings() }
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = act.dpi(6) })
        for (p in store.prompts.filter { it.pinned }.take(2)) extras.addView(LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(12), 0, act.dpi(12), 0)
            background = ripple(look.press, null, rect(-1, act.dp(16f)))
            addView(ImageView(act).apply { setImageDrawable(Glyph("bookmark", ACCENT)) }, LinearLayout.LayoutParams(act.dpi(20), act.dpi(20)).apply { marginEnd = act.dpi(14) })
            addView(text(act, p.title, 15.5f, look.text).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(ImageView(act).apply { setImageDrawable(Glyph("insert", look.muted)) }, LinearLayout.LayoutParams(act.dpi(17), act.dpi(17)))
            contentDescription = "${p.title}. Puts this prompt in the box"
            setOnClickListener { put(Assistants.fill(act, p.text)); type() }
            setOnLongClickListener { act.promptMenu(p, it) { showExtras() }; true }
        }, LinearLayout.LayoutParams(-1, act.dpi(50)))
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

    private companion object { var now: Talk? = null }

}

/** A row that is as wide as what is in it, until there is no more room. Then [give] gets narrower. */
@android.annotation.SuppressLint("ViewConstructor")
private class Hug(ctx: android.content.Context, private val row: LinearLayout, private val give: View) : FrameLayout(ctx) {
    init { addView(row, LayoutParams(-2, -1)) }
    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws); val h = MeasureSpec.getSize(hs)
        val tall = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        give.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), tall)
        var rest = 0
        for (i in 0 until row.childCount) row.getChildAt(i).let { v -> if (v !== give && v.visibility != GONE) { v.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), tall); val m = v.layoutParams as MarginLayoutParams; rest += v.measuredWidth + m.leftMargin + m.rightMargin } }
        give.layoutParams.width = minOf(give.measuredWidth, maxOf(0, w - rest))
        row.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), tall)
        setMeasuredDimension(w, h)
    }
}
