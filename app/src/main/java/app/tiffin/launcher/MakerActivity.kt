package app.tiffin.launcher

import android.annotation.SuppressLint
import android.app.DatePickerDialog
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.speech.RecognizerIntent
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.min

/**
 * Makes cards, folders and changes from a sentence. What it understood is shown first, and nothing is done until the user
 * says so. The same page edits a card, by hand or by saying what should be different.
 */
class MakerActivity : PageActivity() {
    companion object {
        const val SPEAK = "speak"; const val TYPE = "type"
        private const val WORDS = "words"; private const val ITEM = "item"; private const val HEARD = 1
        /** The number of the stack, or of what becomes one, that new cards go into. */
        const val INTO = "into"
        private const val EYE = "eye"
        /** The same page, for something to keep an eye on. */
        fun watch(c: Context): Intent = Intent(c, MakerActivity::class.java).putExtra(EYE, true)
        fun of(c: Context, words: String = ""): Intent = Intent(c, MakerActivity::class.java).putExtra(WORDS, words)
        fun edit(c: Context, id: Long): Intent = Intent(c, MakerActivity::class.java).putExtra(ITEM, id)
        private val LINK = Regex("https://[^\\s<>\"]+")
        private const val WATCHING = 2
        private val SIZES = listOf(2 to 1, 3 to 1, 6 to 1, 2 to 2, 3 to 2, 6 to 2, 3 to 3)
    }

    private val model by lazy { ShelfModel(store) }
    private lateinit var input: EditText
    private lateinit var go: TextView
    private lateinit var hintLine: TextView
    private lateinit var result: LinearLayout
    private var steps: List<Step> = emptyList()
    private var said = ""
    /** The one card being shaped, when there is just one. */
    private var spec: CardSpec? = null
    private var sx = 3
    private var sy = 2
    private var preview: CardView? = null
    private var add: TextView? = null
    private var stop: (() -> Unit)? = null
    private var problem: String? = null
    private var item: Item? = null
    /** The stack the card is in. Its size is the stack's. */
    private var home: Item? = null
    private var stacked = false
    /** Something to keep an eye on, when that is what the sentence is about. */
    private var heard: WatchSay.Heard? = null
    private var shared: String? = null
    private val eye get() = intent.getBooleanExtra(EYE, false)
    private val here by lazy { WatchHere.of(store) }
    private val into get() = intent.getLongExtra(INTO, -1)

    override fun title() = if (intent.getLongExtra(ITEM, -1) >= 0) "Edit card" else if (eye) "New watch" else "Create with AI"
    override fun stale() = body.childCount == 0

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (!AppRepo.complete) AppRepo.load(this)
        val id = intent.getLongExtra(ITEM, -1)
        if (id >= 0) {
            item = store.all().firstOrNull { it.id == id && it.type == "card" }
            home = store.items.firstOrNull { item in it.kids }
            val s = CardSpec.from(item?.data)
            if (s == null) { finish(); return }
            (home ?: item!!).let { choose(s, it.spanX, it.spanY) }
        } else if (into >= 0) home = store.items.firstOrNull { it.id == into }
        build()
        // Text shared from another app is only ever shown here. It goes nowhere until the user says so.
        val shared = if (intent.action == Intent.ACTION_SEND) intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.take(4000) else null
        if (b == null) {
            if (!shared.isNullOrEmpty()) {
                this.shared = shared
                val p = Describe.local(store, model, shared)
                if (LINK.containsMatchIn(shared)) draw()
                else show(p ?: Plan(listOf(Step.Card(CardSpec(CardKind.NOTE).apply { title = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.take(60) ?: ""; text = shared }))))
            }
            intent.getStringExtra(WORDS)?.takeIf { it.isNotBlank() }?.let { input.setText(it); input.setSelection(input.length()); if (steps.isEmpty()) state() }
            if (intent.getBooleanExtra(SPEAK, false)) speak() else if (intent.getBooleanExtra(TYPE, false)) type()
        }
    }

    override fun onResume() { super.onResume(); if (::input.isInitialized) state() }
    override fun onDestroy() { stop?.invoke(); super.onDestroy() }

    /** Unfolded, there is room for bigger pieces. */
    private var broad = false
    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        if (broad != c.screenWidthDp > 500 && ::result.isInitialized) { draw(); state() }
    }

    private fun choose(s: CardSpec, w: Int = s.kind.sx, h: Int = s.kind.sy) {
        // In a stack, the stack has the size.
        spec = s; sx = home?.spanX ?: w; sy = home?.spanY ?: h; steps = emptyList(); said = ""; problem = null
    }

    private fun type() = input.postDelayed({ input.requestFocus(); getSystemService(InputMethodManager::class.java).showSoftInput(input, 0) }, 250)
    private fun hideKeys() { input.clearFocus(); getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken, 0) }

    private fun speak() {
        if (!Dictation.can(this)) speakPlain()
        else if (!Dictation.allowed(this)) requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), Dictation.MIC)
        else Dictation(this, store, "") { s, _ -> input.setText(s); input.setSelection(input.length()); send() }.show()
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r)
        if (code == Dictation.MIC) { if (Dictation.allowed(this)) speak() else if (r.isNotEmpty()) speakPlain() }
    }

    private fun speakPlain() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM).putExtra(RecognizerIntent.EXTRA_PROMPT, "What should AI Launcher make?")
        try { @Suppress("DEPRECATION") startActivityForResult(i, HEARD) } catch (_: Exception) { say("Voice typing isn't available") }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code == WATCHING && result == RESULT_OK) { finish(); return }
        if (code != HEARD || result != RESULT_OK) return
        val s = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return
        input.setText(s); input.setSelection(input.length()); send()
    }

    private fun say(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    // ---- the page

    override fun fill(col: LinearLayout) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = GlassDrawable(look, dp(26f), true, dp(1f)); setPadding(dpi(6), dpi(6), dpi(6), dpi(6)) }
        input = field("", if (eye) "Tell me when 1 AUD is above 190 PKR, when it may rain tomorrow, or when this page changes…" else if (item == null) "A countdown to my trip on 14 March, a packing list, a folder for travel apps…" else "What should be different? “make it green”, “add milk”…", true) { typed() }
        input.background = null
        input.minHeight = dpi(76)
        input.gravity = Gravity.TOP
        input.filters = arrayOf(InputFilter.LengthFilter(4000))
        box.addView(input, LinearLayout.LayoutParams(-1, -2))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(ImageView(this).apply {
            setImageDrawable(Glyph("mic", look.sub)); setPadding(dpi(13), dpi(13), dpi(13), dpi(13)); contentDescription = "Say it"
            background = ripple(look.press, null, rect(-1, dp(24f))); setOnClickListener { speak() }
        }, LinearLayout.LayoutParams(dpi(48), dpi(48)))
        hintLine = text(this, "", 12.5f, look.sub).apply { setPadding(dpi(4), 0, dpi(8), 0); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        row.addView(hintLine, LinearLayout.LayoutParams(0, -2, 1f))
        go = text(this, "", 14.5f, 0xFF0D1B30.toInt(), true).apply { gravity = Gravity.CENTER; setPadding(dpi(20), 0, dpi(20), 0); background = ripple(0x33000000, rect(ACCENT, dp(22f))); setOnClickListener { send() } }
        row.addView(go, LinearLayout.LayoutParams(-2, dpi(44)).apply { marginEnd = dpi(2) })
        box.addView(row, LinearLayout.LayoutParams(-1, -2))
        col.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dpi(6); bottomMargin = dpi(10) })
        result = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(result, LinearLayout.LayoutParams(-1, -2))
        draw(); state()
    }

    private fun field(now: String, hint: String, many: Boolean = false, changed: (String) -> Unit) = EditText(this).apply {
        setText(now); this.hint = hint
        textSize = 16f; setTextColor(look.text); setHintTextColor(withAlpha(look.text, 0x88))
        background = rect(0x17FFFFFF, dp(16f)); setPadding(dpi(14), dpi(12), dpi(14), dpi(12))
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or (if (many) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) = changed(s.toString())
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
    }

    private val words get() = input.text.toString().trim()

    /** While typing, whatever AI Launcher understands by itself shows up at once. A card that is being shaped is left alone. */
    private var live = false
    private fun typed() {
        problem = null
        if (item == null && (spec == null || live) && stop == null) {
            shared = null
            val h = hear(words)
            if (h != null) { spec = null; steps = emptyList(); said = ""; heard = h; live = true; draw(); state(); return }
            heard = null
            val p = if (eye) null else Describe.local(store, model, words)
            if (p != null) { show(p); live = true } else if (live) { clear() }
        }
        state()
    }

    /** A clear "tell me when" is a watch. A loose "track …" is one only if it isn't a card. */
    private fun hear(s: String): WatchSay.Heard? {
        if (item != null || s.length < 5) return null
        val h = WatchSay.hear(s, here) ?: if (eye) WatchSay.hear("tell me when $s", here) ?: WatchSay.hear("tell me about new stories about $s", here) else null
        return h?.takeIf { eye || it.sure || Describe.local(store, model, s) == null }
    }

    private fun setUp(h: WatchSay.Heard, by: String? = null) {
        hideKeys()
        @Suppress("DEPRECATION") startActivityForResult(WatchSetActivity.of(this, h.watch, h.ask, h.choices, by, into), WATCHING)
    }

    private fun clear() { heard = null; shared = null; spec = null; steps = emptyList(); said = ""; live = false; draw() }

    /** What the button says and what the line next to it explains. */
    private fun state() {
        if (!::go.isInitialized) return
        val ai = store.aiMaker != null; val who = store.aiMaker?.service?.called ?: "AI"
        val known = words.isNotEmpty() && (if (item != null || (spec != null && !live)) Describe.refine(spec!!, words) != null || Describe.local(store, model, words) != null else live)
        go.visibility = if (stop != null || (words.isNotEmpty() && !live)) View.VISIBLE else View.GONE
        go.text = if (stop != null) "Stop" else if (known || !ai) (if (item != null) "Change" else "Make it") else "Ask $who"
        hintLine.text = when {
            stop != null -> "${who.replaceFirstChar(Char::uppercase)} is on it…"
            problem != null -> problem
            words.isEmpty() -> if (item == null) "Say or type what you want" else ""
            known || live -> "Understood on this phone"
            ai -> (if (store.aiMaker?.service == Service.OWN) "Sent to $who" else if (store.aiMaker?.service?.let { Accounts.plan(store, it) } == true) "Sent to $who with your ChatGPT plan" else "Sent to $who with your own key") + if (store.aiApps) ", with your app names" else ""
            else -> "AI Launcher can't make that out by itself"
        }
    }

    private fun send() {
        stop?.let { it(); stop = null; state(); return }
        val s = words
        if (s.isEmpty()) return
        hideKeys()
        if (item == null && (spec == null || live)) {
            hear(s)?.let { setUp(it); return }
            if (store.aiMaker != null && (eye || WatchSay.wants(s))) {
                val who = store.aiMaker?.service?.called ?: "AI"
                problem = null
                stop = WatchSay.ask(store, s, here) { h, n -> stop = null; if (!isDestroyed) { if (h != null) setUp(h, who) else problem = n ?: "That can't be watched. Try a price, a rate, the weather, a page or a topic"; state() } }
                state(); return
            }
            if (eye) { problem = "Try one of these, or connect an AI service"; state(); return }
        }
        val now = spec?.takeIf { !live }
        if (now != null) {
            Describe.refine(now, s)?.let { spec = it; input.setText(""); draw(); state(); return }
            if (store.aiMaker == null) { val p = if (item == null) Describe.local(store, model, s) else null; if (p != null) { show(p); input.setText("") } else problem = "Try “make it green”, or change it below"; draw(); state(); return }
        } else Describe.local(store, model, s)?.let { show(it); state(); return }
        if (store.aiMaker == null) { problem = "Try one of these, or connect an AI service"; clear(); state(); return }
        problem = null
        stop = Describe.ask(store, model, s, now, store.aiApps) { p, n ->
            stop = null
            if (isDestroyed) return@ask
            problem = n
            if (p != null) {
                // A card that is being changed stays the card it is.
                val c = (p.steps.singleOrNull() as? Step.Card)?.spec
                if (item != null && c == null) problem = p.say.ifEmpty { "That change didn't work. Try saying it another way" }
                else { if (now != null && c != null) { val w = sx; val h = sy; show(p); if (c.kind == now.kind) { sx = w; sy = h } } else show(p); said = p.say; input.setText(""); draw() }
            }
            state()
        }
        state()
    }

    private fun show(p: Plan) {
        live = false; heard = null; shared = null; stacked = p.stacked
        val c = p.steps.singleOrNull() as? Step.Card
        if (c != null) choose(c.spec, c.sx, c.sy) else { spec = null; steps = p.steps }
        said = p.say
        draw()
    }

    // ---- what comes out

    private fun draw() {
        if (!::result.isInitialized) return
        broad = resources.configuration.screenWidthDp > 500
        result.removeAllViews(); preview = null; add = null
        if (said.isNotEmpty()) result.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(dpi(10), dpi(4), dpi(10), dpi(12))
            addView(ImageView(context).apply { setImageDrawable(Glyph("spark", ACCENT)) }, LinearLayout.LayoutParams(dpi(18), dpi(18)).apply { topMargin = dpi(1); marginEnd = dpi(10) })
            addView(text(context, said, 14.5f, look.text).apply { setLineSpacing(0f, 1.15f) }, LinearLayout.LayoutParams(0, -2, 1f))
        })
        heard?.let { eyed(it); return }
        shared?.let { offer(it); return }
        val s = spec
        if (s != null) { shape(s); return }
        if (steps.isNotEmpty()) { several(); return }
        ideas()
    }

    /** What will be watched, with one way on: a page that takes a first look and has everything to change. */
    private fun eyed(h: WatchSay.Heard) {
        val w = h.watch
        card(result, null) {
            val r = row(w.name.ifEmpty { w.kind.title }, h.ask ?: ("Tells you when " + WatchWords.goal(w) + (if (w.until > 0) ", until ${WatchWords.ends(w)}" else "")), BadgeDrawable(this@MakerActivity, w.kind.glyph, w.kind.color))
            r.setPadding(r.paddingLeft, dpi(12), r.paddingRight, dpi(12))
        }
        for ((n, c) in h.choices) result.addView(pill(n) { setUp(WatchSay.Heard(c.also { if (it.name.isEmpty()) it.name = WatchWords.name(it) }, true)) }, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dpi(2) })
        main("Take a first look") { setUp(h) }
    }

    /** What can be done with a link that another app shared. */
    private fun offer(s: String) {
        val link = Guard.clean(LINK.find(s)!!.value); val h = WatchSay.web(Watch(kind = WatchKind.PAGE).apply { said = "" }, link, "", here)
        val title = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()?.take(80) ?: s.replace(LINK, "").trim().lines().first().take(80)
        fun go(k: WatchKind, f: Watch.() -> Unit = {}) = setUp(WatchSay.Heard(Watch(kind = k).apply { url = link; name = title.ifEmpty { Guard.host(link) }; f() }, true))
        card(result, title.ifEmpty { h.watch.repo.ifEmpty { Guard.host(link) } }) {
            fun one(k: String, n: String, about: String, f: () -> Unit) = link(n, about, true, android.graphics.drawable.InsetDrawable(Glyph(k, ACCENT), dpi(4))) { f() }
            if (h.watch.kind == WatchKind.CODE) one("branch", "Tell me about new versions", "Follows the releases of ${h.watch.repo}") { setUp(h) }
            if (h.watch.kind == WatchKind.FEED) one("news", "Tell me about new stories", "Follows this feed") { setUp(h) }
            if (h.watch.kind == WatchKind.SHOP || h.watch.kind == WatchKind.PAGE) {
                one("cart", "Watch the price", "When it gets cheaper") { go(WatchKind.SHOP) { rule = Rule.Test("price", Op.DOWN, 5.0) } }
                one("bell", "Tell me when it's in stock", "When it can be bought again") { go(WatchKind.SHOP) { rule = Rule.Test("stock", Op.LEAST, 1.0) } }
            }
            one("web", "Watch the page", "When what it says changes") { go(WatchKind.PAGE) }
            one("note", "Keep it as a note", "A card on your home screen") { shared = null; show(Plan(listOf(Step.Card(CardSpec(CardKind.NOTE).apply { this.title = title; text = s })))); state() }
            one("spark", "Ask AI about it", "Opens the AI page with this link") { startActivity(HomeActivity.ask(this@MakerActivity, "What is this about? $s".take(1500))); finish() }
        }
    }

    private fun ideas() {
        if (eye) {
            result.addView(text(this, "Or start from one of these", 13f, withAlpha(look.text, 0xA0), true).apply { setPadding(dpi(8), dpi(8), 0, dpi(10)) })
            kinds(this, look, result, if (broad) 3 else 2) { k -> hideKeys(); @Suppress("DEPRECATION") startActivityForResult(WatchSetActivity.blank(this, k).putExtra(INTO, into), WATCHING) }
            if (store.aiMaker == null) card(result, null) { link("Say it in any way you like", "Connect an AI service with your own key. Plain sentences work without one") { startActivity(Intent(this@MakerActivity, AnswersActivity::class.java)) } }
            return
        }
        result.addView(text(this, "Or start from one of these", 13f, withAlpha(look.text, 0xA0), true).apply { setPadding(dpi(8), dpi(8), 0, dpi(10)) })
        val wide = if (broad) 3 else 2
        for (part in CardKind.entries.chunked(wide)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (k in part) row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dpi(14), dpi(14), dpi(12), dpi(12))
                background = ripple(look.press, GlassDrawable(look, dp(22f), false, dp(1f)), rect(-1, dp(22f)))
                addView(ImageView(context).apply { setImageDrawable(Glyph(k.glyph, ACCENT)) }, LinearLayout.LayoutParams(dpi(24), dpi(24)))
                addView(text(context, k.title, 15.5f, look.text, true).apply { setPadding(0, dpi(10), 0, dpi(3)) })
                addView(text(context, k.about, 12.5f, look.sub).apply { setLineSpacing(0f, 1.1f) })
                contentDescription = "${k.title}. ${k.about}"
                setOnClickListener { hideKeys(); if (k == CardKind.WATCH) { input.setText(""); intent.putExtra(EYE, true); recreate(); return@setOnClickListener }; live = false; choose(blank(k)); draw(); state(); (scroller as? android.widget.ScrollView)?.smoothScrollTo(0, 0) }
            }, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(dpi(4), dpi(4), dpi(4), dpi(4)) })
            repeat(wide - part.size) { row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { setMargins(dpi(4), 0, dpi(4), 0) }) }
            result.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        result.addView(View(this), LinearLayout.LayoutParams(1, dpi(10)))
        if (store.aiMaker != null) card(result, null) { toggle("Share app names with ${store.aiMaker?.service?.called}", "Only when you ask for something here, so it can put your apps in folders. Work apps are left out", store.aiApps) { store.aiApps = it; state() } }
        else card(result, null) { link("Make anything you can describe", "Connect an AI service with your own key, and ask in your own words") { startActivity(Intent(this@MakerActivity, AnswersActivity::class.java)) } }
    }

    /** A new card that already shows something, to be changed from there. */
    private fun blank(k: CardKind) = CardSpec(k).apply {
        val local = localCurrency(this@MakerActivity)
        when (k) {
            CardKind.COUNTDOWN -> { title = "New Year"; date = LocalDate.of(LocalDate.now().year + 1, 1, 1).toString(); yearly = true }
            CardKind.CLOCKS -> zones = listOf("London", "New York").mapNotNull { Places.find(it) }
            CardKind.RATES -> { base = store.baseCurrency; to = (store.currencies.filter { it != base }.ifEmpty { listOf(local, "USD", "EUR").distinct().filter { it != base } }).take(3) }
            CardKind.PROGRESS -> from = "year"
            else -> {}
        }
    }

    private fun shape(s: CardSpec) {
        val stage = FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF2B4A7F.toInt(), 0xFF3B3566.toInt(), 0xFF1C2740.toInt())).apply { cornerRadius = dp(26f) }
            setPadding(dpi(16), dpi(18), dpi(16), dpi(18))
        }
        val v = CardView(this, store, look).also { preview = it }
        v.host = object : CardView.Host { override fun onCardTap(v: CardView, spec: CardSpec) {}; override fun onCardChanged(v: CardView, spec: CardSpec) { ready() } }
        stage.addView(v, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        result.addView(stage, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dpi(12) })
        // Six cells across, as on the home screen.
        fun size() {
            val cell = (min(resources.displayMetrics.widthPixels, dpi(480)) - dpi(60)) / 6
            v.layoutParams = (v.layoutParams as FrameLayout.LayoutParams).apply { width = cell * sx; height = (cell * 1.12f * sy).toInt() }
            v.bind(s, sx, sy)
        }
        size()
        card(result, null) {
            val pad = LinearLayout(this@MakerActivity).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(14), dpi(10), dpi(14), dpi(6)) }
            fun put(f: View, h: Int = -2) = pad.addView(f, LinearLayout.LayoutParams(-1, h).apply { bottomMargin = dpi(8) })
            fun again() { v.bind(s, sx, sy); ready() }
            fun name(hint: String) = put(field(s.title, hint) { s.title = it.trim().take(80); again() })
            box.addView(pad)
            when (s.kind) {
                CardKind.LIST -> { name("Name of the list"); put(field(s.items.joinToString("\n") { it.first }, "One thing on each line", true) { t ->
                    val was = s.items.toMap()
                    s.items = t.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(60).map { it.take(200) to (was[it] ?: false) }; again()
                }.apply { minLines = 3; gravity = Gravity.TOP }) }
                CardKind.NOTE -> { name("Title, if you like"); put(field(s.text, "Your note", true) { s.text = it.trim(); again() }.apply { minLines = 3; gravity = Gravity.TOP }) }
                CardKind.PROMPT -> { name("What the button says"); put(field(s.text, "What it asks, word for word", true) { s.text = it.trim(); again() }.apply { minLines = 2; gravity = Gravity.TOP }) }
                CardKind.CLOCKS -> {
                    val bad = text(this@MakerActivity, "", 12.5f, 0xFFFFB59E.toInt()).apply { visibility = View.GONE; setPadding(dpi(6), 0, 0, dpi(8)) }
                    put(field(s.zones.joinToString(", ") { it.first }, "Cities, with commas between them") { t ->
                        val parts = t.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        val lost = parts.firstOrNull { p -> Places.find(p) == null && s.zones.none { it.first.equals(p, true) } }
                        s.zones = parts.mapNotNull { p -> s.zones.firstOrNull { it.first.equals(p, true) } ?: Places.find(p) }.distinct().take(4)
                        bad.text = "AI Launcher doesn't know $lost. Try the nearest big city"; bad.visibility = if (lost == null) View.GONE else View.VISIBLE
                        again()
                    })
                    pad.addView(bad)
                }
                CardKind.RATES -> put(field(Maths.format(s.amount).replace(",", ""), "Amount") { t -> t.replace(",", "").toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() }?.let { s.amount = it; again() } }.apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL })
                CardKind.HABIT -> name("What you want to do every day")
                CardKind.COUNTDOWN -> name("What you're counting to")
                CardKind.PROGRESS -> if (s.from !in CardSpec.SPANS) name("What it is")
                else -> name("Title, if you like")
            }
            when (s.kind) {
                CardKind.COUNTDOWN -> {
                    val at = Dates.parse(s.date)
                    link("Date", at?.let { Dates.long(it, true) } ?: "Choose", false) { pickDay(at?.toLocalDate()) { d -> s.date = if (at != null && Dates.hasTime(s.date)) d.atTime(at.toLocalTime()).toString() else d.toString(); draw() } }
                    link("Time", if (Dates.hasTime(s.date)) clock(at!!.hour * 60 + at.minute) else "All day", false) {
                        if (Dates.hasTime(s.date)) { s.date = at!!.toLocalDate().toString(); draw() } else time(9 * 60) { m -> s.date = (at?.toLocalDate() ?: LocalDate.now()).atTime(m / 60, m % 60).toString(); draw() }
                    }
                    toggle("Every year", "Starts over once the day has passed", s.yearly) { s.yearly = it; again() }
                }
                CardKind.PROGRESS -> {
                    choice("How far along is", listOf("Year", "Month", "Week", "Day", "Own"), CardSpec.SPANS.indexOf(s.from).let { if (it < 0) 4 else it }) { i ->
                        if (i < 4) { s.from = CardSpec.SPANS[i]; s.date = "" } else { s.from = LocalDate.now().toString(); s.date = LocalDate.now().plusDays(30).toString() }
                        draw()
                    }
                    if (s.from !in CardSpec.SPANS) {
                        link("From", Dates.parse(s.from)?.let { Dates.long(it, true) } ?: "Choose", false) { pickDay(Dates.parse(s.from)?.toLocalDate()) { s.from = it.toString(); draw() } }
                        link("To", Dates.parse(s.date)?.let { Dates.long(it, true) } ?: "Choose", false) { pickDay(Dates.parse(s.date)?.toLocalDate()) { s.date = it.toString(); draw() } }
                    }
                }
                CardKind.RATES -> {
                    val every = Money.codes(store).ifEmpty { (store.currencies + store.baseCurrency + "USD").distinct() }
                    fun rows(first: List<String>) = (first + every.filter { it !in first }).map { PickRow(it, Money.name(it), it) }
                    link("From", s.base, false) { showPicker(this@MakerActivity, pal, "From", rows(listOf(s.base)), false, setOf(s.base)) { k -> k.firstOrNull()?.let { s.base = it; s.to = s.to - it; draw() } } }
                    link("To", s.to.joinToString(", ").ifEmpty { "Choose" }, false) { showPicker(this@MakerActivity, pal, "To, up to six", rows(s.to), true, s.to.toSet()) { k -> s.to = k.filter { it != s.base }.take(6); draw() } }
                }
                else -> {}
            }
            val sizes = (if (s.kind.sy == 1) SIZES.take(4) else SIZES.drop(1)).let { l -> if ((sx to sy) in l) l else l + (sx to sy) }
            if (home == null) choice("Size", sizes.map { "${it.first}×${it.second}" }, sizes.indexOf(sx to sy)) { i -> sx = sizes[i].first; sy = sizes[i].second; size() }
            val dots = LinearLayout(this@MakerActivity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dpi(10), dpi(4), dpi(10), dpi(8)) }
            CARD_COLOURS.forEachIndexed { i, (c, n) ->
                val hold = FrameLayout(this@MakerActivity).apply { contentDescription = n; isSelected = s.colour == i }
                hold.addView(View(this@MakerActivity).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (c == 0) 0x33FFFFFF else c); setStroke(dpi(if (s.colour == i) 3 else 1), if (s.colour == i) look.text else 0x40FFFFFF) } }, FrameLayout.LayoutParams(dpi(32), dpi(32), Gravity.CENTER))
                hold.setOnClickListener { s.colour = i; draw() }
                dots.addView(hold, LinearLayout.LayoutParams(0, dpi(48), 1f))
            }
            box.addView(dots, LinearLayout.LayoutParams(-1, -2))
        }
        main(if (item != null) "Save" else if (into >= 0) "Add to the stack" else "Add to home screen") { if (item != null) save() else carry(Plan(listOf(Step.Card(s, sx, sy)))) }
        if (item == null) result.addView(pill("Start over") { input.setText(""); clear(); state() }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dpi(12) })
        ready()
    }

    private fun main(label: String, tap: () -> Unit) {
        add = text(this, label, 16f, 0xFF0D1B30.toInt(), true).apply { gravity = Gravity.CENTER; background = ripple(0x33000000, rect(ACCENT, dp(28f))); setOnClickListener { tap() }; tag = label }
        result.addView(add, LinearLayout.LayoutParams(-1, dpi(56)).apply { topMargin = dpi(8) })
    }

    /** The button says what is still missing instead of doing nothing. */
    private fun ready() {
        val why = spec?.missing()
        val lock = store.locked && item == null && (spec != null || steps.any { it !is Step.Change })
        add?.apply { text = why ?: if (lock) "Unlock the layout and add" else tag as String; isEnabled = why == null; alpha = if (why == null) 1f else 0.55f }
    }

    private fun several() {
        card(result, if (steps.size == 1) "This is what will change" else "${steps.size} changes") {
            for (st in steps) {
                val (t, sub, g) = when (st) {
                    is Step.Card -> Triple(st.spec.name(), "${st.spec.kind.title} card", st.spec.kind.glyph)
                    is Step.Folder -> Triple(st.name, if (st.shelf != null) "Folder that keeps up with the ${model.shelf(st.shelf)?.name} shelf" else "Folder: " + st.apps.joinToString { it.label }, "folder")
                    is Step.Change -> Triple(st.option.name, "${st.option.label(st.option.get(store))} → ${st.option.label(st.value)}", st.option.glyph)
                }
                val r = row(t, sub, android.graphics.drawable.InsetDrawable(Glyph(g, ACCENT), dpi(6)))
                if (steps.size > 1) r.addView(ImageView(this@MakerActivity).apply {
                    setImageDrawable(Glyph("remove", look.sub)); setPadding(dpi(12), dpi(12), dpi(12), dpi(12)); contentDescription = "Leave out $t"
                    background = ripple(look.press, null, rect(-1, dp(24f))); setOnClickListener { steps = steps - st; if (steps.size == 1) show(Plan(steps, said, stacked = stacked)) else draw() }
                }, LinearLayout.LayoutParams(dpi(48), dpi(48)))
            }
        }
        if (into < 0 && steps.count { it is Step.Card } > 1) card(result, null) { toggle("One stack", "All cards in the same spot, to swipe through", stacked) { stacked = it } }
        main(if (steps.size == 1) "Do it" else "Do all ${steps.size}") { carry(Plan(steps, stacked = stacked)) }
        result.addView(pill("Start over") { input.setText(""); clear(); state() }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dpi(12) })
        ready()
    }

    private fun pickDay(at: LocalDate?, done: (LocalDate) -> Unit) {
        val d = at ?: LocalDate.now()
        DatePickerDialog(this, android.R.style.Theme_DeviceDefault_Dialog_Alert, { _, y, m, n -> done(LocalDate.of(y, m + 1, n)) }, d.year, d.monthValue - 1, d.dayOfMonth).show()
    }

    private fun carry(p: Plan) {
        if (p.steps.any { it !is Step.Change }) store.locked = false
        Describe.carryOut(store, p, into)
        hideKeys()
        if (intent.action == Intent.ACTION_SEND) say("It's on your home screen")
        finish()
    }

    private fun save() {
        val i = item?.takeIf { it in store.all() } ?: item?.let { was -> store.all().firstOrNull { it.id == was.id && it.type == "card" } }
        val s = spec
        if (i == null || s == null) { finish(); return }
        if (i.data != s.toJson() || (home == null && (i.spanX != sx || i.spanY != sy))) {
            History.push(History.now(store, "${s.name()} changed"))
            i.data = s.toJson(); if (home == null) { i.spanX = sx; i.spanY = sy }
            store.save()
            History.fresh = "${s.name()} changed"
        }
        hideKeys(); finish()
    }
}
