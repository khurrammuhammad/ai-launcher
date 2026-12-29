package app.tiffin.launcher

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Launcher settings › Ask AI: which services are connected, and how they are used. With a "service" extra it is the page of that one. */
class AnswersActivity : PageActivity() {
    private val one get() = intent.getStringExtra("service")?.let { Service.of(it) }
    private var checking = false
    private var status: String? = null
    private val watcher = { if (!isDestroyed) build() }

    override fun title() = one?.title ?: "Ask AI"

    override fun onCreate(b: android.os.Bundle?) {
        super.onCreate(b)
        // Keys are typed on a service's own page, so that stays out of screenshots and the recent apps list.
        if (one != null) window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        Models.watchers.add(watcher)
        Models.refresh(this, store, 6 * 3_600_000L)
    }
    override fun onDestroy() { Models.watchers.remove(watcher); if (isFinishing && one?.let { it in Accounts.can } == true) Accounts.cancel(); super.onDestroy() }

    override fun fill(col: LinearLayout) { val s = one; if (s == null) all(col) else service(col, s) }

    private fun about(s: Service): String {
        val n = Models.of(store, s).size
        return Models.trouble[s] ?: if (s == Service.TYPINGMIND) "$n agent${if (n == 1) "" else "s"}" else if (n == 0) (if (Models.busy(s)) "Loading models…" else "Connected") else if (s == Service.COPILOT) "Signed in with your work account" else "$n models" + if (Accounts.plan(store, s)) "  ·  ${s.app} plan" else ""
    }

    private fun all(col: LinearLayout) {
        val on = Models.connected(store)
        note(col, "Sign in with a subscription where the service allows it, or add your own API key, which that service bills by use. ChatGPT plans and Microsoft 365 Copilot can be signed in to. For the other subscriptions, open the service in a sheet from the AI page.")
        fun Card.open(s: Service, sub: String) { val r = row(s.title, sub, MarkDrawable(s)); r.background = ripple(look.press, null, rect(-1, dp(22f))); r.setOnClickListener { startActivity(Intent(this@AnswersActivity, AnswersActivity::class.java).putExtra("service", s.id)) } }
        if (on.isNotEmpty()) card(col, "Connected") { on.forEach { open(it, about(it)) } }
        card(col, if (on.isEmpty()) "Services" else "Add another") { Service.entries.filter { it !in on }.forEach { open(it, it.about) } }
        card(col, "Usage") { link("Usage and cost", "What each model was asked and what it cost, by day, month or year") { startActivity(Intent(this@AnswersActivity, UsageActivity::class.java)) } }
        card(col, "Answers") {
            toggle("Search the web", "Models look things up when it helps, which can cost extra. Combining answers never searches again", store.aiWeb) { store.aiWeb = it }
            if (on.isNotEmpty()) link("Create and wallpapers", store.aiMaker?.name ?: "Choose a model") { maker() }
            toggle("Share app names when creating", "So a model can put your apps in folders on the Create with AI page. Work apps are left out", store.aiApps) { store.aiApps = it }
        }
        card(col, "Reading") { toggle("AI papers and news", "From Hugging Face and Hacker News, fetched when you open them.", store.aiReading) { store.aiReading = it } }
        card(col, "Dictation") {
            val ear = store.aiEar
            link("Who listens", if (ear != null) "${ear.name}. It gets the recording, which goes to Google" else if (Models.on(store, Service.GEMINI)) "Your phone. Gemini hears a lot better" else "Your phone. Connect Gemini to let it listen instead") { listener() }
            toggle("Tidy up what I say", "A model takes out the ums and second thoughts, and adds punctuation. Speak to change text that is already in the box", store.aiTidy) { store.aiTidy = it; build() }
            if (store.aiTidy && ear == null && on.isNotEmpty()) link("Tidied up by", store.aiTidier?.name ?: Models.quick(store)?.let { "The quickest you have: ${it.name}" } ?: "Loading models…") { tidier() }
            if (ear != null || store.aiTidy) toggle("Always use English letters", "Hindi, Urdu and others are written as in chats: kal milte hain. Mixed with English, as in Hinglish, they always are", store.aiLatin) { store.aiLatin = it }
            link("Words to know", Tidy.words(store).let { if (it.isEmpty()) "Names and terms, spelled your way" else it.joinToString(", ") }) { names() }
        }
        card(col, "Chats") {
            toggle("Save chats", "On this phone only. They aren't part of a backup", store.aiKeep) { store.aiKeep = it }
            link("Delete all chats", "Delete", false) {
                MaterialAlertDialogBuilder(this@AnswersActivity).setTitle("Delete all chats?").setMessage("Every saved chat and the files in it are removed from this phone. This can't be undone.")
                    .setPositiveButton("Delete") { _, _ -> Talks.deleteAll(this@AnswersActivity) }.setNegativeButton("Cancel", null).show()
            }
        }
        note(col, "What you ask goes straight from this phone to the service you ask, with the rest of that chat and its files. AI Launcher has no server in between. Your keys are encrypted on this phone.")
    }

    private fun listener() {
        val own = PickRow("", "Your phone", "Your voice becomes words on the phone where it can do that. Works without Gemini", Glyph("mic", ACCENT))
        if (!Models.on(store, Service.GEMINI)) { showPicker(this, pal, "Who listens", listOf(own), false) { }; return }
        val can = Models.hearers(Models.of(store, Service.GEMINI))
        val rows = listOf(own) + can.mapIndexed { i, m -> PickRow(m.key, Models.show(m), if (i == 0) "Recommended. Quick, and hears well" else if (m.id.contains("lite")) "The quickest and cheapest" else "Gemini", MarkDrawable(Service.GEMINI)) }
        showPicker(this, pal, "Who listens", rows, false) { l -> l.firstOrNull()?.let { k ->
            if (k.isEmpty()) { store.aiEar = null; build() }
            else MaterialAlertDialogBuilder(this).setTitle("Send recordings to Google?").setMessage("Gemini gets the recording of what you dictate, through your own API key, and any text already in the box. With a free key, Google may use both to improve its products. With a paid one it doesn't.\n\nAI Launcher doesn't keep the recording.")
                .setPositiveButton("Let Gemini listen") { _, _ -> store.aiEar = Pick(k, rows.first { it.key == k }.title); build() }.setNegativeButton("Cancel", null).show()
        } }
    }

    private fun tidier() {
        val rows = listOf(PickRow("", "The quickest you have", "Follows your services", Glyph("bolt", ACCENT))) + Models.connected(store).filter { it.wire != Wire.CURSOR && it.wire != Wire.AGENT && it.wire != Wire.GRAPH }.flatMap { s -> Models.of(store, s).map { PickRow(it.key, Models.show(it), s.title, MarkDrawable(s)) } }
        showPicker(this, pal, "Model for dictation", rows, false) { l -> l.firstOrNull()?.let { k -> store.aiTidier = if (k.isEmpty()) null else Pick(k, rows.first { it.key == k }.title); build() } }
    }

    private fun names() {
        val f = EditText(this).apply { setText(store.aiWords); hint = "Such as AI Launcher, Xiomara, Kubernetes"; minLines = 2; maxLines = 6; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
        val box = LinearLayout(this).apply { setPadding(dpi(24), dpi(8), dpi(24), 0); addView(f, LinearLayout.LayoutParams(-1, -2)) }
        MaterialAlertDialogBuilder(this).setTitle("Words to know").setMessage("Separate them with commas. They go along with what you dictate, so they are spelled right.").setView(box)
            .setPositiveButton("Save") { _, _ -> store.aiWords = f.text.toString().trim(); build() }.setNegativeButton("Cancel", null).show()
    }

    private fun maker() {
        val rows = Models.connected(store).filter { it.wire != Wire.CURSOR && it.wire != Wire.AGENT && it.wire != Wire.GRAPH }.flatMap { s -> Models.of(store, s).map { PickRow(it.key, Models.show(it), s.title, MarkDrawable(s)) } }
        if (rows.isEmpty()) return
        showPicker(this, pal, "Model for Create and wallpapers", rows, false) { l -> l.firstOrNull()?.let { k -> store.aiMaker = Pick(k, rows.first { it.key == k }.title); build() } }
    }

    private fun service(col: LinearLayout, s: Service) {
        val on = Models.on(store, s); val key = ApiKey.isSet(store, s)
        note(col, when (s) {
            Service.CURSOR -> "Each chat starts a Cursor agent in the cloud, without a code repository. It takes longer to begin than a chat model, and Cursor bills it as agent use."
            Service.TYPINGMIND -> "Talks to agents you made in TypingMind for Teams, which is the plan with an API. TypingMind sends each answer in one piece, so it doesn't appear word by word."
            Service.OWN -> "For a model that runs on your own computer, with Ollama, LM Studio or anything else that copies OpenAI's chat format. Without https, the address has to be in your own network."
            Service.PERPLEXITY -> "Every answer is looked up on the web and comes with its sources."
            Service.OPENROUTER -> "One key for models from nearly every maker."
            Service.COPILOT -> "Microsoft 365 Copilot answers from your work emails, files, meetings and chats, and from the web if you turn that on. Microsoft offers this only for work or school accounts with a Microsoft 365 Copilot licence, and still calls it a preview."
            Service.OPENAI -> "Sign in with your ChatGPT plan or add an API key. Either one is enough. Models show up here the day OpenAI adds them."
            else -> "${s.about}. Models show up here the day the service adds them."
        })
        if (s in Accounts.can) account(col, s)
        if (s == Service.COPILOT) Unit else if (s == Service.OWN) card(col, "Your server") {
            link("Address", if (checking) "Checking…" else status ?: store.aiOwn.ifEmpty { "Such as 192.168.1.20:11434" }) { enter(s) }
            if (on) link("Disconnect", "Remove", false) { store.aiOwn = ""; ApiKey.clear(store, s); status = null; Models.forget(this@AnswersActivity, s) }
        } else card(col, "API key") {
            link(if (key) "Replace the key" else "Add your key", if (checking) "Checking…" else status ?: if (key) "Saved, encrypted on this phone" else "Paste it from ${host(s.keys)}") { enter(s) }
            link("Get a key", host(s.keys)) { Ask.open(this@AnswersActivity, Intent(Intent.ACTION_VIEW, Uri.parse(s.keys))) }
            if (key) link("Remove the key", "Remove", false) { ApiKey.clear(store, s); status = null; Models.forget(this@AnswersActivity, s); Models.refresh(this@AnswersActivity, store, 0) }
        }
        if (s == Service.TYPINGMIND) card(col, "Agents") {
            for (a in store.aiAgents) link(a.name, "Remove", false) { store.aiAgents = store.aiAgents - a; Models.tell() }
            link("Add an agent", "Its ID is in the agent's settings in TypingMind") { agent() }
            toggle("Data in Europe", "For teams whose TypingMind data is kept in the EU", store.aiEurope) { store.aiEurope = it }
        } else if (on && s != Service.COPILOT) card(col, "Models") {
            val l = Models.of(store, s)
            link(if (l.isEmpty()) "Models" else "${l.size} models", if (Models.busy(s)) "Updating…" else Models.trouble[s] ?: "Refresh", Models.busy(s) || Models.trouble[s] != null) { Models.refresh(this@AnswersActivity, store, 0) }
        }
        plan(col, s)
    }

    // ---- signing in

    private fun account(col: LinearLayout, s: Service) {
        val gpt = s == Service.OPENAI; val on = Accounts.on(store, s); val busy = Accounts.trying != null
        card(col, if (gpt) "ChatGPT plan" else "Work account") {
            if (!gpt && !on) {
                link("How to set it up", "Needs an administrator of your organisation, once") { steps() }
                link("App registration", if (Accounts.app(store).first.isEmpty()) "Add the application ID" else "Saved. Tap to change it") { register() }
            }
            if (busy) link("Finish in the browser", "Cancel", false) { Accounts.cancel(); build() }
            else if (on) {
                row("Signed in", signIn ?: Accounts.who(store, s).ifEmpty { "Kept encrypted on this phone" })
                if (gpt && ApiKey.isSet(store, s)) toggle("Use your ChatGPT plan", "When off, questions use your API key, which is billed separately", store.aiPlan) { store.aiPlan = it; Models.forget(this@AnswersActivity, s); Models.refresh(this@AnswersActivity, store, 0) }
                if (gpt) link("Manage usage", "See and limit what AI Launcher uses of your plan") { Sites.show(this@AnswersActivity, USAGE, false) }
                link("Sign out", "Sign out", false) {
                    Accounts.signOut(this@AnswersActivity, store, s) { ok -> signIn = if (ok) null else "Signed out here, but ChatGPT couldn't be told. You can disconnect AI Launcher in ChatGPT's settings"; if (!isDestroyed) build() }
                }
            } else {
                link(if (gpt) "Continue with ChatGPT" else "Sign in with Microsoft", signIn ?: if (gpt) "Plus, Pro, Business and other plans. No API key needed" else "Opens your browser") { signIn(s, false) }
                if (Accounts.remembers(store, s)) link("Use another account", "Signs in with a different ChatGPT account or workspace") { signIn(s, true) }
            }
        }
        if (gpt) note(col, "Questions you ask this way count towards your plan's limits. In a Business workspace, an admin may have to allow using the plan in other apps first.")
    }

    private var signIn: String? = null

    private fun signIn(s: Service, fresh: Boolean) {
        if (s == Service.COPILOT && Accounts.app(store).first.isEmpty()) { register(); return }
        signIn = null
        val url = try { Accounts.start(this, store, s, fresh) { why ->
            signIn = why
            if (!isDestroyed) {
                // Closes the browser page, which is on top of this one.
                startActivity(Intent(this, AnswersActivity::class.java).putExtra("service", s.id).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                build()
                if (why == null && s == Service.OPENAI && !store.sp.getBoolean("askedPlan", false)) {
                    store.sp.edit().putBoolean("askedPlan", true).apply()
                    MaterialAlertDialogBuilder(this).setTitle("You're using your ChatGPT plan").setMessage("What you ask OpenAI's models in AI Launcher now counts towards your ChatGPT plan. You can see and limit that in ChatGPT's settings.")
                        .setPositiveButton("Got it", null).setNeutralButton("Manage usage") { _, _ -> Sites.show(this, USAGE, false) }.show()
                }
            }
        } } catch (_: java.io.IOException) { signIn = "Signing in couldn't start. Try again"; build(); return }
        build()
        Sites.show(this, url, false)
    }

    /** What an administrator has to do once, since Microsoft lets only registered apps in. */
    private fun steps() {
        MaterialAlertDialogBuilder(this).setTitle("Set up Microsoft 365 Copilot").setMessage(
            "Microsoft lets in only apps that an organisation has registered itself. An administrator does this once:\n\n" +
            "1.  Open entra.microsoft.com › App registrations › New registration. Name it AI Launcher.\n\n" +
            "2.  Under Redirect URI, choose Public client/native and enter http://localhost\n\n" +
            "3.  Under API permissions, add these delegated Microsoft Graph permissions: ${Door.microsoft("").scopes.split(' ').filter { it.startsWith("https") }.joinToString(", ") { it.substringAfterLast('/') }}. Then grant admin consent.\n\n" +
            "4.  Copy the application ID and the directory ID from the overview into AI Launcher.\n\n" +
            "These permissions let Copilot look through your work emails, chats and files. AI Launcher only uses them to ask Copilot.")
            .setPositiveButton("Add the ID") { _, _ -> register() }.setNeutralButton("Copy the steps") { _, _ ->
                getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Steps", "Register an app for Microsoft 365 Copilot in AI Launcher\n\n1. entra.microsoft.com > App registrations > New registration, name: AI Launcher\n2. Redirect URI: Public client/native, http://localhost\n3. API permissions, Microsoft Graph, delegated: ${Door.microsoft("").scopes.split(' ').filter { it.startsWith("https") }.joinToString(", ") { it.substringAfterLast('/') }}. Grant admin consent.\n4. Send me the application (client) ID and the directory (tenant) ID."))
            }.setNegativeButton("Close", null).show()
    }

    private fun register() {
        val (c, t) = Accounts.app(store)
        fun field(h: String, v: String) = EditText(this).apply { hint = h; setSingleLine(true); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD; setText(v) }
        val app = field("Application (client) ID", c); val dir = field("Directory (tenant) ID", t)
        ask("App registration", listOf(app, dir)) {
            val a = app.text.toString().trim(); val d = dir.text.toString().trim()
            val id = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
            signIn = if (!id.matches(a)) "That isn't an application ID" else if (d.isNotEmpty() && !Regex("[A-Za-z0-9.-]+").matches(d)) "That isn't a directory ID" else { Accounts.setApp(store, a, d); null }
            build()
        }
    }

    /** For subscriptions that only work in the service's own pages. */
    private fun plan(col: LinearLayout, s: Service) {
        if (s !in Sites.list) return
        note(col, when (s) {
            Service.CLAUDE -> "Anthropic doesn't allow other apps to use a Claude Pro or Max plan, so here it takes a key. Max, Ultra and Team plans come with monthly API credit that works with one. To use your plan as it is, open Claude in a sheet."
            Service.GROK -> "xAI lets only a few apps it has chosen use a Grok subscription, and AI Launcher isn't one of them. To use your subscription, open Grok in a sheet."
            Service.COPILOT -> "Microsoft has no way in for the personal Copilot. Open it in a sheet instead."
            else -> "You can also open ${s.app} in a sheet over AI Launcher."
        } + " That is the service's own page in your browser, signed in as you are there. Those chats aren't saved in AI Launcher.")
        card(col, "In a sheet") { link("Open ${s.app}", "With the account your browser is signed in to") { Sites.open(this@AnswersActivity, s) } }
    }

    private fun host(u: String) = Uri.parse(u).host ?: ""

    /** A box that password managers and keyboards don't learn from. */
    private fun secret(h: String) = object : EditText(this) { override fun getAutofillType() = AUTOFILL_TYPE_NONE }.apply {
        hint = h; setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        transformationMethod = PasswordTransformationMethod.getInstance()
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }

    private fun ask(title: String, fields: List<EditText>, ok: () -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(24), dpi(8), dpi(24), 0); fields.forEach { addView(it, LinearLayout.LayoutParams(-1, -2)) } }
        val d = MaterialAlertDialogBuilder(this).setTitle(title).setView(box).setPositiveButton("Save") { _, _ -> getSystemService(android.view.autofill.AutofillManager::class.java)?.cancel(); ok() }.setNegativeButton("Cancel", null).create()
        d.window?.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        d.window?.decorView?.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        d.show()
    }

    private fun enter(s: Service) {
        val own = s == Service.OWN
        val at = EditText(this).apply { hint = "http://192.168.1.20:11434/v1"; setSingleLine(true); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI; setText(store.aiOwn) }
        val f = secret(if (own) "API key, if it needs one" else "API key")
        ask(if (own) "Your own server" else "Your ${s.title} key", if (own) listOf(at, f) else listOf(f)) {
            val k = f.text.toString().trim()
            if (k.any { it.isWhitespace() || it.code !in 33..126 }) { status = "That doesn't look like a key"; build(); return@ask }
            val base = if (own) address(at.text.toString()) else Models.base(store, s)
            if (if (own) base.isEmpty() else k.isEmpty()) return@ask
            if (own && !Wires.allowed(base)) { status = "Use https, or an address in your own network"; build(); return@ask }
            // The saved key only goes to the address it was saved for.
            check(s, k.ifEmpty { if (own && base == store.aiOwn) ApiKey.read(store, s) ?: "" else "" }, base)
        }
    }

    /** Asks for the models with the new key, which costs nothing. A key that is refused is not saved. */
    private fun check(s: Service, k: String, base: String) {
        checking = true; build()
        Models.check(this, store, s, k, base) { err ->
            checking = false
            val refused = err is AiError && (err.code == 401 || err.message?.contains("wasn't accepted") == true)
            val saved = !refused && !(s == Service.OWN && err != null)
            if (saved) { if (s == Service.OWN) store.aiOwn = base; if (k.isEmpty()) ApiKey.clear(store, s) else ApiKey.save(store, s, k) }
            status = when {
                refused -> "This key wasn't accepted, so it isn't saved"
                err != null -> if (saved) "Saved, but not checked: ${Models.explain(s, err)}" else Models.explain(s, err)
                s == Service.OWN -> null
                s == Service.TYPINGMIND -> "Saved. Now add an agent"
                else -> "Works. Saved, encrypted on this phone"
            }
            // The list that was just read is the key's own.
            if (saved && Accounts.plan(store, s)) { Models.forget(this, s); Models.refresh(this, store, 0) }
            if (saved && store.aiPicks.isEmpty()) Models.defaults(store).firstOrNull()?.let { store.aiPicks = listOf(it) }
        }
    }

    private fun agent() {
        val name = EditText(this).apply { hint = "Name"; setSingleLine(true); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS }
        val id = EditText(this).apply { hint = "Agent ID"; setSingleLine(true); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
        ask("Add an agent", listOf(name, id)) {
            val i = id.text.toString().trim(); if (i.isEmpty()) return@ask
            store.aiAgents = store.aiAgents.filter { it.id != i } + Pick("typingmind|$i", name.text.toString().trim().ifEmpty { "Agent" }); Models.tell()
        }
    }

    companion object {
        const val USAGE = "https://chatgpt.com/settings/usage"
        /** "192.168.1.20:11434" as a whole address. */
        fun address(typed: String): String {
            var s = typed.trim().trimEnd('/')
            if (s.isEmpty()) return ""
            if (!s.contains("://")) s = if (Wires.allowed("http://$s")) "http://$s" else "https://$s"
            return if (s.substringAfter("://").contains('/')) s else "$s/v1"
        }
    }
}
