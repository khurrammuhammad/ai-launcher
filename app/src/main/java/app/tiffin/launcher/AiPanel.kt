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
    private var talk: Talk? get() = AskPlace.talk; set(v) { AskPlace.talk = v }
    fun talkNow() = talk
    private var wasReady: Boolean? = null
    /** The question being changed. It and what came after it are only replaced once the new one is sent. */
    private var editing: Turn? = null
    /** What is in the box, and what was in it before a question was opened for changing. */
    private var slot = AskPlace.draft(AskPlace.talk)
    private var before: Draft? = null
    private val docs get() = slot.docs
    /** Counts the times the page went somewhere, so that a chat that took long to open can't come up afterwards. */
    private var ticket = 0
    private var waiting = false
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

    private val pane = HistoryView(act, look, { open(it) }, { h, v -> chatMenu(h.id, v) }, { fresh() }, { talk?.id })
    private val main = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val shell = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
    private val title = text(act, "", 17f, look.text, true).apply {
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(6), 0, act.dpi(6), 0); isAccessibilityHeading = true
        background = ripple(look.press, null, rect(-1, act.dp(16f)))
        setOnClickListener { talk?.let { t -> chatMenu(t.id, this) } }
    }
    private val plus = iconButton("write", "New chat", 21) { fresh() }.apply { background = disc() }
    private val lead = iconButton("back", "Back to Ask AI", 22) { hideKeyboard(); leaveChat() }.apply { background = disc(); if (act.resources.configuration.layoutDirection == LAYOUT_DIRECTION_RTL) getChildAt(0).scaleX = -1f }
    private val list = iconButton("history", "Chats", 22) { chats(it) }.apply { background = disc() }

    /** At the bottom before a chat: back to the last one, and up to all of them. */
    private val again = footButton("undo") { resume() }
    private val rise = footButton("rise") { history(it) }.apply { text = "Chats"; contentDescription = "Chats. Opens your saved chats" }
    private val foot = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false
        addView(again, LinearLayout.LayoutParams(-2, act.dpi(48))); addView(rise, LinearLayout.LayoutParams(-2, act.dpi(48)).apply { marginStart = act.dpi(8) }) }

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
            override fun afterTextChanged(s: android.text.Editable?) { slot.text = s?.toString() ?: ""; sendState() }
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

    private val watcher: () -> Unit = { if (!act.isDestroyed) { if (talk == null && (wasReady != ready || several != wasSeveral)) showHome() else pills(); (over.getChildAt(0) as? ModelPicker)?.refresh() } }

    init {
        background = dusk
        // Keeps the keyboard away until the box is tapped.
        isFocusableInTouchMode = true
        val bar = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(10), 0, act.dpi(10), 0) }
        bar.addView(lead); bar.addView(list)
        bar.addView(title, LinearLayout.LayoutParams(0, act.dpi(48), 1f).apply { marginStart = act.dpi(4); marginEnd = act.dpi(4) })
        bar.addView(plus)
        bar.addView(iconButton("more", "More", 22) { moreMenu(it) }.apply { background = disc() }, LinearLayout.LayoutParams(act.dpi(48), act.dpi(48)).apply { marginStart = act.dpi(2) })
        main.addView(bar, LinearLayout.LayoutParams(-1, act.dpi(60)))
        stage = AiStage(act, hero, chat, composer, extras, jump, foot)
        stage.spare = again; stage.mayPull = { over.visibility != VISIBLE && !leaving && p >= 1f && editing == null && rise.visibility == VISIBLE }; stage.onPull = { history(rise) }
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
        arrange(); nameChat(); webState(); fill()
    }

    private fun disc() = ripple(look.press, inside(GlassDrawable(look, act.dp(21f), false, act.dp(1f)), act.dpi(3)), inside(rect(-1, act.dp(21f)), act.dpi(3)))
    /** A pill that is lower than the part that can be tapped. */
    private fun slim(color: Int, gap: Int) = act.slim(look, color, gap)

    /** The screen that was opened last is the one that hears about answers. */
    private fun listen() {
        Talks.onChange = { if (!act.isDestroyed) { pane.refresh(); (over.getChildAt(0) as? HistoryView)?.refresh(); if (talk == null && stage.talking) { editing = null; before = null; ticket++; take(AskPlace.draft(null)); showHome() } else { nameChat(); footState() } } }
        Runs.onChange = { t, a -> if (t === talk) { cards[a]?.bind(); if (!a.live) { (cards[a]?.parentTurn as? TurnView)?.foot(); sendState() }; jumpState() } else if (talk == null && t === AskPlace.last) footState() }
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

    fun setSplit(on: Boolean) {
        val s = spotNow()
        split = on
        // The list goes on beside the page. Anything else that is open stays open, as wide as it should be now.
        if (over.getChildAt(0) is HistoryView && twoPages) shut(true)
        over.getChildAt(0)?.let { v -> v.layoutParams = seat() }
        arrange(); if (talk != null) showTalk(spot = s) else footState()
    }

    /** Answers next to each other need the whole width, so the list of chats opens on top instead. */
    private val crowd get() = (talk?.turns?.lastOrNull()?.answers?.size ?: 0) >= 2

    private val twoPages get() = split && paneOn && !crowd

    private fun arrange() {
        val two = twoPages
        if (two != (pane.visibility == VISIBLE)) {
            if (two) pane.resume(AskPlace.chats) else AskPlace.chats = pane.left()
            pane.visibility = if (two) VISIBLE else GONE
        } else if (two) pane.refresh()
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

    /** One Back goes one step: what lies over the page, then the chat, then the page itself. What was typed stays with its chat. False when the page should go. */
    fun back(): Boolean {
        when (BackStep.of(leaving || shutting, ime > low, over.visibility == VISIBLE, editing != null, waiting, AskPlace.trail.isNotEmpty(), talk != null)) {
            BackStep.WAIT -> Unit
            BackStep.KEYBOARD -> hideKeyboard()
            BackStep.OVERLAY -> { ticket++; waiting = false; shut() }
            BackStep.EDIT -> stopEditing()
            BackStep.LOADING -> { ticket++; waiting = false }
            BackStep.PARENT, BackStep.START -> leaveChat()
            BackStep.LEAVE -> return false
        }
        return true
    }

    /** The page only follows a sideways finger where that can't be meant for something else. */
    override fun mayPull(x: Float, y: Float): Boolean {
        if (talk != null || over.visibility == VISIBLE || editing != null || ime > low) return false
        val i = rootWindowInsets ?: return true
        val sides = i.getInsets(android.view.WindowInsets.Type.systemGestures()); val end = i.getInsets(android.view.WindowInsets.Type.mandatorySystemGestures()).bottom
        val at = IntArray(2); rootView.getLocationOnScreen(at)
        return x - at[0] >= sides.left && x - at[0] <= rootView.width - sides.right && y - at[1] <= rootView.height - end
    }

    private var shutting = false
    /** What opened the thing over the page. A screen reader goes back there. */
    private var opener: View? = null

    private fun shut(now: Boolean = false) {
        val v = over.getChildAt(0) ?: return
        if (shutting && !now) return
        if (v is HistoryView) AskPlace.chats = v.left()
        shell.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
        fun end() {
            shutting = false; over.removeAllViews(); over.visibility = GONE; over.alpha = 1f
            opener?.let { if (it.isShown) it.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }; opener = null
        }
        hideKeyboard()
        if (now || Feel.calm) { over.animate().cancel(); end(); return }
        shutting = true
        v.animate().translationY(act.dp(24f)).setDuration(130).start()
        over.animate().alpha(0f).setDuration(130).withEndAction { end() }.start()
    }

    /** What lies over the page reaches down to the edge, with its last line above the bar of the phone. */
    private var sole = 0
    private fun footing() { over.getChildAt(0)?.let { it.setPadding(it.paddingLeft, it.paddingTop, it.paddingRight, sole + if (ime > low) 0 else low) } }

    private var wide = 0
    private fun seat() = LayoutParams(if (split) act.dpi(wide) else -1, -1, Gravity.CENTER_HORIZONTAL).apply { topMargin = act.dpi(if (split) 24 else 10) }

    private fun show(v: View, wide: Int, name: String, from: View? = null) {
        hideKeyboard(); input.clearFocus()
        this.wide = wide; opener = from; v.accessibilityPaneTitle = name
        shell.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        over.animate().cancel(); shutting = false; over.removeAllViews(); over.alpha = 0f; over.visibility = VISIBLE
        v.background = topRound(look.opaque, act.dp(28f)); v.isClickable = true
        v.clipToOutline = false
        sole = v.paddingBottom
        over.addView(v, seat())
        footing()
        v.translationY = if (Feel.calm) 0f else act.dp(24f)
        v.animate().translationY(0f).setDuration(Feel.PANEL).setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)).start()
        over.animate().alpha(1f).setDuration(140).start()
    }

    private fun settings() { hideKeyboard(); act.startActivity(Intent(act, AnswersActivity::class.java)) }

    // ---- choosing who answers

    private fun pick(from: View? = pill) = show(ModelPicker(act, look, members, null, sheet, { store.aiSheet = it; stopEditing(); pills() }) { members = it }.also { it.done = { shut() }; it.more = { shut(); settings() } }, 600, "Models", from)

    /** Adds one more model's answer to a question. */
    fun another(t: Turn) = show(ModelPicker(act, look, emptyList(), "Who else should answer?") { l ->
        val a = Answer(l.first()); t.answers.add(a); talk?.let { Runs.start(act, store, it, a) }; showTalk(t)
    }.also { it.done = { shut() }; it.more = { shut(); settings() } }, 600, "Who else should answer?")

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
            else listOf(MenuEntry("Take a photo", glyph = "camera", away = true) { act.takePhoto() }, MenuEntry("Photos", glyph = "image", away = true) { act.choosePhotos() }, MenuEntry("Files", glyph = "folder", away = true) { act.chooseFiles() })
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
            if (t != null) MenuEntry("Chats", glyph = "history", away = true) { chats(v) } else null,
            if (t != null) MenuEntry("This chat", glyph = "chat", into = chatEntries(t)) else null, if (t != null) MenuEntry.LINE else null,
            MenuEntry("Saved prompts", glyph = "bookmark", away = true) { prompts() },
            if (Talks.heads.isEmpty() && store.recentPrompts.isNotEmpty()) MenuEntry("Recent questions", glyph = "history", into = store.recentPrompts.map { s -> MenuEntry(s.replace('\n', ' ')) { put(s) } } + MenuEntry.LINE + MenuEntry("Clear", glyph = "delete") { store.clearRecentPrompts() }) else null,
            if (store.aiReading) MenuEntry("AI papers and news", glyph = "news", away = true) { reading() } else null,
            MenuEntry("AI Watch", glyph = "watch", away = true) { act.startActivity(WatchActivity.of(act)) },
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

    private class Listing(val act: HomeActivity, val look: Look, title: String, action: String?, close: () -> Unit, tap: () -> Unit) : LinearLayout(act) {
        val col = LinearLayout(act).apply { orientation = VERTICAL; setPadding(0, act.dpi(2), 0, act.dpi(20)) }
        init {
            orientation = VERTICAL; setPadding(act.dpi(14), act.dpi(12), act.dpi(14), 0)
            addView(LinearLayout(act).apply {
                orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(crossButton(act, look, "Close $title", close))
                addView(text(act, title, 20f, look.text, true).apply { setPadding(act.dpi(4), 0, 0, 0); isAccessibilityHeading = true }, LayoutParams(0, -2, 1f))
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
        l = Listing(act, look, "Saved prompts", "New", { shut() }) { act.savePrompt("", null) { fill() } }
        fill(); show(l, 560, "Saved prompts")
    }

    /** The list is only fetched when it is opened. */
    private fun reading() {
        val l = Listing(act, look, "AI papers and news", null, { shut() }) {}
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
        fill(); show(l, 600, "AI papers and news")
    }

    /** Puts the keyboard up for the box. */
    private fun type() { input.requestFocus(); input.post { act.getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(input, 0) } }
    private var typing = false
    /** After a tap on Ask AI the box is ready to type in, as soon as the page is there. A swipe only shows the page. */
    fun typeSoon() { typing = talk == null }
    fun rested(open: Boolean) {
        if (open && typing) type()
        typing = false
        // Nothing that lay over the page waits there for the next time.
        if (!open) { remember(); ticket++; waiting = false; shut(true); AskPlace.chats = null }
    }

    /** What the box holds now. Something that takes a while hands its result to this, whatever is on the page by then. */
    fun box() = slot

    /** [done] is called once each has been taken in. */
    fun attach(uris: List<Uri>, done: () -> Unit = {}) {
        val to = slot
        if (docs.size >= 10) act.toast("A question can have up to 10 files")
        for (u in uris.take(10 - docs.size)) {
            to.opening++
            Thread {
                var why: String? = null
                val d = try { Attach.take(act.applicationContext, u) } catch (e: Exception) { why = e.message; null }
                act.runOnUiThread { to.opening--; if (d != null) to.docs.add(d) else act.toast(why ?: "Couldn't open that file"); if (to === slot) showDocs(); done() }
            }.start()
        }
        showDocs()
    }

    /** Puts the question away that was being changed. What was in the box before is there again. */
    private fun stopEditing() { if (editing == null) return; editing = null; take(before ?: AskPlace.draft(talk)); before = null }

    /** Changes what is in the box for something else. What was in it is kept where it belongs. */
    private fun take(d: Draft) { slot.at = input.selectionStart; slot = d; fill() }
    private fun fill() { val at = slot.at; if (input.text.toString() != slot.text) input.setText(slot.text); input.setSelection(at.coerceIn(0, input.text.length)); showDocs() }

    private fun showDocs() {
        docRow.removeAllViews()
        if (editing != null) docRow.addView(text(act, if (editing === talk?.turns?.lastOrNull()) "Editing  ✕" else "Editing. Replaces what follows  ✕", 13.5f, ACCENT, true).apply {
            gravity = Gravity.CENTER; setPadding(act.dpi(14), 0, act.dpi(14), 0); contentDescription = "Stop editing"
            background = ripple(look.press, rect(withAlpha(ACCENT, 0x24), act.dp(16f))); setOnClickListener { stopEditing() }
        }, LinearLayout.LayoutParams(-2, act.dpi(48)).apply { marginEnd = act.dpi(8) })
        for (d in docs) docRow.addView(docChip(act, look, d) { docs.remove(d); showDocs() }, LinearLayout.LayoutParams(-2, act.dpi(48)).apply { marginEnd = act.dpi(8) })
        if (slot.opening > 0) docRow.addView(text(act, "Opening…", 13f, look.sub).apply { gravity = Gravity.CENTER; setPadding(act.dpi(12), 0, act.dpi(12), 0) }, LinearLayout.LayoutParams(-2, act.dpi(48)))
        docScroll.visibility = if (docs.isEmpty() && slot.opening == 0 && editing == null) GONE else VISIBLE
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
    fun dictated(s: String, or: Instead?, to: Draft = slot) {
        if (to !== slot) { to.text = s; to.at = s.length; return }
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
        if (anew) go(null)
        val q = question.trim()
        if (q.isEmpty() && (anew || docs.isEmpty())) return
        val page = sheet
        if (page != null) {
            if (docs.isNotEmpty() && !anew) act.toast("Files can't go along. Add them on ${page.app}'s page")
            if (q.isEmpty()) return
            hideKeyboard(); input.clearFocus()
            store.addRecentPrompt(q); Sites.open(act, page, q); if (!anew) input.setText("")
            return
        }
        if (slot.opening > 0 && !anew) { act.toast("Still opening your file"); return }
        val who = members
        if (who.isEmpty()) { put(q); if (Models.busy()) act.toast("Still loading the models") else pick(); return }
        hideKeyboard(); input.clearFocus()
        // A question from elsewhere leaves alone what is being written here.
        if (anew) take(Draft())
        val t = talk ?: Talks.create().also { it.members = who; it.title = (q.lineSequence().firstOrNull { l -> l.isNotBlank() } ?: docs.first().name).trim().take(70); talk = it; AskPlace.put(it, slot); if (!anew) AskPlace.put(null, Draft()); note(it) }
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
        val turn = Turn(q, docs.toList())
        val back = before; before = null
        if (back != null) take(back) else { input.setText(""); docs.clear(); showDocs() }
        post(t, turn, who)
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
        showTalk(spot = spotNow())
        act.toast("${a.by.name} carries on")
    }

    /** Goes on from [a] in a chat of its own. It is kept once something is asked in it. */
    fun branch(a: Answer) {
        val was = talk ?: return
        val t = was.branch(Talks.create().id, a) ?: return
        t.title = rootTitle(t, was.title)
        roots[t.id] = was.title
        go(t, trail = AskPlace.trail + was)
        performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        act.snack("This is a new branch", "Go back") { if (talk === t) leaveChat() }
        input.requestFocus()
    }
    private val roots = HashMap<String, String>()
    /** What a branch is called until something is asked in it. */
    private fun rootTitle(t: Talk, from: String = roots[t.id] ?: "") = "Branch of $from".take(70)

    /** The chat a branch came from, or the branches that go on from an answer. */
    fun root(t: Talk) = if (t.root in Talks.kept()) open(t.root, t.rootTurn) else act.toast("The chat this came from wasn't kept")
    fun branches(a: Answer, v: View) {
        val l = talk?.let { Talks.branches(it, a) } ?: return
        if (l.size == 1) open(l[0].id, from = true) else act.aiMenu(v, l.take(8).map { h -> MenuEntry(h.title, glyph = "branch") { open(h.id, from = true) } }, MenuHead("Branches from here"))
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
    }.also { it.done = { shut() }; it.more = { shut(); settings() } }, 600, "Who should answer instead?")

    fun keep(t: Turn, a: Answer) = act.keepAnswer(if (t.sent != null) talk?.title ?: t.text else t.text.ifBlank { talk?.title ?: "Answer" }, a.text)

    fun questionMenu(t: Turn, v: View) = act.aiMenu(v, listOf(
        MenuEntry("Copy", glyph = "copy") { act.copy(t.text) },
        MenuEntry("Edit", glyph = "note") {
            val c = talk ?: return@MenuEntry
            Runs.stop(c)
            if (editing == null) before = slot
            editing = t
            take(Draft(t.text, t.docs))
            input.requestFocus()
        },
        MenuEntry("Save as a prompt", glyph = "bookmark") { act.savePrompt(t.text, null) { showExtras() } },
    ), null)

    // ---- going from one chat to another

    /**
     * Goes to [t], or to the page before a chat. Nothing is stopped or thrown away: what was typed, where it was read and an
     * answer on its way stay with the chat that is left. [trail] is what Back goes through from there.
     */
    private fun go(t: Talk?, at: Turn? = null, trail: List<Talk> = emptyList(), stay: Boolean = false) {
        ticket++; waiting = false
        stopEditing(); remember()
        val way = trail.toList(); AskPlace.trail.clear(); AskPlace.trail.addAll(way)
        talk?.let { if (it !== t) park(it) }
        talk = t; t?.let { note(it) }
        take(AskPlace.draft(t))
        if (!stay) shut()
        if (t == null) showHome() else showTalk(at, AskPlace.spots[t.id])
    }

    /** One step back from a chat: to the one this was branched off from, or to the page before a chat. */
    private fun leaveChat() {
        val way = AskPlace.trail.toList()
        if (way.isEmpty()) go(null) else go(way.last(), trail = way.dropLast(1))
    }

    private fun temporary(t: Talk) = t.id !in Talks.kept()

    /** Remembers the chat that is left, to go on with. A branch that nothing was asked in yet is only worth that with something in the box. */
    private fun park(t: Talk) {
        val was = AskPlace.last
        if (temporary(t) && t.branch && t.turns.size == t.kept && AskPlace.draft(t).empty) return
        AskPlace.last = t
        if (was != null && was !== t && temporary(was) && was !in AskPlace.trail && was !== talk) say("A chat that isn't saved was put away", "Open it") { go(was) }
        else if (temporary(t) && !store.aiKeep && !store.sp.getBoolean("aiTempTold", false)) {
            store.sp.edit().putBoolean("aiTempTold", true).apply()
            say("Not saved. You can resume it until AI Launcher restarts", "Resume") { if (AskPlace.last === t) go(t) }
        }
    }
    /** A word once the page has settled, over the box or over the buttons at the bottom. */
    private fun say(s: String, action: String, tap: () -> Unit) { composer.postDelayed({ if (isOpen && !leaving && !act.isDestroyed) act.snack(s, action, if (foot.visibility == VISIBLE) foot else composer, 7000, tap) }, Feel.PANEL + 60) }

    /** The chat to resume after a restart of the launcher. Only its number is kept, and only if the chat is. */
    private fun note(t: Talk) { if ((store.aiKeep || !temporary(t)) && store.sp.getString("aiLast", null) != t.id) store.sp.edit().putString("aiLast", t.id).apply() }
    private fun lastId() = AskPlace.last?.id ?: store.sp.getString("aiLast", null)?.takeIf { it in Talks.kept() }
    private fun resume() { val t = AskPlace.last; if (t != null) go(t) else lastId()?.let { open(it) } }

    private fun spotNow(): Spot? {
        if (chat.visibility != VISIBLE) return null
        val y = chat.scrollY
        for (i in 0 until chatCol.childCount) chatCol.getChildAt(i).let { if (it.height > 0 && it.bottom > y) return Spot(i, y - it.top) }
        return null
    }
    private fun remember() { talk?.let { t -> spotNow()?.let { AskPlace.spots[t.id] = it } } }

    /** A blank page to ask on. What was waiting in the box there can be had back. */
    fun fresh() {
        go(null)
        val d = slot
        if (d.empty) return
        val new = Draft(); AskPlace.put(null, new); take(new)
        say("Your unsent question was put aside", "Bring it back") { AskPlace.put(null, d); if (talk == null) take(d) }
    }

    private fun open(id: String, at: Int = -1, from: Boolean = false) {
        val mine = ++ticket
        waiting = true
        Talks.get(act, id) { t ->
            if (mine != ticket || act.isDestroyed) return@get
            waiting = false
            if (t == null) act.toast("That chat can't be opened")
            else if (t === talk) { shut(); t.turns.getOrNull(at)?.let { showTalk(it) } }
            else go(t, t.turns.getOrNull(at), if (from) AskPlace.trail + listOfNotNull(talk) else emptyList())
        }
    }

    private fun chatMenu(id: String, v: View) { val mine = ticket; Talks.get(act, id) { t ->
        if (t != null && mine == ticket && v.isAttachedToWindow) act.aiMenu(v, chatEntries(t), MenuHead(t.title, "${t.turns.size} question${if (t.turns.size == 1) "" else "s"}" + t.cost().let { if (it > 0) "  ·  ${Usage.money(it)}" else "" }))
    } }

    private fun chatEntries(t: Talk) = listOfNotNull(
        if (t.root in Talks.kept()) MenuEntry("Open the chat this came from", glyph = "branch") { root(t) } else null,
        MenuEntry(if (t.pinned) "Unpin" else "Pin", glyph = "bookmark", on = t.pinned) { t.pinned = !t.pinned; Talks.save(act, store, t) },
        MenuEntry("Rename", glyph = "note") { rename(t) },
        MenuEntry("Share", glyph = "share", away = true) { share(t.script()) },
        MenuEntry.LINE,
        MenuEntry("Delete", glyph = "delete", danger = true) {
            val here = t === talk; val last = t.id == lastId(); val way = AskPlace.trail.toList()
            Runs.stop(t)
            AskPlace.forget(t); if (last) store.sp.edit().remove("aiLast").apply()
            val back = Talks.delete(act, t.id)
            if (here) { stopEditing(); talk = null; go(null, stay = true) } else footState()
            act.snack("Chat deleted", "Undo") { back(); if (here) go(t, trail = way) else if (last) { AskPlace.last = t; footState() } }
        })

    private fun rename(t: Talk) {
        val f = EditText(act).apply { setSingleLine(true); setText(t.title); setSelection(text.length); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        val box = LinearLayout(act).apply { setPadding(dpi(24), dpi(8), dpi(24), 0); addView(f, LinearLayout.LayoutParams(-1, -2)) }
        MaterialAlertDialogBuilder(act).setTitle("Rename chat").setView(box).setPositiveButton("Save") { _, _ -> f.text.toString().trim().takeIf { it.isNotEmpty() }?.let { t.title = it.take(70); Talks.save(act, store, t); nameChat() } }.setNegativeButton("Cancel", null).show()
    }

    fun share(s: String) = act.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, s), null))

    /** The list of chats: beside the page where there is room, or else over it. */
    private fun chats(from: View?) { if (split && !crowd) { store.sp.edit().putBoolean("aiPane", !paneOn).apply(); arrange(); footState() } else history(from) }

    private fun history(from: View? = null) {
        if (over.visibility == VISIBLE && !shutting) return
        val l = HistoryView(act, look, { open(it) }, { h, v -> chatMenu(h.id, v) }, { fresh() }, { talk?.id }) { shut() }
        l.setPadding(act.dpi(14), act.dpi(12), act.dpi(14), 0)
        show(l, 560, "Chats", from); l.resume(AskPlace.chats)
    }

    private fun footButton(glyph: String, tap: (View) -> Unit) = text(act, "", 14.5f, look.text, true).apply {
        gravity = Gravity.CENTER_VERTICAL; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; compoundDrawablePadding = act.dpi(7); setPadding(act.dpi(14), 0, act.dpi(16), 0)
        setCompoundDrawablesRelative(Glyph(glyph, ACCENT).apply { setBounds(0, 0, act.dpi(17), act.dpi(17)) }, null, null, null)
        background = ripple(look.press, Inset(GlassDrawable(look, act.dp(21f), false, act.dp(1f)), 0, act.dpi(3)), Inset(rect(-1, act.dp(21f)), 0, act.dpi(3)))
        setOnClickListener { tap(it) }
    }

    /** What the bottom of the page offers. No titles, since this page is often open where others can see it. */
    private fun footState() {
        val t = AskPlace.last; val busy = t != null && Runs.busy(t)
        val s = if (busy) "Answering…" else if (t != null && temporary(t) && !store.aiKeep) "Resume temporary chat" else "Resume last chat"
        again.visibility = if (lastId() == null) GONE else VISIBLE
        if (again.text.toString() != s) again.text = s
        again.contentDescription = if (busy) "An answer is being written. Go to that chat" else s
        rise.visibility = if (Talks.heads.isEmpty() || pane.visibility == VISIBLE) GONE else VISIBLE
        // The other button keeps its place on a narrow screen with large words.
        rise.measure(0, 0)
        again.maxWidth = max(act.dpi(96), minOf(across() - act.dpi(28), act.dpi(600)) - if (rise.visibility == VISIBLE) rise.measuredWidth + act.dpi(8) else 0)
        stage.footed = again.visibility == VISIBLE || rise.visibility == VISIBLE
    }

    private fun nameChat() {
        val t = talk
        title.text = t?.title ?: ""; title.visibility = if (t == null) INVISIBLE else VISIBLE
        title.compoundDrawablePadding = act.dpi(8)
        title.setCompoundDrawablesRelative(if (t?.branch == true) Glyph("branch", ACCENT).apply { setBounds(0, 0, act.dpi(18), act.dpi(18)) } else null, null, null, null)
        plus.visibility = if (t == null) GONE else VISIBLE
        lead.visibility = if (t == null) GONE else VISIBLE
        (if (AskPlace.trail.isEmpty()) "Back to Ask AI" else "Back to the chat this came from").let { lead.contentDescription = it; lead.tooltipText = it }
        list.visibility = if (t == null || split) VISIBLE else GONE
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

    /** Draws the chat again. With [at] that question goes to the top of the page, and the answer is written under it. With [spot] it is read on from there. */
    private fun showTalk(at: Turn? = null, spot: Spot? = null) {
        val t = talk ?: return
        arrange(); nameChat(); pills()
        turnTo(true)
        val mine = ++drawn
        chatCol.removeAllViews(); cards.clear()
        for (q in t.turns) chatCol.addView(TurnView(act, this, look, t, q, columns(q), q === t.turns.last(), cards), LinearLayout.LayoutParams(-1, -2))
        val last = chatCol.getChildAt(chatCol.childCount - 1)
        chat.post {
            // Room under the last question, so that it can stand at the top.
            last?.minimumHeight = chat.height - chat.paddingBottom
            chat.post {
                if (mine != drawn) return@post
                val v = if (at != null) chatCol.getChildAt(t.turns.indexOf(at)) else last
                if (at == null && spot != null) chatCol.getChildAt(spot.turn.coerceIn(0, max(0, chatCol.childCount - 1)))?.let { chat.scrollTo(0, it.top + spot.off.coerceIn(0, it.height)) } else if (v != null) { if (at != null) chat.smoothScrollTo(0, v.top) else chat.scrollTo(0, v.top) }
                jumpState()
            }
        }
        sendState()
    }

    private var drawn = 0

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
        drawn++
        wasReady = ready; showExtras(); footState()
    }

    /** Brings the page up to date. Called as it starts to slide in. */
    fun refresh() {
        listen()
        Talks.load(act)
        Models.refresh(act, store, 6 * 3_600_000L)
        webState()
        if (editing == null) { val d = AskPlace.draft(talk); if (slot !== d) take(d) else if (input.text.toString() != d.text) fill() }
        if (talk == null) showHome() else { pills(); showTalk(spot = spotNow() ?: AskPlace.spots[talk?.id]) }
    }

    /** Opens the service's page with what is in the box, which stays there until it is sent here or cleared. */
    private fun sheet(s: Service) { hideKeyboard(); Sites.open(act, s, input.text.toString()) }

    /** What is under the box: at most two pinned prompts, and without a service the two ways to get an answer. */
    /** Whether there is more than one model to choose from. The list is read after the page is up. */
    private val several get() = Models.connected(store).sumOf { Models.of(store, it).size } > 1
    private var wasSeveral = false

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
        val pins = store.prompts.filter { it.pinned }.take(2)
        // Nothing here asks anything by itself: both only open a list.
        wasSeveral = several
        val fillers = if (pins.isNotEmpty() || !ready) emptyList() else listOfNotNull(
            if (several) Triple("layers", "Compare models", { v: View -> pick(v) }) else null, if (store.prompts.isNotEmpty()) Triple("bookmark", "Prompts", { _: View -> prompts() }) else null)
        stage.filler = fillers.isNotEmpty()
        if (fillers.isNotEmpty()) extras.addView(LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            for ((g, s, tap) in fillers) addView(footButton(g, tap).apply { text = s }, LinearLayout.LayoutParams(-2, act.dpi(48)).apply { setMargins(act.dpi(4), 0, act.dpi(4), 0) })
        }, LinearLayout.LayoutParams(-1, -2))
        for (p in pins) extras.addView(LinearLayout(act).apply {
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
